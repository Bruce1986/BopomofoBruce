package com.bopomofobruce.ime

import com.bopomofobruce.common.ImeInputType
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyboardDef
import com.bopomofobruce.keyboards.Keyboards
import com.bopomofobruce.keyboards.emoji.EmojiActions
import com.bopomofobruce.keyboards.emoji.EmojiKeyboards

/** 一頁鍵盤；直向、橫向是同一頁的兩種排法。 */
enum class KeyboardPage(
    private val portrait: () -> KeyboardDef,
    private val landscape: () -> KeyboardDef,
) {
    ZHUYIN({ Keyboards.zhuyin4x10Portrait }, { Keyboards.zhuyin4x10Landscape }),
    ENGLISH({ Keyboards.qwertyStandardPortrait }, { Keyboards.qwertyStandardLandscape }),
    SYMBOL({ Keyboards.symbolStandard }, { Keyboards.symbolStandard }),
    PASSWORD({ Keyboards.passwordQwerty }, { Keyboards.passwordQwerty }),
    URL({ Keyboards.urlQwerty }, { Keyboards.urlQwerty }),
    NUMBER({ Keyboards.numericStandard }, { Keyboards.numericStandard }),
    PHONE({ Keyboards.phoneDialpad }, { Keyboards.phoneDialpad }),
    DATE_TIME({ Keyboards.datetimeStandard }, { Keyboards.datetimeStandard }),

    /** emoji 與顏文字共用這一頁；現在是其中哪一份看 [KeyboardNavigator.emoji]。 */
    EMOJI({ EmojiKeyboards.firstPage }, { EmojiKeyboards.firstPage });

    fun layout(isLandscape: Boolean): KeyboardDef = if (isLandscape) landscape() else portrait()
}

/**
 * 決定現在顯示哪一頁（owner 2026-12-25 裁決 W2 前置 §1、§1b、§2b）。非 thread-safe，和處理鏈在同一個執行緒上用。
 *
 * 用堆疊記來源：符號頁疊在原本的鍵盤上，「返回」彈出一層；注音與英文是主鍵盤，切換時整個換掉，不往上疊。
 */
class KeyboardNavigator(
    type: ImeInputType = ImeInputType.TEXT,
    isAsciiOnly: Boolean = false,
    isPassword: Boolean = type == ImeInputType.PASSWORD,
) {
    /** 密碼欄不給用注音（owner 2026-12-27 裁決）：打字時注音與候選會明文顯示在畫面上。 */
    val hasZhuyin = !isPassword

    /** 這個欄位的英文鍵盤：密碼、網址欄有專用的，切語言時回到它，不要換成通用的。 */
    private val latin: KeyboardPage
    private val pages: ArrayDeque<KeyboardPage>

    init {
        val home =
            when (type) {
                ImeInputType.TEXT -> if (isAsciiOnly) KeyboardPage.ENGLISH else KeyboardPage.ZHUYIN
                ImeInputType.NUMBER -> KeyboardPage.NUMBER
                ImeInputType.PHONE -> KeyboardPage.PHONE
                ImeInputType.URL,
                ImeInputType.EMAIL -> KeyboardPage.URL
                ImeInputType.PASSWORD -> KeyboardPage.PASSWORD
                ImeInputType.DATE_TIME -> KeyboardPage.DATE_TIME
            }
        latin =
            if (home == KeyboardPage.PASSWORD || home == KeyboardPage.URL) home
            else KeyboardPage.ENGLISH
        pages = ArrayDeque(listOf(home))
    }

    val current: KeyboardPage
        get() = pages.last()

    /** 正在看的 emoji 或顏文字頁；不在 [KeyboardPage.EMOJI] 時是 null。 */
    var emoji: KeyboardDef? = null
        get() = field.takeIf { current == KeyboardPage.EMOJI }
        private set

    /** 處理切頁鍵。不是切頁鍵（或不認得的 `Custom` id）時回 false、不做事。 */
    fun handle(action: KeyAction): Boolean {
        EmojiActions.targetKeyboardId(action)?.let {
            return showEmoji(EmojiKeyboards.byId(it) ?: return false)
        }
        when (action) {
            KeyAction.SymbolToggle ->
                if (current == KeyboardPage.SYMBOL) goBack() else pages.addLast(KeyboardPage.SYMBOL)
            KeyAction.LanguageToggle ->
                switchTo(if (current == latin && hasZhuyin) KeyboardPage.ZHUYIN else latin)
            KeyAction.Custom(Keyboards.SWITCH_TO_ZHUYIN_CUSTOM_ID) ->
                switchTo(if (hasZhuyin) KeyboardPage.ZHUYIN else latin)
            KeyAction.Custom(Keyboards.GENERIC_BACK_CUSTOM_ID) -> goBack()
            KeyAction.Custom(Keyboards.SWITCH_TO_EMOJI_CUSTOM_ID) ->
                showEmoji(EmojiKeyboards.firstPage)
            else -> return false
        }
        return true
    }

    /** 在 emoji 各頁之間切換不往上疊，「返回」才會一次回到進來之前的鍵盤。 */
    private fun showEmoji(keyboard: KeyboardDef): Boolean {
        if (current != KeyboardPage.EMOJI) pages.addLast(KeyboardPage.EMOJI)
        emoji = keyboard
        return true
    }

    private fun switchTo(page: KeyboardPage) {
        pages.clear()
        pages.addLast(page)
    }

    /** 只剩一層時不動：沒有來源可回。 */
    private fun goBack() {
        if (pages.size > 1) pages.removeLast()
    }
}
