package com.bopomofobruce.keyboards.emoji

import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.KeyboardDef
import com.bopomofobruce.common.emoji.EmojiCatalog
import com.bopomofobruce.common.emoji.EmojiCategory
import com.bopomofobruce.common.emoji.KaomojiCatalog
import com.bopomofobruce.common.emoji.KaomojiCategory
import com.bopomofobruce.keyboards.Keyboards
import com.bopomofobruce.keyboards.StaticKeyboardDef

/**
 * emoji 與顏文字鍵盤。每一頁是一份固定列數的 [KeyboardDef]：第一列分類頁籤、中間內容、最後一列控制鍵，`:ime` 用畫一般鍵盤的方式就能畫，不需要捲動。
 *
 * 不放進 [Keyboards.all]：那份清單的測試要求每個 `Custom` id 逐一登記，這裡的 id 帶內容（見 [EmojiActions]），改由本套件自己的測試守。
 *
 * 入口是符號頁的「表情」鍵（owner 2026-12-25 裁決），開 [firstPage]。`:ime` 用堆疊記來源，所以「密碼 → 符號 → emoji」按兩次返回回得到密碼鍵盤。
 */
object EmojiKeyboards {
    const val EMOJI_COLUMNS: Int = 8
    const val KAOMOJI_COLUMNS: Int = 3
    const val CONTENT_ROWS: Int = 4

    /** 依分類順序排好的所有 emoji 頁；一個分類可能有多頁。 */
    val emojiPages: List<KeyboardDef> by lazy { buildEmojiPages() }

    val firstPage: KeyboardDef
        get() = emojiPages.first()

    /** 顏文字頁，一個分類一頁。 */
    val kaomojiPages: List<KeyboardDef> by lazy { buildKaomojiPages() }

    private val pagesById: Map<String, KeyboardDef> by lazy {
        (emojiPages + kaomojiPages).associateBy { it.id }
    }

    /** 查 [EmojiActions.targetKeyboardId] 給的 id；不認得時回 null。 */
    fun byId(id: String): KeyboardDef? = pagesById[id]

    /** 分類頁籤給螢幕閱讀器念的名稱；不是頁籤時回 null。頁籤的圖案和會上屏的 emoji 長得一樣，不能照著念。 */
    fun tabName(key: KeyData): String? =
        emojiTab(key)?.let { "${it.spokenName}分類" } ?: kaomojiTab(key)?.let { "${it.tabLabel}分類" }

    /** [key] 是不是 [keyboardId] 那一頁所屬分類的頁籤。 */
    fun isTabOf(key: KeyData, keyboardId: String): Boolean =
        emojiTab(key)?.let { keyboardId.startsWith("emoji-${it.id}-") }
            ?: kaomojiTab(key)?.let { keyboardId == kaomojiPageId(it) }
            ?: false

    private fun emojiTab(key: KeyData): EmojiCategory? =
        EmojiCategory.entries.find {
            it.tabEmoji == key.label && key.action == EmojiActions.showKeyboard(emojiPageId(it, 0))
        }

    private fun kaomojiTab(key: KeyData): KaomojiCategory? =
        KaomojiCategory.entries.find {
            it.tabLabel == key.label && key.action == EmojiActions.showKeyboard(kaomojiPageId(it))
        }

    internal fun emojiPageId(category: EmojiCategory, page: Int) =
        "emoji-${category.id}-${page + 1}"

    internal fun kaomojiPageId(category: KaomojiCategory) = "kaomoji-${category.id}"

    private fun buildEmojiPages(): List<KeyboardDef> {
        val pages =
            EmojiCategory.entries.flatMap { category ->
                EmojiCatalog.emojisOf(category).chunked(EMOJI_COLUMNS * CONTENT_ROWS).mapIndexed {
                    index,
                    emojis ->
                    emojiPageId(category, index) to emojis
                }
            }
        val tabs =
            EmojiCategory.entries.map { showKeyboardKey(it.tabEmoji, emojiPageId(it, page = 0)) }
        return pages.mapIndexed { index, (id, emojis) ->
            val previousId = pages[(index + pages.size - 1) % pages.size].first
            val nextId = pages[(index + 1) % pages.size].first
            val controls =
                listOf(
                    backKey(),
                    showKeyboardKey("顏文字", kaomojiPageId(KaomojiCategory.entries.first())),
                    showKeyboardKey("上頁", previousId),
                    showKeyboardKey("下頁", nextId),
                    backspaceKey(),
                    enterKey(),
                )
            StaticKeyboardDef(
                id,
                listOf(tabs) + emojis.map(::insertTextKey).chunked(EMOJI_COLUMNS) + listOf(controls),
            )
        }
    }

    private fun buildKaomojiPages(): List<KeyboardDef> {
        val tabs = KaomojiCategory.entries.map { showKeyboardKey(it.tabLabel, kaomojiPageId(it)) }
        val controls =
            listOf(
                backKey(),
                showKeyboardKey("表情", emojiPageId(EmojiCategory.entries.first(), page = 0)),
                KeyData("空白", KeyAction.Space, weight = 2f),
                backspaceKey(),
                enterKey(),
            )
        return KaomojiCategory.entries.map { category ->
            val content =
                KaomojiCatalog.kaomojisOf(category).map {
                    // 和頁籤列一樣寬；不加寬的話，`:ime` 會把這幾列當成比較短的列，縮在中間。
                    insertTextKey(it).copy(weight = tabs.size.toFloat() / KAOMOJI_COLUMNS)
                }
            StaticKeyboardDef(
                kaomojiPageId(category),
                listOf(tabs) + content.chunked(KAOMOJI_COLUMNS) + listOf(controls),
            )
        }
    }

    private fun insertTextKey(text: String) = KeyData(text, EmojiActions.insertText(text))

    private fun showKeyboardKey(label: String, keyboardId: String) =
        KeyData(label, EmojiActions.showKeyboard(keyboardId))

    private fun backKey() = KeyData("返回", KeyAction.Custom(Keyboards.GENERIC_BACK_CUSTOM_ID))

    private fun backspaceKey() = KeyData("⌫", KeyAction.Backspace)

    private fun enterKey() = KeyData("⏎", KeyAction.Enter)
}
