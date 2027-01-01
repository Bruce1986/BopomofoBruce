package com.bopomofobruce.ime

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.ImeContextProvider
import com.bopomofobruce.common.ImeInputType
import com.bopomofobruce.common.InputEvent
import com.bopomofobruce.common.InputState
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.KeyboardDef
import com.bopomofobruce.common.LearningGate
import com.bopomofobruce.common.ProcessResult
import com.bopomofobruce.common.ZhuyinDecoder
import com.bopomofobruce.ime.chain.ProcessorChain
import com.bopomofobruce.ime.chain.ShiftLatch
import com.bopomofobruce.ime.chain.defaultProcessors
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 畫面要畫的東西。[isZhuyinUnavailable]：注音引擎載入失敗，注音鍵沒有候選，其他鍵盤照常。[hasZhuyin]：這一欄能不能切到注音。 */
data class ImeUiState(
    val page: KeyboardPage = KeyboardPage.ZHUYIN,
    val input: InputState = InputState.EMPTY,
    val isShifted: Boolean = false,
    val isZhuyinUnavailable: Boolean = false,
    val hasZhuyin: Boolean = true,
    /** 在 [KeyboardPage.EMOJI] 時，是哪一份 emoji 或顏文字鍵盤。 */
    val emoji: KeyboardDef? = null,
) {
    fun keyboard(isLandscape: Boolean): KeyboardDef = emoji ?: page.layout(isLandscape)
}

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
 * **換欄位**：每個欄位有自己的處理鏈與連線，所以還在排隊的舊按鍵只會送到舊欄位。
 *
 * **重新連線**（[startInput] 的 `isRestart`）不代表還在同一欄：網頁與 Compose 的畫面裡，好幾個欄位共用一個 View，換欄位也是重新連線。所以：
 * - 看得出不是同一欄（含可不可以學習不同）：全部重來。
 * - 可能是同一欄：留著目前的鍵盤頁。組字中的內容只有在剛上屏完（[KEEP_COMPOSING_MS] 內）才留——有些 App 每收到一次文字就重新連線，
 *   清掉的話，只選一部分候選時剩下的注音會不見。其他時候寧可清掉，也不要把這一欄的字打進另一欄。
 *
 * [clock] 回毫秒，只拿來算兩個時刻的差，要給不會往回走的時鐘（例如開機至今的時間）；系統時間被調回去時，剩下的注音會被清掉。
 *
 * **例外**（owner 2026-12-25 裁決 B1-9）：處理一個動作時拋的例外交給 [onError]，然後送 Reset；Reset 也失敗就換一條新的處理鏈。那個動作不重送，
 * 因為文字可能已經上屏。
 */
class InputController(
    private val worker: Executor,
    private val loadDecoder: () -> ZhuyinDecoder,
    private val learningGate: LearningGate,
    private val onError: (Throwable) -> Unit,
    private val onUnknownKey: (KeyAction) -> Unit,
    private val clock: () -> Long,
) {
    private val _state = MutableStateFlow(ImeUiState())
    val state: StateFlow<ImeUiState> = _state.asStateFlow()

    private val isRepeatPending = AtomicBoolean(false)

    // 以下只在 worker 上存取。
    private var decoder: ZhuyinDecoder? = null
    private var isZhuyinUnavailable = false
    private var mayRetryLoading = false
    private var session: Session? = null

    fun startInput(field: FieldInfo, connection: FieldConnection, isRestart: Boolean) {
        val now = clock()
        worker.execute {
            val old = session?.takeIf { isRestart && it.info.mayBeSameAs(field) }
            // 下限是 0：上屏比這次重新連線還晚的（當時還在排隊），不是 App 對它的反應。只記最後一次上屏，
            // 所以排隊中的下一次上屏會蓋掉引起這次重新連線的那一次——那時也清掉。
            if (old != null && now - old.lastCommitAt in 0..KEEP_COMPOSING_MS) {
                learningGate.isAllowed = field.mayLearn
                old.info = field
                old.connection = connection
            } else {
                // 先試著清掉舊欄位的東西，再開放學習（清除失敗時只回報）。
                learningGate.isAllowed = false
                val navigator =
                    old?.navigator
                        ?: KeyboardNavigator(field.type, field.isAsciiOnly, field.isPassword)
                // 先換頁再碰 decoder：這一欄碰上第一次載入字典時要等一段時間，等的時候就要是它自己的鍵盤。
                // 載入中才排進來的換欄位管不到，要等載入完才換頁。
                session = null
                _state.value =
                    ImeUiState(
                        navigator.current,
                        isZhuyinUnavailable = isZhuyinUnavailable,
                        hasZhuyin = navigator.hasZhuyin,
                        emoji = navigator.emoji,
                    )
                if (mayRetryLoading) decoder = null // 要在建立 Session 之前：它會用到 decoder
                session = Session(field, connection, navigator, old?.pressed ?: mutableSetOf())
                recover { resetDecoder() }
                learningGate.isAllowed = field.mayLearn
            }
            publish()
        }
    }

    fun finishInput() =
        worker.execute {
            learningGate.isAllowed = false
            session = null
            recover { resetDecoder() }
            publish()
        }

    fun press(key: KeyData) =
        worker.execute {
            session?.let {
                if (key.action == KeyAction.Backspace) it.pressed += key
                handle(it) { press(it, key) }
            }
        }

    /**
     * 按住 [key] 不放時的重複輸入；只有退格會重複，其他鍵略過。前一次還沒處理完就略過，否則放開之後，排隊中的退格還會繼續刪。
     *
     * 不是在這一欄按下的也略過：按住退格時 App 可能自己換到別欄（例如一格一格的驗證碼），不可以接著刪那一欄。看不出換了欄位時擋不到。
     */
    fun repeat(key: KeyData) {
        if (!isRepeatPending.compareAndSet(false, true)) return
        worker.execute {
            try {
                session?.takeIf { key in it.pressed }?.let { handle(it) { press(it, key) } }
            } finally {
                isRepeatPending.set(false)
            }
        }
    }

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
        // 畫面這時顯示的是載入失敗，看不到組字；照收的話，之後的退格與 Enter 會作用在看不見的注音上。
        if (isZhuyinUnavailable && key.action is KeyAction.Zhuyin) return
        // 剛切到密碼欄、鍵盤還沒重畫時，手指可能按到前一欄的注音鍵；收下的話，組字會明文顯示在候選列。
        if (!session.navigator.hasZhuyin && key.action is KeyAction.Zhuyin) return
        val enterAction = session.info.enterAction
        val isComposing = session.chain.state.value.composing.isNotEmpty()
        if (key.action == KeyAction.Enter && enterAction != null && !isComposing) {
            session.connection.performEnterAction(enterAction)
            return
        }
        val result = session.chain.dispatch(InputEvent.KeyPressed(key))
        if (result == ProcessResult.Unhandled && !session.navigator.handle(key.action)) {
            onUnknownKey(key.action)
        }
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
        } catch (e: LinkageError) { // native 函式第一次被呼叫時才發現缺符號
            onError(e)
            false
        }

    private fun resetDecoder() = usableDecoder().reset()

    /** 第一次用到時才載入。讀寫失敗（例如空間不足、字典解壓不出來）換到下一個欄位時再試，不是每次按鍵都試； 其他失敗不重試：缺 `.so` 這種再試一次也一樣。 */
    private fun usableDecoder(): ZhuyinDecoder =
        decoder
            ?: run {
                    mayRetryLoading = false
                    try {
                        loadDecoder().also { isZhuyinUnavailable = false }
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
        mayRetryLoading = cause is IOException
        return NoCandidates
    }

    private fun publish() {
        val current = session
        _state.value =
            if (current == null) {
                // 留著原本那一頁：鍵盤收起的動畫還在播，不要先跳成別頁。
                _state.value.copy(
                    input = InputState.EMPTY,
                    isShifted = false,
                    isZhuyinUnavailable = isZhuyinUnavailable,
                )
            } else {
                ImeUiState(
                    current.navigator.current,
                    current.chain.state.value,
                    current.shift.active.value,
                    isZhuyinUnavailable,
                    current.navigator.hasZhuyin,
                    current.navigator.emoji,
                )
            }
    }

    private inner class Session(
        var info: FieldInfo,
        var connection: FieldConnection,
        val navigator: KeyboardNavigator,
        /** 在這一欄按過的退格鍵；其他鍵不記，否則密碼會照順序留在記憶體裡。有些 App 每刪一個字就重新連線，所以可能是同一欄時要沿用，連刪才不會中斷。 */
        val pressed: MutableSet<KeyData>,
    ) : ImeContextProvider {
        val shift = ShiftLatch()
        var chain = newChain()
            private set

        override val currentInputType: ImeInputType
            get() = info.type

        var lastCommitAt = NEVER
            private set

        override fun commitText(text: String) {
            // 先記時間：App 對這次上屏的反應不會早於送出的那一刻。
            lastCommitAt = clock()
            connection.commitText(text)
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
            connection.deleteSurroundingText(beforeLength, afterLength)

        override fun sendKey(keyCode: Int) = connection.sendKey(keyCode)

        fun rebuildChain() {
            chain = newChain()
        }

        private fun newChain() =
            ProcessorChain(defaultProcessors(usableDecoder(), this, shift), this)
    }

    private companion object {
        /** 重新連線是 App 收到文字後的反應，隔這麼久才來的就不是。 */
        const val KEEP_COMPOSING_MS = 500L
        const val NEVER = Long.MIN_VALUE / 2
    }

    private object NoCandidates : ZhuyinDecoder {
        override fun input(buffer: String): List<Candidate> = emptyList()

        override fun commit(candidate: Candidate) = Unit

        override fun reset() = Unit
    }
}
