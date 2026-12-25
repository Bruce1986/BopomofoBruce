package com.bopomofobruce.ime.chain

import android.view.KeyEvent
import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.ImeContextProvider
import com.bopomofobruce.common.InputEvent
import com.bopomofobruce.common.InputProcessor
import com.bopomofobruce.common.InputState
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.ProcessResult
import com.bopomofobruce.common.ZhuyinDecoder
import com.bopomofobruce.keyboards.Keyboards
import com.bopomofobruce.keyboards.emoji.EmojiActions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 預設的 processor chain，順序即優先序。每種 [KeyAction] 在 composing 空／非空時的行為：
 *
 * |輸入                                          |composing 空                  |composing 非空                        |
 * |--------------------------------------------|-----------------------------|------------------------------------|
 * |`Zhuyin(s)`                                 |buffer=`s`，查候選               |buffer 尾端接 `s`，用**完整** buffer 重查候選  |
 * |`Space`                                     |上屏 `" "`                     |見下方「空白鍵」                            |
 * |`CandidateSelected(i)`                      |無候選，忽略                       |上屏第 i 個候選；i 越界則忽略（不 fall through）   |
 * |`Backspace`                                 |`sendKey(KEYCODE_DEL)`       |只刪 buffer 最後一個 code point、不碰 context|
 * |`Enter`                                     |`sendKey(KEYCODE_ENTER)`     |上屏 composing 原文（不查候選）               |
 * |`Shift`                                     |切換一次性大寫鎖                     |同左（只影響之後的 `Character`）              |
 * |`Character(c)`                              |上屏 `c`（Shift 時轉大寫）           |上屏「整段 composing 的轉換結果 + c」          |
 * |`Reset` 事件                                  |放開 Shift、`decoder.reset()`、清空|同左，composing **丟棄不上屏**              |
 * |插字的 `Custom`（`.com`、`AM`、`PM`）              |上屏那段文字                       |上屏「composing 原文 + 那段文字」             |
 * |emoji、顏文字的 `Custom`                         |上屏那段文字                       |同 `Character`：上屏「轉換結果 + 那段文字」       |
 * |`SymbolToggle`／`LanguageToggle`／切頁的 `Custom`|`Unhandled`，交給上層             |同左，composing 保留                     |
 *
 * **空白鍵**（組字中）：最後一個音節還沒標聲調時當一聲，結束那個音節、不上屏；已經有聲調時才上屏 highlight 候選。沒有候選時什麼都不做：
 * 一個打錯的音節就會讓整串沒有候選，這時上屏原文等於把整串注音倒進輸入欄。要送原文用 Enter。
 *
 * **只選一部分**：候選的 `syllableCount` 比 composing 的音節少時，只上屏那一段，剩下的音節留在 composing 重新查候選。`Character`
 * 會接在後面上屏，所以剩下的音節依序用各自的第一候選一起上屏。
 *
 * 只選一部分時，[ZhuyinDecoder.commit] 之後還要為剩下的音節呼叫 [ZhuyinDecoder.input]。它若拋例外，文字不會上屏、state 不變，但 decoder
 * 已經被告知過這次選字；不先查再告知，是因為 decoder 只認得最近一次 `input` 給的候選。
 *
 * 選中候選時會先呼叫 [ZhuyinDecoder.commit]；送出原文（Enter、`.com` 這類插字鍵、沒有候選時的 `Character` 與 emoji）或退格到空時改呼叫
 * [ZhuyinDecoder.reset]，因為那不是 decoder 給的候選，要讓它知道這段組字結束了。所有上屏都經由 [ProcessorChain] 的 `TextCommit`
 * 處理，再由它餵 [InputEvent.TextCommitted] 回 chain。
 *
 * **長按**：processor 一律只看 `KeyPressed.key.action`。UI 層送長按時必須把 `KeyData.longPress.action` 包成新的
 * `KeyData` 再送，不能送原鍵。
 *
 * **service 的責任**：換輸入欄／結束輸入時送 [InputEvent.Reset]；處理回 `Unhandled` 的切換鍵與切頁的 `Custom`；單行欄位的 Enter
 * 動作（`performEditorAction`）要在進 chain 前自行攔下。退格與 Enter 的 `sendKey` 在 `process` 內同步執行、落在 dispatch
 * 的不可重入範圍內：context 實作不得在其中同步回呼 `dispatch`，要排到 service 的序列化 dispatcher。
 *
 * **例外**：decoder 拋的例外原樣拋給 service，由它送 [InputEvent.Reset] 回乾淨狀態（owner 2026-12-25
 * 裁決）。`decoder.reset()` 自己拋例外時 Reset 只做了一半——Shift 已放開，但 [ProcessorChain] 不更新 state，composing
 * 與候選都還在（之後的 Space／Enter／字元會把舊 composing 或舊候選上屏到新欄位）——所以 service 收到 Reset 的例外要重建 chain。
 */
fun defaultProcessors(
    decoder: ZhuyinDecoder,
    context: ImeContextProvider,
    shift: ShiftLatch,
): List<InputProcessor> =
    listOf(
        ResetProcessor(decoder, shift),
        ZhuyinProcessor(decoder),
        CandidateSelectionProcessor(decoder),
        BackspaceProcessor(decoder, context),
        EnterProcessor(decoder, context),
        ShiftProcessor(shift),
        InsertTextProcessor(decoder),
        DirectInputProcessor(decoder, shift),
    )

/**
 * 一次性 Shift：按一下讓下一個 [KeyAction.Character] 轉大寫，用掉即放開（其他鍵都不消耗）；再按一下取消。UI 可觀察 [active] 畫大寫鍵帽， 所以 UI 與
 * [defaultProcessors] 必須拿同一個實例，並與 chain 同生命週期。
 */
class ShiftLatch {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    internal fun toggle() {
        _active.value = !_active.value
    }

    /** 回傳按下時是否處於 Shift，並放開。 */
    internal fun consume(): Boolean = _active.value.also { _active.value = false }
}

private fun InputEvent.keyAction(): KeyAction? = (this as? InputEvent.KeyPressed)?.key?.action

/**
 * 以完整 [buffer] 查候選；候選依 score 降序（穩定排序，同分保留 decoder 原順序——見 `Candidate` KDoc「:ime 不依賴這點（會自行 sort）」）。
 */
private fun composingState(buffer: String, decoder: ZhuyinDecoder): InputState =
    if (buffer.isEmpty()) InputState.EMPTY
    else InputState(buffer, decoder.input(buffer).sortedByDescending { it.score }, 0)

/** 上屏 [candidate]（並回饋 decoder）；它沒用到的音節留下來繼續組字。 */
private fun select(candidate: Candidate, composing: String, decoder: ZhuyinDecoder) =
    commitAndGetRest(candidate, composing, decoder).let { rest ->
        ProcessResult.TextCommit(candidate.text, composingState(rest, decoder))
    }

private fun commitAndGetRest(
    candidate: Candidate,
    composing: String,
    decoder: ZhuyinDecoder,
): String {
    decoder.commit(candidate)
    return candidate.syllableCount?.let { dropSyllables(composing, it) }.orEmpty()
}

/** 不經選字直接上屏的注音；結尾代表一聲的空白不是使用者要的文字。 */
private fun rawText(composing: String): String = composing.trimEnd(' ')

/** 把整段 composing 轉成文字：先用 highlight 的候選，剩下的音節用各自的第一候選；沒有候選的部分用原文。 */
private fun convertAll(state: InputState, decoder: ZhuyinDecoder): String = buildString {
    var remaining = state
    while (remaining.composing.isNotEmpty()) {
        val candidate = remaining.candidates.getOrNull(remaining.cursorIndex)
        if (candidate == null) {
            append(rawText(remaining.composing))
            decoder.reset()
            break
        }
        append(candidate.text)
        remaining =
            composingState(commitAndGetRest(candidate, remaining.composing, decoder), decoder)
    }
}

internal class ResetProcessor(private val decoder: ZhuyinDecoder, private val shift: ShiftLatch) :
    InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        if (event != InputEvent.Reset) return ProcessResult.Unhandled
        shift.consume() // 先放開：decoder.reset() 拋例外時 Shift 也不會卡住
        decoder.reset()
        return ProcessResult.StateChanged(InputState.EMPTY)
    }
}

internal class ZhuyinProcessor(private val decoder: ZhuyinDecoder) : InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        val action = event.keyAction() as? KeyAction.Zhuyin ?: return ProcessResult.Unhandled
        return ProcessResult.StateChanged(composingState(state.composing + action.symbol, decoder))
    }
}

internal class CandidateSelectionProcessor(private val decoder: ZhuyinDecoder) : InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        if (event is InputEvent.CandidateSelected) {
            val candidate =
                state.candidates.getOrNull(event.index)
                    ?: return ProcessResult.StateChanged(state) // 過時的點擊：吃掉、不動
            return select(candidate, state.composing, decoder)
        }
        if (event.keyAction() != KeyAction.Space || state.composing.isEmpty()) {
            return ProcessResult.Unhandled
        }
        val highlighted =
            state.candidates.getOrNull(state.cursorIndex)
                ?: return ProcessResult.StateChanged(state)
        if (!endsWithOpenSyllable(state.composing)) {
            return select(highlighted, state.composing, decoder)
        }
        val closed = composingState(state.composing + " ", decoder)
        // 補上一聲不改變讀音，使用者 highlight 的候選通常還在，不要跳回第一個。
        val cursor = closed.candidates.indexOfFirst { it.text == highlighted.text }
        return ProcessResult.StateChanged(closed.copy(cursorIndex = cursor.coerceAtLeast(0)))
    }
}

internal class BackspaceProcessor(
    private val decoder: ZhuyinDecoder,
    private val context: ImeContextProvider,
) : InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        if (event.keyAction() != KeyAction.Backspace) return ProcessResult.Unhandled
        val buffer = state.composing
        if (buffer.isEmpty()) {
            // 送 DEL 鍵，刪什麼（含有選取範圍時）由編輯器依它自己的退格語意決定，IME 端不自己算刪幾個 code unit；
            // 實機上的效果尚未驗證。不用 deleteSurroundingText(1, 0)：它以 UTF-16 code unit 計數（見 ImeContextProvider
            // KDoc），照介面語意 (1, 0) 遇到游標前的補充平面字元會把 surrogate pair 切半（實機編輯器實際怎麼處理未驗證）。
            context.sendKey(KeyEvent.KEYCODE_DEL)
            return ProcessResult.StateChanged(state)
        }
        val shorter = buffer.substring(0, buffer.offsetByCodePoints(buffer.length, -1))
        if (shorter.isEmpty()) decoder.reset()
        return ProcessResult.StateChanged(composingState(shorter, decoder))
    }
}

internal class EnterProcessor(
    private val decoder: ZhuyinDecoder,
    private val context: ImeContextProvider,
) : InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        if (event.keyAction() != KeyAction.Enter) return ProcessResult.Unhandled
        if (state.composing.isNotEmpty()) {
            decoder.reset()
            return ProcessResult.TextCommit(rawText(state.composing), InputState.EMPTY)
        }
        // 單行欄位的 IME action（搜尋／前往）由 service 在進 chain 前攔下，不會走到這裡。
        context.sendKey(KeyEvent.KEYCODE_ENTER)
        return ProcessResult.StateChanged(state)
    }
}

internal class ShiftProcessor(private val shift: ShiftLatch) : InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        if (event.keyAction() != KeyAction.Shift) return ProcessResult.Unhandled
        shift.toggle()
        return ProcessResult.StateChanged(state)
    }
}

/** 插入固定文字的 [KeyAction.Custom] id → 文字。切頁的 id 不在這裡，由 service 處理。 */
internal val INSERTED_TEXT: Map<String, String> =
    mapOf(
        Keyboards.URL_INSERT_DOT_COM_CUSTOM_ID to ".com",
        Keyboards.INSERT_AM_CUSTOM_ID to "AM",
        Keyboards.INSERT_PM_CUSTOM_ID to "PM",
    )

/** composing 用原文送出，不替使用者選候選（owner 2026-12-25 裁決）；和 [KeyAction.Character] 不同。 */
internal class InsertTextProcessor(private val decoder: ZhuyinDecoder) : InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        val id = (event.keyAction() as? KeyAction.Custom)?.id
        val text = INSERTED_TEXT[id] ?: return ProcessResult.Unhandled
        if (state.composing.isNotEmpty()) decoder.reset()
        return ProcessResult.TextCommit(rawText(state.composing) + text, InputState.EMPTY)
    }
}

/**
 * 鏈尾。對 [KeyAction] 窮舉（不寫 `else`），新增變體時這個**實際會執行**的 processor 編譯失敗，強迫決定歸屬。
 *
 * emoji 與顏文字和 [KeyAction.Character] 一樣，先送出 composing 的轉換結果再接上去；不比照 `.com`，因為注音原文夾在句子和 emoji 之間沒有用。
 *
 * `SymbolToggle`／`LanguageToggle` 與其餘的 `Custom`（切頁或未知的 id）要換鍵盤，chain 做不到，一律回 `Unhandled` 交給
 * service。
 */
internal class DirectInputProcessor(
    private val decoder: ZhuyinDecoder,
    private val shift: ShiftLatch,
) : InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        val action = event.keyAction()
        val text =
            when (action) {
                is KeyAction.Character -> action.char.toString()
                KeyAction.Space -> " " // composing 非空的 Space 已由 CandidateSelectionProcessor 吃掉
                is KeyAction.Custom -> // emoji、顏文字；其餘交給 service，見 KDoc
                EmojiActions.insertedText(action) ?: return ProcessResult.Unhandled
                KeyAction.SymbolToggle,
                KeyAction.LanguageToggle -> return ProcessResult.Unhandled
                is KeyAction.Zhuyin,
                KeyAction.Backspace,
                KeyAction.Enter,
                KeyAction.Shift,
                null -> return ProcessResult.Unhandled // 前面的 processor 已處理／非按鍵事件
            }
        val prefix = convertAll(state, decoder)
        // Shift 放到 decoder.commit 之後才用掉：commit 拋例外時 Shift 仍保留，重按同一鍵還是大寫。
        val shifted = action is KeyAction.Character && shift.consume()
        return ProcessResult.TextCommit(
            // Kotlin 的 String.uppercase()（無參數）固定用 Locale.ROOT，不受系統語系影響
            // （土耳其語系下 'i' 仍轉成 'I'）；與已棄用、會跟系統語系走的 toUpperCase() 不同。
            // 測試 `shift uppercase ignores the default locale` 釘住此行為。
            prefix + (if (shifted) text.uppercase() else text),
            InputState.EMPTY,
        )
    }
}
