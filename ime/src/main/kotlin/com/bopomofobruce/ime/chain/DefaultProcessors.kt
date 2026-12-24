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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 預設的 processor chain，順序即優先序。每種 [KeyAction] 在 composing 空／非空時的行為：
 *
 * |輸入                                      |composing 空                  |composing 非空                        |
 * |----------------------------------------|-----------------------------|------------------------------------|
 * |`Zhuyin(s)`                             |buffer=`s`，查候選               |buffer 尾端接 `s`，用**完整** buffer 重查候選  |
 * |`Space`                                 |上屏 `" "`                     |見下方「空白鍵」                            |
 * |`CandidateSelected(i)`                  |無候選，忽略                       |上屏第 i 個候選；i 越界則忽略（不 fall through）   |
 * |`Backspace`                             |`sendKey(KEYCODE_DEL)`       |只刪 buffer 最後一個 code point、不碰 context|
 * |`Enter`                                 |`sendKey(KEYCODE_ENTER)`     |上屏 composing 原文（不查候選）               |
 * |`Shift`                                 |切換一次性大寫鎖                     |同左（只影響之後的 `Character`）              |
 * |`Character(c)`                          |上屏 `c`（Shift 時轉大寫）           |上屏「整段 composing 的轉換結果 + c」          |
 * |`Reset` 事件                              |放開 Shift、`decoder.reset()`、清空|同左，composing **丟棄不上屏**              |
 * |`SymbolToggle`／`LanguageToggle`／`Custom`|`Unhandled`，交給上層             |同左，composing 保留                     |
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
 * 選中候選時會先呼叫 [ZhuyinDecoder.commit]；送出原文（Enter／無候選的 Space、Character）不呼叫，因為那不是 decoder 給的候選。 所有上屏都經由
 * [ProcessorChain] 的 `TextCommit` 處理，再由它餵 [InputEvent.TextCommitted] 回 chain。
 *
 * **長按**：processor 一律只看 `KeyPressed.key.action`。UI 層送長按時必須把 `KeyData.longPress.action` 包成新的
 * `KeyData` 再送，不能送原鍵。
 *
 * **service 的責任**：換輸入欄／結束輸入時送 [InputEvent.Reset]；處理回 `Unhandled` 的切換鍵與 `Custom`；單行欄位的 Enter
 * 動作（`performEditorAction`）要在進 chain 前自行攔下。退格與 Enter 的 `sendKey` 在 `process` 內同步執行、落在 dispatch
 * 的不可重入範圍內：context 實作不得在其中同步回呼 `dispatch`，要排到 service 的序列化 dispatcher。
 *
 * TODO(owner 裁決)：`decoder.reset()` 拋例外時 Reset 只做了一半——Shift 已放開，但 [ProcessorChain] 不更新
 *   state，composing 與候選都還在（之後的 Space／Enter／字元會把舊 composing 或舊候選上屏到新欄位）。裁決前 service 收到 Reset
 *   的例外要自行重建 chain；替代方案是這裡吞掉例外、照樣清空。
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
        EnterProcessor(context),
        ShiftProcessor(shift),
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
        return ProcessResult.StateChanged(composingState(shorter, decoder))
    }
}

internal class EnterProcessor(private val context: ImeContextProvider) : InputProcessor {
    override fun process(event: InputEvent, state: InputState): ProcessResult {
        if (event.keyAction() != KeyAction.Enter) return ProcessResult.Unhandled
        if (state.composing.isNotEmpty()) {
            return ProcessResult.TextCommit(rawText(state.composing), InputState.EMPTY)
        }
        // TODO(owner 裁決)：單行欄位的 IME action（搜尋／前往）需要 performEditorAction，:common 契約沒有；留給 W2-B2。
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

/**
 * 鏈尾。對 [KeyAction] 窮舉（不寫 `else`），新增變體時這個**實際會執行**的 processor 編譯失敗，強迫決定歸屬。
 *
 * TODO(owner 裁決)：`SymbolToggle`／`LanguageToggle` 的目的地鍵盤（`language_toggle` 目前沒有通用英數鍵盤可去）、`Custom` 的
 *   id 契約（`switch_to_zhuyin`／`switch_back`／`url_insert_dot_com` 見
 *   `docs/HANDOVER-W1-fixloop-20260811.md` §7； `insert_am`／`insert_pm` 見 `:keyboards` 的
 *   `datetime_standard.json`）。裁決前本包不定義任何目的地，一律回 `Unhandled` 交給上層。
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
                KeyAction.SymbolToggle,
                KeyAction.LanguageToggle,
                is KeyAction.Custom -> return ProcessResult.Unhandled // 交給上層，見 KDoc TODO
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
