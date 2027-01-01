package com.bopomofobruce.decoder.personal

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomPersonalDictionaryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database =
        Room.inMemoryDatabaseBuilder(context, PersonalDictDatabase::class.java).build()
    private var clock = 1_000L
    private val dictionary = RoomPersonalDictionary(database) { clock }

    private val ta = ZhuyinReading.parse("ㄊㄚ")!!
    private val ni = ZhuyinReading.parse("ㄋㄧˇ")!!

    @After fun tearDown() = dictionary.close()

    @Test
    fun recordsAreFoundByReadingOnly() {
        dictionary.record(ta, "她")
        assertEquals(listOf("她"), dictionary.find(ta))
        assertEquals(emptyList<String>(), dictionary.find(ni))
    }

    @Test
    fun eachWordHasItsOwnCount() {
        dictionary.record(ta, "他")
        repeat(3) { dictionary.record(ta, "她") }
        assertEquals(
            mapOf("她" to 3, "他" to 1),
            database.dao().find(ta.key).associate { it.word to it.freq },
        )
    }

    @Test
    fun theClockIsStoredWhenItMovesForward() {
        dictionary.record(ta, "她")
        assertEquals(1_000L, database.dao().find(ta.key).single().lastUsedAt)
        clock = 5_000L
        dictionary.record(ta, "她")
        assertEquals(5_000L, database.dao().find(ta.key).single().lastUsedAt)
    }

    @Test
    fun latestChoiceComesFirstEvenWhenTheClockGoesBackOrStandsStill() {
        dictionary.record(ta, "她")
        dictionary.record(ta, "他")
        assertEquals(listOf("他", "她"), dictionary.find(ta))
        clock = 5L
        dictionary.record(ta, "她")
        assertEquals(listOf("她", "他"), dictionary.find(ta))
    }

    @Test
    fun latestChoiceBeatsAMoreFrequentOneInTheSameMillisecond() {
        repeat(3) { dictionary.record(ta, "她") }
        dictionary.record(ta, "他")
        assertEquals(listOf("他", "她"), dictionary.find(ta))
    }

    @Test
    fun theSameWordUnderTwoReadingsIsKeptApart() {
        val chong = ZhuyinReading.parse("ㄔㄨㄥˊ")!!
        val zhong = ZhuyinReading.parse("ㄓㄨㄥˋ")!!
        dictionary.record(chong, "重")
        repeat(3) { dictionary.record(zhong, "重") }
        dictionary.record(chong, "重")
        assertEquals(2, database.dao().find(chong.key).single().freq)
        assertEquals(3, database.dao().find(zhong.key).single().freq)
        dictionary.delete(chong, "重")
        assertEquals(emptyList<String>(), dictionary.find(chong))
        assertEquals(listOf("重"), dictionary.find(zhong))
    }

    @Test
    fun deleteRemovesOneWordOfOneReading() {
        dictionary.record(ta, "她")
        dictionary.record(ta, "他")
        dictionary.record(ni, "妳")
        dictionary.delete(ta, "他")
        dictionary.delete(ta, "沒學過")
        assertEquals(listOf("她"), dictionary.find(ta))
        assertEquals(listOf("妳"), dictionary.find(ni))
    }

    @Test
    fun wordsSurviveReopeningTheFile() {
        val name = "personal_dict_test.db"
        context.deleteDatabase(name)
        fun open() = RoomPersonalDictionary.open(context, name)
        try {
            open().use { it.record(ta, "她") }
            open().use { assertEquals(listOf("她"), it.find(ta)) }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
