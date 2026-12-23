package com.bopomofobruce.common.emoji

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EmojiCatalogTest {
    private val allEmojis = EmojiCategory.entries.flatMap(EmojiCatalog::emojisOf)
    private val allKaomojis = KaomojiCategory.entries.flatMap(KaomojiCatalog::kaomojisOf)

    @Test
    fun `there are 8 emoji and 5 kaomoji categories with unique ids`() {
        assertEquals(8, EmojiCategory.entries.map { it.id }.toSet().size)
        assertEquals(5, KaomojiCategory.entries.map { it.id }.toSet().size)
    }

    @Test
    fun `every emoji category fills exactly two pages of 32`() {
        assertEquals(
            EmojiCategory.entries.associateWith { 64 },
            EmojiCategory.entries.associateWith { EmojiCatalog.emojisOf(it).size },
        )
    }

    @Test
    fun `every kaomoji category fills exactly one page of 12`() {
        assertEquals(
            KaomojiCategory.entries.associateWith { 12 },
            KaomojiCategory.entries.associateWith { KaomojiCatalog.kaomojisOf(it).size },
        )
    }

    @Test
    fun `no entry appears twice`() {
        assertEquals(emptySet<String>(), duplicatesIn(allEmojis))
        assertEquals(emptySet<String>(), duplicatesIn(allKaomojis))
    }

    @Test
    fun `tab emojis are entries of their own category`() {
        val strays = EmojiCategory.entries.filter { it.tabEmoji !in EmojiCatalog.emojisOf(it) }
        assertEquals(emptyList<EmojiCategory>(), strays)
    }

    @Test
    fun `each entry is one emoji, not two typed without a space`() {
        val malformed =
            allEmojis.filterNot { emoji ->
                val codePoints = emoji.codePoints().toArray().toList()
                when (codePoints.size) {
                    1 -> true
                    2 -> codePoints[1] == VS16 || codePoints.all { it in REGIONAL_INDICATORS }
                    else -> false
                }
            }
        assertEquals(emptyList<String>(), malformed)
    }

    @Test
    fun `no emoji is newer than Emoji 11, the last version Android 9 can draw`() {
        val tooNew = allEmojis.filter { emoji -> emoji.codePoints().anyMatch(::isNewerThanEmoji11) }
        assertEquals(emptyList<String>(), tooNew)
        assertTrue(
            isNewerThanEmoji11("🥱".codePointAt(0)),
            "the Emoji 12 yawning face must be caught",
        )
    }

    private fun duplicatesIn(entries: List<String>) =
        entries.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

    /** 範圍取自 Unicode 資料的 Age 屬性：Emoji 11 之後才加入、落在常用 emoji 區塊的碼位。 */
    private fun isNewerThanEmoji11(codePoint: Int): Boolean =
        codePoint >= 0x1FA70 || NEWER_RANGES.any { codePoint in it }

    private companion object {
        const val VS16 = 0xFE0F
        val REGIONAL_INDICATORS = 0x1F1E6..0x1F1FF
        val NEWER_RANGES =
            listOf(
                0x1F6D5..0x1F6DF,
                0x1F6FA..0x1F6FF,
                0x1F7E0..0x1F7FF,
                0x1F90C..0x1F90F,
                0x1F93F..0x1F93F,
                0x1F971..0x1F972,
                0x1F977..0x1F979,
                0x1F97B..0x1F97B,
                0x1F9A3..0x1F9AF,
                0x1F9BA..0x1F9BF,
                0x1F9C3..0x1F9CF,
            )
    }
}
