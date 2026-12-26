package com.bopomofobruce.decoder.personal

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource.PERSONAL
import com.bopomofobruce.common.CandidateSource.PRIMARY
import com.bopomofobruce.common.CandidateSource.SYMBOL
import com.bopomofobruce.common.ZhuyinDecoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PersonalizedZhuyinDecoderTest {
    private val primary = RecordingDecoder()
    private val dictionary = InMemoryDictionary()
    private val errors = mutableListOf<Exception>()
    private var mayLearn = true
    private val decoder = PersonalizedZhuyinDecoder(primary, dictionary, { mayLearn }, errors::add)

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
    fun `nothing is learned where learning is not allowed`() {
        choose("ㄊㄚ", "她")
        mayLearn = false
        choose("ㄊㄚ", "它")
        assertEquals(listOf("她", "他", "它"), textsFor("ㄊㄚ")) // 學過的照樣列出來
        assertEquals(listOf("她", "它"), primary.committed.map { it.text })
        mayLearn = true
        choose("ㄊㄚ", "它")
        assertEquals(listOf("它", "她", "他"), textsFor("ㄊㄚ"))
    }

    @Test
    fun `pieces chosen where learning is not allowed never join a learned word`() {
        for (isFirstAllowed in listOf(true, false)) {
            mayLearn = isFirstAllowed
            choose(NO_NEWS, "沒")
            mayLearn = !isFirstAllowed
            choose("ㄒㄧㄣ ㄨㄣˊ", "新聞")
            assertEquals(emptyList<String>(), dictionary.find(ZhuyinReading.parse(NO_NEWS)!!))
        }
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
        assertEquals(0, dictionary.size)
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
        val failing =
            PersonalizedZhuyinDecoder(primary, ThrowingDictionary(broken), { true }, errors::add)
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
        choose("ㄔㄨㄥˊ", "重") // 這次是個人詞，轉告 primary 的仍是排在前面的那一個
        assertEquals(listOf(1f, 1f), primary.committed.map { it.score })
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `personal words of a leading reading come before the primary's of the same length only`() {
        choose("ㄇㄟˊ", "枚")
        val result = decoder.input(NO_NEWS)
        assertEquals(listOf("眉心聞", "眉心", "沒心", "枚", "沒"), result.map { it.text })
        assertEquals(listOf(3, 2, 2, 1, 1), result.map { it.syllableCount })
        assertEquals(PERSONAL, result[3].source)
    }

    @Test
    fun `choosing piece by piece teaches each piece and the whole`() {
        choose(NO_NEWS, "沒")
        choose("ㄒㄧㄣ ㄨㄣˊ", "新聞")
        val result = decoder.input(NO_NEWS)
        assertEquals("沒新聞", result.first().text)
        assertEquals(3, result.first().syllableCount)
        assertEquals(listOf("沒"), dictionary.find(ZhuyinReading.parse("ㄇㄟˊ")!!))
        assertEquals(listOf("新聞"), dictionary.find(ZhuyinReading.parse("ㄒㄧㄣ ㄨㄣˊ")!!))
    }

    @Test
    fun `three pieces are joined too`() {
        choose(NO_NEWS, "沒")
        choose("ㄒㄧㄣ ㄨㄣˊ", "新")
        choose("ㄨㄣˊ", "聞")
        assertEquals("沒新聞", textsFor(NO_NEWS).first())
    }

    @Test
    fun `going on typing after choosing a piece still teaches the whole`() {
        choose("ㄇㄟˊㄒㄧㄣ", "沒")
        // 處理鏈每按一鍵就用完整的 buffer 查一次；最後一個音節在選字時還沒打完。
        for (buffer in listOf("ㄒㄧㄣ", "ㄒㄧㄣ ", "ㄒㄧㄣ ㄨ", "ㄒㄧㄣ ㄨㄣ")) decoder.input(buffer)
        choose("ㄒㄧㄣ ㄨㄣˊ", "新聞")
        assertEquals("沒新聞", textsFor(NO_NEWS).first())
    }

    @Test
    fun `pieces are not joined across separate compositions`() {
        fun chooseFirstPiece() {
            choose("ㄇㄟˊㄕ", "沒")
            decoder.input("ㄕ") // 處理鏈查剩下的注音
        }
        val whole = ZhuyinReading.parse("ㄇㄟˊㄕ")!!

        // 用 Enter 送出或退格刪掉剩下的 ㄕ，再重新打一次一樣的。處理鏈這時會先 reset；這裡驗的是沒有 reset 也不接：只看得到又一次 "ㄕ"。
        chooseFirstPiece()
        choose("ㄕ", "師")
        assertEquals(emptyList<String>(), dictionary.find(whole))

        chooseFirstPiece()
        decoder.input("ㄊㄚ")
        choose("ㄕ", "師")
        assertEquals(emptyList<String>(), dictionary.find(whole))

        choose("ㄇㄟˊㄕ", "沒")
        decoder.reset() // 還沒查剩下的注音就 reset
        choose("ㄕ", "師")
        assertEquals(emptyList<String>(), dictionary.find(whole))
    }

    @Test
    fun `a lookup that failed does not keep an abandoned piece waiting`() {
        choose("ㄇㄟˊㄕ", "沒")
        decoder.input("ㄕ")
        // 用 Enter 送出 ㄕ 之後重新打（呼叫端沒有 reset 的情況）：第一次查詢失敗，接著打成 ㄕˋ。
        primary.failure = IllegalStateException("primary")
        assertThrows(IllegalStateException::class.java) { decoder.input("ㄕ") }
        primary.failure = null
        choose("ㄕˋ", "是")
        assertEquals(emptyList<String>(), dictionary.find(ZhuyinReading.parse("ㄇㄟˊㄕˋ")!!))
    }

    @Test
    fun `a leading word only the personal dictionary knows uses up its own syllables only`() {
        dictionary.record(ZhuyinReading.parse("ㄇㄟˊ")!!, "玫")
        val offered = decoder.input(NO_NEWS).single { it.text == "玫" }
        assertEquals(1, offered.syllableCount)
        decoder.commit(offered)
        choose("ㄒㄧㄣ ㄨㄣˊ", "新聞")
        assertEquals("玫新聞", textsFor(NO_NEWS).first())
    }

    @Test
    fun `a primary candidate longer than the parsed reading is offered last and never learned`() {
        assertEquals(listOf("大", "大大"), textsFor("ㄉㄚˋ"))
        choose("ㄉㄚˋ", "大大")
        assertEquals(listOf("大大"), primary.committed.map { it.text })
        assertEquals(0, dictionary.size)
    }

    @Test
    fun `deleting part of what was typed after choosing a piece ends the composition`() {
        choose("ㄇㄟˊㄕ", "沒")
        // 打到 ㄕㄨㄛ 又刪掉 ㄛ：比上一次短，但還是比一開始剩下的 ㄕ 長。
        for (buffer in listOf("ㄕ", "ㄕㄨ", "ㄕㄨㄛ", "ㄕㄨ")) decoder.input(buffer)
        choose("ㄕㄨˋ", "樹")
        assertEquals(emptyList<String>(), dictionary.find(ZhuyinReading.parse("ㄇㄟˊㄕㄨˋ")!!))
    }

    @Test
    fun `a primary candidate that does not say how long it is counts as the whole buffer`() {
        dictionary.record(ZhuyinReading.parse("ㄋㄧˇ")!!, "妳")
        assertEquals(listOf("好", "郝", "妳"), textsFor("ㄋㄧˇㄏㄠˇ"))
    }

    @Test
    fun `readings too long to have been stored are not looked up`() {
        decoder.input("ㄧˊ".repeat(13))
        assertEquals((11 downTo 1).toList(), dictionary.lookups.map { it.syllableCount })
    }

    @Test
    fun `a piece is not joined to something other than the rest of its own composition`() {
        val joined = ZhuyinReading.parse("ㄇㄟˊㄊㄚ")!!

        choose("ㄇㄟˊㄕ", "沒") // 還沒查剩下的 ㄕ，就換成別的
        choose("ㄊㄚ", "他")
        assertEquals(emptyList<String>(), dictionary.find(joined))

        choose("ㄇㄟˊㄕ", "沒")
        decoder.input("ㄕ") // 查過剩下的 ㄕ 之後，才換成別的
        choose("ㄊㄚ", "他")
        assertEquals(emptyList<String>(), dictionary.find(joined))
    }

    @Test
    fun `a finished composition is not extended by the next one`() {
        choose(NO_NEWS, "沒")
        choose("ㄒㄧㄣ ㄨㄣˊ", "新聞")
        choose("ㄒㄧㄣ ㄨㄣˊ", "新聞")
        assertEquals(
            emptyList<String>(),
            dictionary.find(ZhuyinReading.parse(NO_NEWS + "ㄒㄧㄣ ㄨㄣˊ")!!),
        )
    }

    @Test
    fun `choosing again after the lookup of the rest failed does not join the piece to itself`() {
        val piece = decoder.input(NO_NEWS).single { it.text == "沒" }
        decoder.commit(piece)
        // 處理鏈接著查剩下的注音時失敗：沒有上屏、維持原狀，使用者再選一次。
        primary.failure = IllegalStateException("primary")
        assertThrows(IllegalStateException::class.java) { decoder.input("ㄒㄧㄣ ㄨㄣˊ") }
        primary.failure = null
        decoder.commit(piece)
        choose("ㄒㄧㄣ ㄨㄣˊ", "新聞")
        assertEquals(listOf("沒新聞"), dictionary.find(ZhuyinReading.parse(NO_NEWS)!!))
        assertEquals(3, dictionary.size)
    }

    @Test
    fun `the same piece handed in twice in a row is not joined to itself`() {
        val piece = decoder.input(NO_NEWS).single { it.text == "沒" }
        decoder.commit(piece)
        decoder.commit(piece)
        choose("ㄒㄧㄣ ㄨㄣˊ", "新聞")
        assertEquals(listOf("沒新聞"), dictionary.find(ZhuyinReading.parse(NO_NEWS)!!))
        assertEquals(3, dictionary.size)
    }

    @Test
    fun `a leading personal word is passed on to the primary as its own candidate`() {
        choose("ㄇㄟˊ", "枚")
        primary.committed.clear()
        choose(NO_NEWS, "枚")
        assertEquals(listOf(Candidate("枚", 0.2f, PRIMARY, 1)), primary.committed)
    }

    @Test
    fun `leading words are not offered alone when the primary rejects the buffer`() {
        choose("ㄇㄟˊ", "枚")
        assertEquals(emptyList<String>(), textsFor("ㄇㄟˊㄏ"))
    }

    @Test
    fun `nothing longer than eleven syllables is stored`() {
        for ((count, isStored) in listOf(11 to true, 12 to false)) {
            val buffer = "ㄧˊ".repeat(count)
            choose(buffer, "宜".repeat(count))
            assertEquals(isStored, dictionary.find(ZhuyinReading.parse(buffer)!!).isNotEmpty())
        }
        // 每段都夠短，合起來太長。
        val twelve = "ㄧˊ".repeat(12)
        choose(twelve, "宜".repeat(6))
        choose("ㄧˊ".repeat(6), "宜".repeat(6))
        assertEquals(emptyList<String>(), dictionary.find(ZhuyinReading.parse(twelve)!!))
    }

    @Test
    fun `the tail of a composition that is too long is not joined on its own`() {
        fun yi(count: Int) = "ㄧˊ".repeat(count)
        choose(yi(16), "宜".repeat(6))
        choose(yi(10), "宜".repeat(6)) // 到這裡 12 個音節，已經太長
        choose(yi(4), "宜")
        choose(yi(3), "宜宜宜")
        assertEquals(
            listOf(1, 3, 6),
            (1..11).filter { dictionary.find(ZhuyinReading.parse(yi(it))!!).isNotEmpty() },
        )
    }

    @Test
    fun `a broken dictionary is reported once per lookup, however long the buffer is`() {
        val broken = IllegalStateException("corrupt")
        val failing =
            PersonalizedZhuyinDecoder(primary, ThrowingDictionary(broken), { true }, errors::add)
        assertEquals("眉心聞", failing.input(NO_NEWS).first().text)
        assertEquals(listOf<Exception>(broken), errors)
    }

    private class RecordingDecoder : ZhuyinDecoder {
        val committed = mutableListOf<Candidate>()
        var resets = 0
        var failure: Exception? = null

        override fun input(buffer: String): List<Candidate> =
            when (buffer.also { failure?.let { throw it } }) {
                "ㄕˋ" -> listOf(Candidate("是", 1f, PRIMARY, 1))
                "ㄕㄨˋ" -> listOf(Candidate("樹", 1f, PRIMARY, 1))
                "ㄉㄚˋ" -> listOf(Candidate("大大", 1f, PRIMARY, 2), Candidate("大", 0.5f, PRIMARY, 1))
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
                NO_NEWS ->
                    listOf("眉心聞", "眉心", "沒心", "沒", "枚").mapIndexed { index, text ->
                        Candidate(text, 1f / (index + 1), PRIMARY, text.length)
                    }
                "ㄇㄟˊㄒㄧㄣ" ->
                    listOf(Candidate("眉心", 1f, PRIMARY, 2), Candidate("沒", 0.5f, PRIMARY, 1))
                "ㄇㄟˊ" -> listOf(Candidate("沒", 1f, PRIMARY, 1), Candidate("枚", 0.5f, PRIMARY, 1))
                "ㄒㄧㄣ ㄨㄣˊ" ->
                    listOf(Candidate("新聞", 1f, PRIMARY, 2), Candidate("新", 0.5f, PRIMARY, 1))
                "ㄨㄣˊ" -> listOf(Candidate("聞", 1f, PRIMARY, 1))
                "ㄇㄟˊㄕ" -> listOf(Candidate("梅師", 1f, PRIMARY, 2), Candidate("沒", 0.5f, PRIMARY, 1))
                "ㄕ" -> listOf(Candidate("師", 1f, PRIMARY, 1))
                else ->
                    if (buffer.isNotEmpty() && buffer.replace("ㄧˊ", "").isEmpty())
                        (buffer.length / 2 downTo 1).map {
                            Candidate(
                                "宜".repeat(it),
                                1f / (buffer.length / 2 - it + 1),
                                PRIMARY,
                                it,
                            )
                        }
                    else emptyList()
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
        val size
            get() = words.values.sumOf { it.size }

        val lookups = mutableListOf<ZhuyinReading>()

        override fun find(reading: ZhuyinReading): List<String> {
            lookups += reading
            return words[reading].orEmpty()
        }

        override fun record(reading: ZhuyinReading, word: String) {
            words[reading] = listOf(word) + (words[reading].orEmpty() - word)
        }

        override fun delete(reading: ZhuyinReading, word: String) {
            words[reading] = words[reading].orEmpty() - word
        }
    }

    private companion object {
        const val NO_NEWS = "ㄇㄟˊㄒㄧㄣ ㄨㄣˊ"
    }

    private class ThrowingDictionary(private val error: Exception) : PersonalDictionary {
        override fun find(reading: ZhuyinReading): List<String> = throw error

        override fun record(reading: ZhuyinReading, word: String): Unit = throw error

        override fun delete(reading: ZhuyinReading, word: String): Unit = throw error
    }
}
