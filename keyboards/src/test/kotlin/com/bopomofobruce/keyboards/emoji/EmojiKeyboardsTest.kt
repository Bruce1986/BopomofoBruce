package com.bopomofobruce.keyboards.emoji

import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyboardDef
import com.bopomofobruce.common.emoji.EmojiCatalog
import com.bopomofobruce.common.emoji.EmojiCategory
import com.bopomofobruce.common.emoji.KaomojiCatalog
import com.bopomofobruce.common.emoji.KaomojiCategory
import com.bopomofobruce.keyboards.Keyboards
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class EmojiKeyboardsTest {
    private val allPages = EmojiKeyboards.emojiPages + EmojiKeyboards.kaomojiPages

    private fun KeyboardDef.actions() = rows.flatten().map { it.action }

    private fun KeyboardDef.keyLabelled(label: String) = rows.flatten().single { it.label == label }

    private fun targetOf(page: KeyboardDef, label: String) =
        EmojiActions.targetKeyboardId(page.keyLabelled(label).action)

    @Test
    fun `typing every content key yields the whole catalog in order`() {
        assertEquals(
            EmojiCategory.entries.flatMap(EmojiCatalog::emojisOf),
            EmojiKeyboards.emojiPages.flatMap {
                it.actions().mapNotNull(EmojiActions::insertedText)
            },
        )
        assertEquals(
            KaomojiCategory.entries.flatMap(KaomojiCatalog::kaomojisOf),
            EmojiKeyboards.kaomojiPages.flatMap {
                it.actions().mapNotNull(EmojiActions::insertedText)
            },
        )
    }

    @Test
    fun `every page marks exactly the tab of its own category`() {
        fun marked(id: String) =
            EmojiKeyboards.byId(id)!!
                .rows
                .flatten()
                .filter { EmojiKeyboards.isTabOf(it, id) }
                .map { EmojiKeyboards.tabName(it) }
        for (page in allPages) assertEquals(1, marked(page.id).size, page.id)
        assertEquals(listOf("食物分類"), marked("emoji-food-1"))
        assertEquals(listOf("食物分類"), marked("emoji-food-2"))
        assertEquals(listOf("不悅分類"), marked("kaomoji-angry"))
    }

    @Test
    fun `content keys show exactly what they insert`() {
        for (key in allPages.flatMap { it.rows.flatten() }) {
            EmojiActions.insertedText(key.action)?.let { assertEquals(it, key.label) }
        }
    }

    @Test
    fun `every page has one tab row, full content rows and one control row`() {
        for (page in EmojiKeyboards.emojiPages) {
            assertEquals(listOf(8, 8, 8, 8, 8, 6), page.rows.map { it.size }, page.id)
        }
        for (page in EmojiKeyboards.kaomojiPages) {
            assertEquals(listOf(5, 3, 3, 3, 3, 5), page.rows.map { it.size }, page.id)
        }
    }

    @Test
    fun `rows of one keyboard are equally wide, so no row is squeezed into the middle`() {
        for (page in allPages) {
            val widths = page.rows.dropLast(1).map { row -> row.map { it.weight }.sum() }
            for (width in widths) assertEquals(widths.first(), width, 0.001f, page.id)
        }
    }

    @Test
    fun `tabs lead to the first page of each category in order`() {
        val emojiTabs = EmojiCategory.entries.map { EmojiKeyboards.emojiPageId(it, page = 0) }
        val kaomojiTabs = KaomojiCategory.entries.map { EmojiKeyboards.kaomojiPageId(it) }
        for (page in EmojiKeyboards.emojiPages) {
            assertEquals(
                emojiTabs,
                page.rows.first().map { EmojiActions.targetKeyboardId(it.action) },
            )
        }
        for (page in EmojiKeyboards.kaomojiPages) {
            assertEquals(
                kaomojiTabs,
                page.rows.first().map { EmojiActions.targetKeyboardId(it.action) },
            )
        }
    }

    @Test
    fun `next and previous walk all emoji pages in order and wrap around`() {
        val ids = EmojiKeyboards.emojiPages.map { it.id }
        assertEquals(
            ids.drop(1) + ids.first(),
            EmojiKeyboards.emojiPages.map { targetOf(it, "下頁") },
        )
        assertEquals(
            listOf(ids.last()) + ids.dropLast(1),
            EmojiKeyboards.emojiPages.map { targetOf(it, "上頁") },
        )
    }

    @Test
    fun `emoji and kaomoji link to each other`() {
        val firstEmojiId = EmojiKeyboards.emojiPageId(EmojiCategory.SMILEYS, page = 0)
        val firstKaomojiId = EmojiKeyboards.kaomojiPageId(KaomojiCategory.LAUGH)
        for (page in EmojiKeyboards.emojiPages) {
            assertEquals(firstKaomojiId, targetOf(page, "顏文字"), page.id)
        }
        for (page in EmojiKeyboards.kaomojiPages) {
            assertEquals(firstEmojiId, targetOf(page, "表情"), page.id)
        }
    }

    @Test
    fun `every page id is unique and every switch key resolves`() {
        assertEquals(allPages.size, allPages.map { it.id }.toSet().size)
        for (page in allPages) assertEquals(page, EmojiKeyboards.byId(page.id))
        val dangling =
            allPages
                .flatMap { it.actions() }
                .mapNotNull(EmojiActions::targetKeyboardId)
                .filter { EmojiKeyboards.byId(it) == null }
        assertEquals(emptyList<String>(), dangling)
        assertNull(EmojiKeyboards.byId("zhuyin-4x10-portrait"))
    }

    @Test
    fun `control keys do what their labels say`() {
        for (page in allPages) {
            assertEquals(
                KeyAction.Custom(Keyboards.GENERIC_BACK_CUSTOM_ID),
                page.keyLabelled("返回").action,
            )
            assertEquals(KeyAction.Backspace, page.keyLabelled("⌫").action, page.id)
            assertEquals(KeyAction.Enter, page.keyLabelled("⏎").action, page.id)
        }
        for (page in EmojiKeyboards.kaomojiPages) {
            assertEquals(KeyAction.Space, page.keyLabelled("空白").action, page.id)
            assertEquals(2f, page.keyLabelled("空白").weight, page.id)
        }
    }

    @Test
    fun `tabs show the category icon or name`() {
        for (page in EmojiKeyboards.emojiPages) {
            assertEquals(
                EmojiCategory.entries.map { it.tabEmoji },
                page.rows.first().map { it.label },
            )
        }
        for (page in EmojiKeyboards.kaomojiPages) {
            assertEquals(listOf("笑", "汗", "驚", "悲", "不悅"), page.rows.first().map { it.label })
        }
    }

    @Test
    fun `the two action readers never claim each other's or anyone else's ids`() {
        val insert = EmojiActions.insertText("😀")
        val pageId = EmojiKeyboards.emojiPageId(EmojiCategory.FOOD, page = 0)
        val show = EmojiActions.showKeyboard(pageId)
        assertEquals("😀", EmojiActions.insertedText(insert))
        assertNull(EmojiActions.targetKeyboardId(insert))
        assertEquals(pageId, EmojiActions.targetKeyboardId(show))
        assertNull(EmojiActions.insertedText(show))

        assertThrows(IllegalArgumentException::class.java) { EmojiActions.insertText("") }
        assertThrows(IllegalArgumentException::class.java) { EmojiActions.showKeyboard("") }

        val others =
            Keyboards.all.flatMap { it.actions() } +
                listOf(KeyAction.Custom("insert_text:"), KeyAction.Custom("show_keyboard:"))
        for (action in others) {
            assertNull(EmojiActions.insertedText(action), "$action")
            assertNull(EmojiActions.targetKeyboardId(action), "$action")
        }
    }
}
