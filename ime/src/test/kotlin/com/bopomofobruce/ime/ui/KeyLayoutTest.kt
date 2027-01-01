package com.bopomofobruce.ime.ui

import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.KeyboardDimens
import com.bopomofobruce.common.LongPressData
import com.bopomofobruce.keyboards.Keyboards
import com.bopomofobruce.keyboards.emoji.EmojiKeyboards
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KeyLayoutTest {
    private val a =
        KeyData(
            "a",
            KeyAction.Character('a'),
            longPress = LongPressData(":", KeyAction.Character(':')),
        )
    private val shift = KeyData("⇧", KeyAction.Shift)

    @Test
    fun `short rows are centred, the control row fills the width`() {
        val gaps = sideGaps(Keyboards.passwordQwerty.rows)
        assertEquals(listOf(0f, 0.5f, 0.2f, 0f), gaps.map { Math.round(it * 100) / 100f })
        // 控制列比較寬時，不可以反過來把其他列擠小。
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f), sideGaps(Keyboards.phoneDialpad.rows))
    }

    @Test
    fun `letters are the same width in every row of every keyboard`() {
        for (keyboard in Keyboards.all) {
            val widths =
                keyboard.rows.zip(sideGaps(keyboard.rows)).filterNot { (row, _) ->
                    row.any { it.action == KeyAction.Enter }
                }
            val totals = widths.map { (row, gap) -> row.map { it.weight }.sum() + 2 * gap }
            assertTrue(totals.max() - totals.min() < 0.001f, keyboard.id)
            assertTrue(sideGaps(keyboard.rows).all { it >= 0f }, keyboard.id)
        }
    }

    @Test
    fun `keys shrink so that the field stays visible in landscape`() {
        val dimens = KeyboardDimens(48f, rowGapDp = 5f, keyGapDp = 4f, candidateRowHeightDp = 44f)
        assertEquals(48f, keyHeightDp(dimens, rowCount = 5, screenHeightDp = 900, 24f))
        for (bar in listOf(0f, 24f)) {
            for ((rows, screen) in listOf(6 to 411, 5 to 360, 6 to 320)) {
                val height = keyHeightDp(dimens, rows, screen, bar)
                val total = bar + 44f + 2 * 4f + (rows - 1) * 5f + rows * height
                assertEquals(screen * 0.6f, total, 0.01f)
            }
        }
        assertEquals(0f, keyHeightDp(dimens, rowCount = 6, screenHeightDp = 50, 0f)) // 不可以是負的
        // 沒有任何一排、又剛好沒有剩餘高度時，0 / 0 會是 NaN。
        val empty = KeyboardDimens(48f, rowGapDp = 0f, keyGapDp = 0f, candidateRowHeightDp = 0f)
        assertEquals(0f, keyHeightDp(empty, rowCount = 0, screenHeightDp = 0, 0f))
    }

    @Test
    fun `a screen reader can tell apart keys that do different things on the same emoji page`() {
        for (page in EmojiKeyboards.emojiPages + EmojiKeyboards.kaomojiPages) {
            val byName = page.rows.flatten().groupBy { spokenLabel(it, isShifted = false) }
            for ((name, keys) in byName) {
                assertEquals(1, keys.map { it.action }.distinct().size, "${page.id}: $name")
            }
        }
    }

    @Test
    fun `text is shrunk only when it does not fit`() {
        assertEquals(1f, fitScale(content = 60, available = 60))
        assertEquals(0.5f, fitScale(content = 60, available = 30))
    }

    @Test
    fun `the zhuyin key is shown only where zhuyin may be typed`() {
        val symbols = Keyboards.symbolStandard
        assertEquals(symbols, shownKeyboard(symbols, hasZhuyin = true))
        val shown = shownKeyboard(symbols, hasZhuyin = false).rows.flatten()
        assertEquals(symbols.rows.flatten().filter { it.label != "注音" }, shown)
        assertEquals(symbols.rows.flatten().size - 1, shown.size)
    }

    @Test
    fun `labels follow shift`() {
        assertEquals("A", shownLabel(a, isShifted = true))
        assertEquals("a", shownLabel(a, isShifted = false))
        assertEquals("⇧", shownLabel(shift, isShifted = true))
    }

    @Test
    fun `a long press is sent as a key of its own`() {
        assertEquals(KeyData(":", KeyAction.Character(':')), longPressed(a))
        assertNull(longPressed(shift))
    }

    @Test
    fun `every key on every keyboard has something a screen reader can say`() {
        val symbols = setOf("⌫", "⏎", "⇧")
        for (key in Keyboards.all.flatMap { it.rows.flatten() }) {
            for (isShifted in listOf(true, false)) {
                assertTrue(spokenLabel(key, isShifted) !in symbols, key.label)
                assertTrue(spokenLabel(key, isShifted).isNotBlank(), key.label)
            }
        }
    }
}
