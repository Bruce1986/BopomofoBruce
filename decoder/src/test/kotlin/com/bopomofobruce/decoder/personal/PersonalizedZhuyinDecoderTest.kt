package com.bopomofobruce.decoder.personal

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource.PERSONAL
import com.bopomofobruce.common.CandidateSource.PRIMARY
import com.bopomofobruce.common.CandidateSource.SYMBOL
import com.bopomofobruce.common.ZhuyinDecoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PersonalizedZhuyinDecoderTest {
    private val primary = RecordingDecoder()
    private val dictionary = InMemoryDictionary()
    private val errors = mutableListOf<Exception>()
    private val decoder = PersonalizedZhuyinDecoder(primary, dictionary, errors::add)

    private fun textsFor(buffer: String) = decoder.input(buffer).map { it.text }

    private fun choose(buffer: String, text: String) =
        decoder.commit(decoder.input(buffer).single { it.text == text })

    @Test
    fun `without personal words the primary order and sources are kept`() {
        val result = decoder.input("ㄊㄚ")
        assertEquals(listOf("他", "她", "它"), result.map { it.text })
        assertEquals(listOf(PRIMARY, PRIMARY, SYMBOL), result.map { it.source })
    }

    @Test
    fun `correcting once makes the corrected word the first candidate`() {
        choose("ㄊㄚ", "她")
        val result = decoder.input("ㄊㄚ")
        assertEquals(listOf("她", "他", "它"), result.map { it.text })
        assertEquals(PERSONAL, result.first().source)
    }

    @Test
    fun `the most recent choice beats an older one chosen more often`() {
        repeat(5) { choose("ㄊㄚ", "她") }
        choose("ㄊㄚ", "它")
        assertEquals(listOf("它", "她", "他"), textsFor("ㄊㄚ"))
    }

    @Test
    fun `deleting a word restores the original first candidate`() {
        choose("ㄊㄚ", "她")
        dictionary.delete(ZhuyinReading.parse("ㄊㄚ")!!, "她")
        assertEquals(listOf("他", "她", "它"), textsFor("ㄊㄚ"))
    }

    @Test
    fun `scores strictly decrease so that sorting by score keeps the merged order`() {
        choose("ㄊㄚ", "它")
        val result = decoder.input("ㄊㄚ")
        assertEquals(result, result.shuffled().sortedByDescending { it.score })
        assertEquals(result.size, result.map { it.score }.toSet().size)
    }

    @Test
    fun `the primary decoder is told about its own candidate, with its own score`() {
        choose("ㄊㄚ", "她")
        choose("ㄊㄚ", "她")
        val original = Candidate("她", 0.5f, PRIMARY)
        assertEquals(listOf(original, original), primary.committed)
    }

    @Test
    fun `a word only the personal dictionary knows is offered but not sent to the primary`() {
        dictionary.record(ZhuyinReading.parse("ㄊㄚ")!!, "塔")
        choose("ㄊㄚ", "塔")
        assertEquals(listOf("塔", "他", "她", "它"), textsFor("ㄊㄚ"))
        assertEquals(emptyList<Candidate>(), primary.committed)
    }

    @Test
    fun `choosing a personal-only word again moves it back to the front`() {
        dictionary.record(ZhuyinReading.parse("ㄊㄚ")!!, "塔")
        choose("ㄊㄚ", "她")
        choose("ㄊㄚ", "塔")
        assertEquals(listOf("塔", "她", "他", "它"), textsFor("ㄊㄚ"))
    }

    @Test
    fun `an unparsable buffer does not learn under the previous reading`() {
        decoder.input("ㄊㄚ")
        choose("ㄋㄧˇˇㄏㄠˇ", "郝")
        assertEquals(listOf("他", "她", "它"), textsFor("ㄊㄚ"))
    }

    @Test
    fun `a last-syllable candidate is not learned for the whole buffer`() {
        choose("ㄋㄧˇㄏㄠˇ", "郝")
        assertEquals(listOf("好", "郝"), textsFor("ㄋㄧˇㄏㄠˇ"))
        assertEquals(listOf("郝"), primary.committed.map { it.text })
    }

    @Test
    fun `a candidate of an unparsable buffer still reaches the primary`() {
        choose("ㄋㄧˇˇㄏㄠˇ", "郝")
        assertEquals(listOf("郝"), primary.committed.map { it.text })
        assertEquals(listOf("好", "郝"), textsFor("ㄋㄧˇˇㄏㄠˇ"))
    }

    @Test
    fun `a character outside the BMP counts as one syllable`() {
        choose("ㄍㄤˋ", "𠠵")
        assertEquals(listOf("𠠵", "槓"), textsFor("ㄍㄤˋ"))
    }

    @Test
    fun `candidates from an earlier input or before a reset are ignored`() {
        val stale = decoder.input("ㄊㄚ")[1]
        // 下一個 buffer 也要是單音節：多音節時字數檢查會先擋下，看不出過時候選有沒有被攔。
        decoder.input("ㄍㄤˋ")
        decoder.commit(stale)
        assertEquals(listOf("槓", "𠠵"), textsFor("ㄍㄤˋ"))
        val beforeReset = decoder.input("ㄊㄚ")[1]
        decoder.reset()
        decoder.commit(beforeReset)
        assertEquals(1, primary.resets)
        assertEquals(emptyList<Candidate>(), primary.committed)
        assertEquals(listOf("他", "她", "它"), textsFor("ㄊㄚ"))
    }

    @Test
    fun `a candidate rebuilt by the caller is still recognised by its text`() {
        val offered = decoder.input("ㄊㄚ").single { it.text == "她" }
        decoder.commit(offered.copy(score = 0f, source = SYMBOL))
        assertEquals(listOf(Candidate("她", 0.5f, PRIMARY)), primary.committed)
        assertEquals(listOf("她", "他", "它"), textsFor("ㄊㄚ"))
    }

    @Test
    fun `a failing dictionary is reported and typing goes on`() {
        val broken = IllegalStateException("disk full")
        val failing = PersonalizedZhuyinDecoder(primary, ThrowingDictionary(broken), errors::add)
        val result = failing.input("ㄊㄚ")
        assertEquals(listOf("他", "她", "它"), result.map { it.text })
        failing.commit(result[1])
        assertEquals(listOf("她"), primary.committed.map { it.text })
        assertEquals(listOf<Exception>(broken, broken), errors)
    }

    @Test
    fun `a primary that repeats a text keeps the better ranked one`() {
        val result = decoder.input("ㄔㄨㄥˊ")
        assertEquals(listOf("重", "蟲"), result.map { it.text })
        decoder.commit(result.first())
        assertEquals(1f, primary.committed.single().score)
        assertTrue(errors.isEmpty())
    }

    private class RecordingDecoder : ZhuyinDecoder {
        val committed = mutableListOf<Candidate>()
        var resets = 0

        override fun input(buffer: String): List<Candidate> =
            when (buffer) {
                "ㄊㄚ" ->
                    listOf(
                        Candidate("他", 1f, PRIMARY),
                        Candidate("她", 0.5f, PRIMARY),
                        Candidate("它", 0.25f, SYMBOL),
                    )
                "ㄋㄧˇㄏㄠˇ",
                "ㄋㄧˇˇㄏㄠˇ" -> listOf(Candidate("好", 1f, PRIMARY), Candidate("郝", 0.5f, PRIMARY))
                "ㄍㄤˋ" -> listOf(Candidate("槓", 1f, PRIMARY), Candidate("𠠵", 0.5f, PRIMARY))
                "ㄔㄨㄥˊ" ->
                    listOf(
                        Candidate("重", 1f, PRIMARY),
                        Candidate("蟲", 0.5f, PRIMARY),
                        Candidate("重", 0.25f, PRIMARY),
                    )
                else -> emptyList()
            }

        override fun commit(candidate: Candidate) {
            committed.add(candidate)
        }

        override fun reset() {
            resets++
        }
    }

    private class InMemoryDictionary : PersonalDictionary {
        private val words = mutableMapOf<ZhuyinReading, List<String>>()

        override fun find(reading: ZhuyinReading) = words[reading].orEmpty()

        override fun record(reading: ZhuyinReading, word: String) {
            words[reading] = listOf(word) + (find(reading) - word)
        }

        override fun delete(reading: ZhuyinReading, word: String) {
            words[reading] = find(reading) - word
        }
    }

    private class ThrowingDictionary(private val error: Exception) : PersonalDictionary {
        override fun find(reading: ZhuyinReading): List<String> = throw error

        override fun record(reading: ZhuyinReading, word: String): Unit = throw error

        override fun delete(reading: ZhuyinReading, word: String): Unit = throw error
    }
}
