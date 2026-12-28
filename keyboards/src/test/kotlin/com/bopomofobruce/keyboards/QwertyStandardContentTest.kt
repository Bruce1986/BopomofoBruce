package com.bopomofobruce.keyboards

import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyboardDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QwertyStandardContentTest {
    private val both = listOf(Keyboards.qwertyStandardPortrait, Keyboards.qwertyStandardLandscape)

    private fun shortChars(keyboard: KeyboardDef) =
        keyboard.rows.flatten().mapNotNull { (it.action as? KeyAction.Character)?.char }

    private fun longChars(keyboard: KeyboardDef) =
        keyboard.rows.flatten().mapNotNull { (it.longPress?.action as? KeyAction.Character)?.char }

    @Test
    fun `an English sentence with numbers can be typed on both`() {
        val needed = ('a'..'z') + ('0'..'9') + ".,'\"?!:;-/()@#$%&*_=".toList()
        for (keyboard in both) {
            val reachable = (shortChars(keyboard) + longChars(keyboard)).toSet()
            assertEquals(emptySet<Char>(), needed.toSet() - reachable, keyboard.id)
        }
    }

    @Test
    fun `letters are where a QWERTY typist expects them`() {
        for (keyboard in both) {
            val letterRows =
                keyboard.rows
                    .map { row ->
                        row.mapNotNull { (it.action as? KeyAction.Character)?.char }
                            .filter { it.isLetter() }
                            .joinToString("")
                    }
                    .filter { it.isNotEmpty() }
            assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), letterRows, keyboard.id)
        }
    }

    @Test
    fun `holding the top letter row types the digits in portrait`() {
        val topRow = Keyboards.qwertyStandardPortrait.rows.first()
        val held = topRow.mapNotNull { (it.longPress?.action as? KeyAction.Character)?.char }
        assertEquals("1234567890", held.joinToString(""))
    }

    @Test
    fun `holding the top letter row types the extra symbols in landscape`() {
        val letterRow = Keyboards.qwertyStandardLandscape.rows[1]
        val held = letterRow.mapNotNull { (it.longPress?.action as? KeyAction.Character)?.char }
        assertEquals("~^+[]{}<>|", held.joinToString(""))
    }

    @Test
    fun `no character is offered twice`() {
        for (keyboard in both) {
            val all = shortChars(keyboard) + longChars(keyboard)
            assertEquals(all.toSet().size, all.size, keyboard.id)
        }
    }

    @Test
    fun `the landscape layout adds a digit row and loses nothing`() {
        val (portrait, landscape) = both
        assertEquals(('1'..'9') + '0', shortChars(landscape).take(10))
        val all = { k: KeyboardDef -> (shortChars(k) + longChars(k)).toSet() }
        assertEquals(emptySet<Char>(), all(portrait) - all(landscape))
        assertEquals(portrait.rowCount + 1, landscape.rowCount)
    }

    @Test
    fun `both have the editing keys and ways out to zhuyin and symbols`() {
        val needed =
            setOf(
                KeyAction.Shift,
                KeyAction.Backspace,
                KeyAction.Space,
                KeyAction.Enter,
                KeyAction.SymbolToggle,
                KeyAction.Custom(Keyboards.SWITCH_TO_ZHUYIN_CUSTOM_ID),
            )
        for (keyboard in both) {
            assertTrue(keyboard.rows.flatten().map { it.action }.containsAll(needed), keyboard.id)
        }
    }
}
