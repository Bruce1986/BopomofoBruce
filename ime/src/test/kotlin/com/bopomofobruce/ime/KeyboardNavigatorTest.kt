package com.bopomofobruce.ime

import com.bopomofobruce.common.ImeInputType
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyAction.Custom
import com.bopomofobruce.common.KeyAction.LanguageToggle
import com.bopomofobruce.common.KeyAction.SymbolToggle
import com.bopomofobruce.ime.KeyboardPage.DATE_TIME
import com.bopomofobruce.ime.KeyboardPage.EMOJI
import com.bopomofobruce.ime.KeyboardPage.ENGLISH
import com.bopomofobruce.ime.KeyboardPage.NUMBER
import com.bopomofobruce.ime.KeyboardPage.PASSWORD
import com.bopomofobruce.ime.KeyboardPage.PHONE
import com.bopomofobruce.ime.KeyboardPage.SYMBOL
import com.bopomofobruce.ime.KeyboardPage.URL
import com.bopomofobruce.ime.KeyboardPage.ZHUYIN
import com.bopomofobruce.keyboards.Keyboards
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KeyboardNavigatorTest {
    private val back = Custom("switch_back")
    private val toZhuyin = Custom("switch_to_zhuyin")

    /** 從 [type] 的欄位開始，依序按 [actions]，回傳每一步之後的頁面。 */
    private fun walk(type: ImeInputType, vararg actions: KeyAction): List<KeyboardPage> {
        val navigator = KeyboardNavigator(type)
        return listOf(navigator.current) +
            actions.map {
                assertTrue(navigator.handle(it), "$it")
                navigator.current
            }
    }

    @Test
    fun `every kind of field starts on its own keyboard`() {
        val expected =
            mapOf(
                ImeInputType.TEXT to ZHUYIN,
                ImeInputType.NUMBER to NUMBER,
                ImeInputType.PHONE to PHONE,
                ImeInputType.URL to URL,
                ImeInputType.EMAIL to URL,
                ImeInputType.PASSWORD to PASSWORD,
                ImeInputType.DATE_TIME to DATE_TIME,
            )
        assertEquals(expected, ImeInputType.entries.associateWith { KeyboardNavigator(it).current })
    }

    @Test
    fun `the language key goes back and forth between zhuyin and English`() {
        assertEquals(
            listOf(ZHUYIN, ENGLISH, ZHUYIN),
            walk(ImeInputType.TEXT, LanguageToggle, LanguageToggle),
        )
    }

    @Test
    fun `the symbol key goes back and forth, wherever it was pressed`() {
        assertEquals(
            listOf(ZHUYIN, SYMBOL, ZHUYIN),
            walk(ImeInputType.TEXT, SymbolToggle, SymbolToggle),
        )
        assertEquals(
            listOf(ZHUYIN, ENGLISH, SYMBOL, ENGLISH),
            walk(ImeInputType.TEXT, LanguageToggle, SymbolToggle, back),
        )
        assertEquals(
            listOf(PASSWORD, SYMBOL, PASSWORD),
            walk(ImeInputType.PASSWORD, SymbolToggle, back),
        )
    }

    @Test
    fun `url fields keep their own Latin keyboard`() {
        assertEquals(
            listOf(URL, SYMBOL, URL, SYMBOL, ZHUYIN, URL),
            walk(
                ImeInputType.URL,
                SymbolToggle,
                LanguageToggle,
                SymbolToggle,
                toZhuyin,
                LanguageToggle,
            ),
        )
    }

    @Test
    fun `no key leads to zhuyin in a password field`() {
        assertEquals(
            listOf(PASSWORD, SYMBOL, PASSWORD, SYMBOL, PASSWORD, PASSWORD),
            walk(
                ImeInputType.PASSWORD,
                SymbolToggle,
                LanguageToggle,
                SymbolToggle,
                toZhuyin,
                LanguageToggle,
            ),
        )
        for (type in ImeInputType.entries) {
            assertEquals(type != ImeInputType.PASSWORD, KeyboardNavigator(type).hasZhuyin, "$type")
        }
        val pin = KeyboardNavigator(ImeInputType.NUMBER, isPassword = true)
        for (action in listOf(LanguageToggle, LanguageToggle, SymbolToggle, toZhuyin)) {
            pin.handle(action)
            assertFalse(pin.current == ZHUYIN, "$action")
        }
    }

    @Test
    fun `changing the language from the symbol page forgets where it came from`() {
        assertEquals(
            listOf(ZHUYIN, SYMBOL, ENGLISH, ENGLISH),
            walk(ImeInputType.TEXT, SymbolToggle, LanguageToggle, back),
        )
    }

    @Test
    fun `emoji pages are one level above the symbol page`() {
        val toEmoji = Custom("switch_to_emoji")
        val food = Custom("show_keyboard:emoji-food-1")
        val laugh = Custom("show_keyboard:kaomoji-laugh")
        assertEquals(
            listOf(PASSWORD, SYMBOL, EMOJI, EMOJI, EMOJI, SYMBOL, PASSWORD),
            walk(ImeInputType.PASSWORD, SymbolToggle, toEmoji, food, laugh, back, back),
        )
        val navigator = KeyboardNavigator()
        val seen =
            listOf(SymbolToggle, toEmoji, food, laugh, back, toEmoji, LanguageToggle).map {
                navigator.handle(it)
                navigator.emoji?.id
            }
        assertEquals(
            listOf(
                null,
                "emoji-smileys-1",
                "emoji-food-1",
                "kaomoji-laugh",
                null,
                "emoji-smileys-1",
                null,
            ),
            seen,
        )
        // 在 emoji 上面再疊一頁時，不可以還說自己是 emoji 頁；回來時還是剛才那一頁。
        val covered = KeyboardNavigator()
        val shown =
            listOf(food, SymbolToggle, back).map {
                covered.handle(it)
                covered.emoji?.id
            }
        assertEquals(listOf("emoji-food-1", null, "emoji-food-1"), shown)
        assertFalse(navigator.handle(Custom("show_keyboard:nowhere")))
        assertEquals(ENGLISH, navigator.current)
    }

    @Test
    fun `other keys are not handled`() {
        val navigator = KeyboardNavigator()
        for (action in listOf(KeyAction.Enter, KeyAction.Shift, Custom("unknown"))) {
            assertFalse(navigator.handle(action))
        }
        assertEquals(ZHUYIN, navigator.current)
    }

    @Test
    fun `each page shows its own keyboard`() {
        val expected =
            mapOf(
                ZHUYIN to ("zhuyin-4x10-portrait" to "zhuyin-4x10-landscape"),
                KeyboardPage.ENGLISH to ("qwerty-standard-portrait" to "qwerty-standard-landscape"),
                KeyboardPage.SYMBOL to ("symbol-standard-page1" to "symbol-standard-page1"),
                KeyboardPage.PASSWORD to ("password-qwerty" to "password-qwerty"),
                KeyboardPage.URL to ("url-qwerty" to "url-qwerty"),
                KeyboardPage.NUMBER to ("numeric-standard" to "numeric-standard"),
                KeyboardPage.PHONE to ("phone-dialpad" to "phone-dialpad"),
                KeyboardPage.DATE_TIME to ("datetime-standard" to "datetime-standard"),
                KeyboardPage.EMOJI to ("emoji-smileys-1" to "emoji-smileys-1"),
            )
        val shown = KeyboardPage.entries.associateWith { it.layout(false).id to it.layout(true).id }
        assertEquals(expected, shown)
    }

    @Test
    fun `every page-switch id is handled and every catalog keyboard has a page`() {
        for (id in Keyboards.PAGE_SWITCH_CUSTOM_IDS) assertTrue(
            KeyboardNavigator().handle(Custom(id))
        )
        val shown = KeyboardPage.entries.flatMap { listOf(it.layout(false), it.layout(true)) }
        assertEquals(
            Keyboards.all.map { it.id }.toSet() + "emoji-smileys-1",
            shown.map { it.id }.toSet(),
        )
        for (page in KeyboardPage.entries) {
            val (portrait, landscape) = listOf(page.layout(false).id, page.layout(true).id)
            assertFalse("landscape" in portrait, portrait)
            assertFalse("portrait" in landscape, landscape)
        }
    }
}
