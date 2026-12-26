package com.bopomofobruce.decoder.nativ

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SupplementDictionaryTest {
    @Test
    fun `the supplement is loaded after the built-in dictionaries`() {
        // 順序有意義：同讀音時，排在前面的字典候選在前，補充詞不可以搶內建詞的位置。
        assertEquals(listOf("word.dat", "tsi.dat", "bopomola.dat"), CHEWING_DICTIONARIES)
    }

    @Test
    fun `the cache directory name changes with the content of the supplement`() {
        assertTrue(BuildConfig.SUPPLEMENT_CACHE_SUFFIX.matches(Regex("-[0-9a-f]{12}")))
    }
}
