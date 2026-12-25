package com.bopomofobruce.ime

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.ImeContextProvider
import com.bopomofobruce.common.ImeInputType
import com.bopomofobruce.common.InputEvent
import com.bopomofobruce.common.InputState
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.LearningGate
import com.bopomofobruce.common.ProcessResult
import com.bopomofobruce.common.ZhuyinDecoder
import com.bopomofobruce.ime.chain.ProcessorChain
import com.bopomofobruce.ime.chain.ShiftLatch
import com.bopomofobruce.ime.chain.defaultProcessors
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 畫面要畫的東西。[isZhuyinUnavailable]：注音引擎載入失敗，注音鍵沒有候選，其他鍵盤照常。 */
data class ImeUiState(
    val page: KeyboardPage = KeyboardPage.ZHUYIN,
    val input: InputState = InputState.EMPTY,
    val isShifted: Boolean = false,
    val isZhuyinUnavailable: Boolean = false,
)

/** 對輸入欄位的實際操作；一次連線一個。 */
interface FieldConnection {
    fun commitText(text: String)

    fun deleteSurroundingText(beforeLength: Int, afterLength: Int)

    fun sendKey(keyCode: Int)

    fun performEnterAction(action: Int)
}

/**
 * 把使用者的動作排進 [worker] 依序處理，結果放在 [state]。公開方法可以從任何執行緒呼叫、立刻返回。
 *
 * [worker] 必須一次只跑一件、照順序，而且整個 process 共用同一個：decoder 是 process 共用的，也不是 thread-safe。
 *
 * **換欄位**：每個欄位有自己的處理鏈與連線，所以還在排隊的舊按鍵只會送到舊欄位。同一欄位重新連線（[startInput] 的 `isRestart`）則留著組字中的內容、只換連線： 有些
 * App 每收到一次文字就重新連線，清掉的話，只選一部分候選時剩下的注音會不見。
 *
 * **例外**（owner 2026-12-25 裁決 B1-9）：處理一個動作時拋的例外交給 [onError]，然後送 Reset；Reset 也失敗就換一條新的處理鏈。那個動作不重送，
 * 因為文字可能已經上屏。
 */
class InputController(
    private val worker: Executor,
    private val loadDecoder: () -> ZhuyinDecoder,
    private val learningGate: LearningGate,
    private val onError: (Throwable) -> Unit,
) {
    private val _state = MutableStateFlow(ImeUiState())
    val state: StateFlow<ImeUiState> = _state.asStateFlow()

    // 以下只在 worker 上存取。
    private var decoder: ZhuyinDecoder? = null
    private var isZhuyinUnavailable = false
    private var session: Session? = null

    fun startInput(field: FieldInfo, connection: FieldConnection, isRestart: Boolean) =
        worker.execute {
            learningGate.isAllowed = field.mayLearn
            val current = session
            if (isRestart && current != null && current.info.type == field.type) {
                current.info = field
                current.connection = connection
            } else {
                session = Session(field, connection)
                recover { resetDecoder() }
            }
            publish()
        }

    fun finishInput() =
        worker.execute {
            learningGate.isAllowed = false
            session = null
            recover { resetDecoder() }
            publish()
        }

    fun press(key: KeyData) = worker.execute { session?.let { handle(it) { press(it, key) } } }

    /** [candidate] 是使用者看到的第 [index] 個；候選已經換掉時忽略，不要選成別的字。 */
    fun select(index: Int, candidate: Candidate) =
        worker.execute {
            session?.let {
                if (it.chain.state.value.candidates.getOrNull(index) == candidate) {
                    handle(it) { it.chain.dispatch(InputEvent.CandidateSelected(index)) }
                }
            }
        }

    private fun press(session: Session, key: KeyData) {
        val enterAction = session.info.enterAction
        val isComposing = session.chain.state.value.composing.isNotEmpty()
        if (key.action == KeyAction.Enter && enterAction != null && !isComposing) {
            session.connection.performEnterAction(enterAction)
            return
        }
        val result = session.chain.dispatch(InputEvent.KeyPressed(key))
        if (result == ProcessResult.Unhandled) session.navigator.handle(key.action)
    }

    private fun handle(session: Session, action: () -> Unit) {
        if (!recover(action) && !recover { session.chain.dispatch(InputEvent.Reset) }) {
            session.rebuildChain()
        }
        publish()
    }

    /** 沒拋例外時回 true。 */
    private fun recover(action: () -> Unit): Boolean =
        try {
            action()
            true
        } catch (e: Exception) {
            onError(e)
            false
        }

    private fun resetDecoder() = usableDecoder().reset()

    /** 第一次用到時才載入。載入失敗不重試：缺檔或缺 `.so` 再試一次也一樣，只會讓每次按鍵都卡住。 */
    private fun usableDecoder(): ZhuyinDecoder =
        decoder
            ?: run {
                    try {
                        loadDecoder()
                    } catch (e: Exception) {
                        unavailable(e)
                    } catch (e: LinkageError) {
                        unavailable(e)
                    }
                }
                .also { decoder = it }

    private fun unavailable(cause: Throwable): ZhuyinDecoder {
        onError(cause)
        isZhuyinUnavailable = true
        return NoCandidates
    }

    private fun publish() {
        val current = session
        _state.value =
            if (current == null) {
                // 留著原本那一頁：鍵盤收起的動畫還在播，不要先跳成別頁。
                _state.value.copy(input = InputState.EMPTY, isShifted = false)
            } else {
                ImeUiState(
                    current.navigator.current,
                    current.chain.state.value,
                    current.shift.active.value,
                    isZhuyinUnavailable,
                )
            }
    }

    private inner class Session(var info: FieldInfo, var connection: FieldConnection) :
        ImeContextProvider {
        val navigator = KeyboardNavigator(info.type)
        val shift = ShiftLatch()
        var chain = newChain()
            private set

        override val currentInputType: ImeInputType
            get() = info.type

        override fun commitText(text: String) = connection.commitText(text)

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
            connection.deleteSurroundingText(beforeLength, afterLength)

        override fun sendKey(keyCode: Int) = connection.sendKey(keyCode)

        fun rebuildChain() {
            chain = newChain()
        }

        private fun newChain() =
            ProcessorChain(defaultProcessors(usableDecoder(), this, shift), this)
    }

    private object NoCandidates : ZhuyinDecoder {
        override fun input(buffer: String): List<Candidate> = emptyList()

        override fun commit(candidate: Candidate) = Unit

        override fun reset() = Unit
    }
}
