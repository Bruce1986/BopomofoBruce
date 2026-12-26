package com.bopomofobruce.decoder.nativ

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SupplementDictionaryTest {
    /** owner 2026-12-25 裁決：補充字典先只放測試版。 */
    @Test
    fun `the supplement is not in the release build`() {
        assertEquals(listOf("word.dat", "tsi.dat"), CHEWING_DICTIONARIES)
        assertEquals("", BuildConfig.SUPPLEMENT_CACHE_SUFFIX)
    }
}
