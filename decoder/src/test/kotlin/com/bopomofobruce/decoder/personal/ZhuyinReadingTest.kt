package com.bopomofobruce.decoder.personal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ZhuyinReadingTest {
    private fun keyOf(buffer: String) = ZhuyinReading.parse(buffer)?.key

    @Test
    fun `spellings of the same reading share one key`() {
        assertEquals("ㄇㄚ", keyOf("ㄇㄚ"))
        assertEquals("ㄇㄚ", keyOf("ㄇㄚ "))
        assertEquals("ㄋㄧˇ ㄏㄠˇ", keyOf("ㄋㄧˇㄏㄠˇ"))
        assertEquals("ㄋㄧˇ ㄏㄠˇ", keyOf(" ㄋㄧˇ  ㄏㄠˇ "))
        assertEquals("ㄍㄨㄥ ㄖㄣˊ", keyOf("ㄍㄨㄥ ㄖㄣˊ"))
    }

    @Test
    fun `a later symbol of the same kind replaces the earlier one, as in libchewing`() {
        assertEquals("ㄋㄧˇ", keyOf("ㄏㄋㄧˇ"))
        assertEquals("ㄋㄧˇ", keyOf("ㄧㄋˇ"))
        assertEquals("ㄋㄧˇ", keyOf("ㄋㄨㄧˇ"))
        assertEquals("ㄏㄠˇ", keyOf("ㄏㄚㄠˇ"))
        assertEquals("ㄖㄨㄣˊ", keyOf("ㄍㄨㄥㄖㄣˊ"))
    }

    @Test
    fun `every bopomofo symbol is accepted`() {
        for (symbol in 'ㄅ'..'ㄩ') assertEquals("${symbol}ˊ", keyOf("${symbol}ˊ"))
    }

    @Test
    fun `different tones and different syllable breaks stay apart`() {
        val tones = listOf("ㄇㄚ", "ㄇㄚˊ", "ㄇㄚˇ", "ㄇㄚˋ", "ㄇㄚ˙")
        assertEquals(tones, tones.map(::keyOf))
        assertEquals("ㄒㄧ ㄢ", keyOf("ㄒㄧ ㄢ"))
        assertEquals("ㄒㄧㄢ", keyOf("ㄒㄧㄢ"))
    }

    @Test
    fun `syllables are counted by tone marks and separating spaces`() {
        assertEquals(1, ZhuyinReading.parse("ㄇㄚ ")?.syllableCount)
        assertEquals(2, ZhuyinReading.parse("ㄒㄧ ㄢ")?.syllableCount)
        assertEquals(3, ZhuyinReading.parse("ㄊㄞˊㄅㄟˇㄓㄢˋ")?.syllableCount)
    }

    @Test
    fun `buffers that are not a sequence of syllables have no reading`() {
        for (buffer in listOf("", "  ", "ˇ", "ㄋㄧˇˇ", "abc", "ㄋㄧˇa", "你")) {
            assertNull(keyOf(buffer), "'$buffer'")
        }
    }

    @Test
    fun `readings can be split and joined by syllable`() {
        val reading = ZhuyinReading.parse("ㄊㄞˊㄅㄟˇㄓㄢˋ")!!
        assertEquals("ㄊㄞˊ ㄅㄟˇ", reading.take(2).key)
        assertEquals("ㄓㄢˋ", reading.drop(2).key)
        assertEquals(reading, reading.take(1) + reading.drop(1))
        assertEquals(true, reading.startsWith(reading.take(2)))
        // ㄒㄧ 是 ㄒㄧㄢ 的字首，但不是它的第一個音節。
        assertEquals(false, ZhuyinReading.parse("ㄒㄧㄢ")!!.startsWith(ZhuyinReading.parse("ㄒㄧ")!!))
    }
}
