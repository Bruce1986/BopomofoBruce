package com.bopomofobruce.decoder.typo

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource.PERSONAL
import com.bopomofobruce.common.CandidateSource.PRIMARY
import com.bopomofobruce.common.ZhuyinDecoder
import com.bopomofobruce.decoder.personal.PersonalDictionary
import com.bopomofobruce.decoder.personal.PersonalizedZhuyinDecoder
import com.bopomofobruce.decoder.personal.ZhuyinReading
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 底下用真的 [PersonalizedZhuyinDecoder]：要驗的就是兩個接在同一本個人字典上時，學到什麼。 */
class TypoTolerantDecoderTest {
    private object Engine : ZhuyinDecoder {
        /** 讀音 → 候選；音節數就是字數，和 libchewing 一樣。 */
        private val words =
            mapOf(
                "ㄐㄧㄣ ㄊㄧㄢ" to listOf("今天", "金天", "今"),
                "ㄐㄧㄤ ㄊㄧㄢ" to listOf("江天", "江"),
                "ㄌㄠˇ ㄕ" to listOf("老師", "老"),
                "ㄕㄠ" to listOf("燒", "稍"),
                "ㄏㄠˋ" to listOf("號", "浩", "好"),
                "ㄏㄠˇ" to listOf("好", "郝"),
                "ㄋㄧˇ ㄑ" to listOf("你ㄑ", "你"),
                "ㄋㄧˇ ㄏㄠˇ" to listOf("你ㄏ", "你好", "你"),
                "ㄇㄟˊ ㄐㄧㄤ ㄊㄧㄢ" to listOf("沒江天", "沒"),
            )

        override fun input(buffer: String): List<Candidate> =
            words[ZhuyinReading.parse(buffer)?.key].orEmpty().mapIndexed { i, text ->
                Candidate(text, 1f / (i + 1), PRIMARY, text.length)
            }

        override fun commit(candidate: Candidate) = Unit

        override fun reset() = Unit
    }

    private class Dictionary : PersonalDictionary {
        val words = LinkedHashMap<Pair<String, String>, Int>()

        override fun find(reading: ZhuyinReading): List<String> =
            words.keys.filter { it.first == reading.key }.map { it.second }.reversed()

        override fun record(reading: ZhuyinReading, word: String) {
            words.merge(reading.key to word, 1, Int::plus)
        }

        override fun delete(reading: ZhuyinReading, word: String) = error("用不到")
    }

    private val dictionary = Dictionary()
    private val guesses = mutableMapOf<String, TypoGuess>()

    private fun personalized() =
        PersonalizedZhuyinDecoder(Engine, dictionary, { true }) { throw it }

    private val decoder = TypoTolerantDecoder(personalized(), personalized(), guesses::get)

    private fun texts(buffer: String) = decoder.input(buffer).map { it.text }

    private fun choose(buffer: String, text: String) =
        decoder.commit(decoder.input(buffer).single { it.text == text })

    @Test
    fun `without a guess the typed candidates are untouched`() {
        assertEquals(personalized().input("ㄐㄧㄤ ㄊㄧㄢ "), decoder.input("ㄐㄧㄤ ㄊㄧㄢ "))
    }

    @Test
    fun `an unsure guess is one candidate in second place`() {
        guesses["ㄐㄧㄤ ㄊㄧㄢ "] = TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = false)
        assertEquals(listOf("江天", "今天", "江"), texts("ㄐㄧㄤ ㄊㄧㄢ "))
    }

    @Test
    fun `an unsure guess does not become the first candidate when what was typed has none`() {
        guesses["ㄐㄧㄣ ㄊㄧㄢˋˋ"] = TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = false)
        assertEquals(emptyList<String>(), texts("ㄐㄧㄣ ㄊㄧㄢˋˋ"))
        guesses["ㄐㄧㄣ ㄊㄧㄢˋˋ"] = TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = true)
        assertEquals(listOf("今天", "金天"), texts("ㄐㄧㄣ ㄊㄧㄢˋˋ"))
    }

    @Test
    fun `candidates with bare zhuyin in them are never guessed`() {
        for (isFirst in listOf(true, false)) {
            guesses["ㄕㄠ "] = TypoGuess("ㄋㄧˇ ㄑ", isFirst)
            assertEquals(listOf("燒", "稍"), texts("ㄕㄠ "))
        }
        guesses["ㄕㄠ "] = TypoGuess("ㄋㄧˇ ㄏㄠˇ", isFirst = true)
        assertEquals(listOf("你好", "燒", "稍"), texts("ㄕㄠ "))
    }

    @Test
    fun `a confident guess comes first with the other words of that reading`() {
        guesses["ㄌㄠㄍㄕ "] = TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = true)
        val result = decoder.input("ㄌㄠㄍㄕ ")
        assertEquals(listOf("今天", "金天", "燒", "稍"), result.map { it.text })
        // :ime 會依分數重排。
        assertEquals(result, result.sortedByDescending { it.score })
        assertEquals(4, result.map { it.score }.toSet().size)
    }

    @Test
    fun `a guess always uses up everything that was typed`() {
        // 打的拆成一個音節，猜的是兩個：照猜的音節數去扣會扣錯。
        guesses["ㄌㄠㄍㄕ "] = TypoGuess("ㄌㄠˇ ㄕ", isFirst = true)
        val result = decoder.input("ㄌㄠㄍㄕ ")
        assertEquals(listOf("老師", "燒", "稍"), result.map { it.text })
        assertEquals(listOf(null, 1, 1), result.map { it.syllableCount })
    }

    @Test
    fun `choosing a guess teaches the correct reading only`() {
        guesses["ㄐㄧㄤ ㄊㄧㄢ "] = TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = false)
        choose("ㄐㄧㄤ ㄊㄧㄢ ", "今天")
        assertEquals(setOf("ㄐㄧㄣ ㄊㄧㄢ" to "今天"), dictionary.words.keys)
    }

    @Test
    fun `choosing what was typed teaches the typed reading only`() {
        guesses["ㄐㄧㄤ ㄊㄧㄢ "] = TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = false)
        choose("ㄐㄧㄤ ㄊㄧㄢ ", "江天")
        assertEquals(setOf("ㄐㄧㄤ ㄊㄧㄢ" to "江天"), dictionary.words.keys)
    }

    @Test
    fun `a word chosen before for what was typed stays first`() {
        guesses["ㄐㄧㄤ ㄊㄧㄢ "] = TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = true)
        assertEquals(listOf("今天", "金天", "江天", "江"), texts("ㄐㄧㄤ ㄊㄧㄢ "))
        choose("ㄐㄧㄤ ㄊㄧㄢ ", "江天")
        val result = decoder.input("ㄐㄧㄤ ㄊㄧㄢ ")
        assertEquals(listOf("江天", "今天", "江"), result.map { it.text })
        assertEquals(PERSONAL, result.first().source)
    }

    @Test
    fun `a learned word does not stay first when one of the keys was not used`() {
        choose("ㄕㄠ ", "燒")
        guesses["ㄌㄠㄍㄕ "] = TypoGuess("ㄌㄠˇ ㄕ", isFirst = true) // libchewing 讀成 ㄕㄠ
        val result = decoder.input("ㄌㄠㄍㄕ ")
        assertEquals(listOf("老師", "燒", "稍"), result.map { it.text })
        assertEquals(PERSONAL, result[1].source)
    }

    @Test
    fun `guessing in between does not break choosing word by word`() {
        choose("ㄇㄟˊㄐㄧㄤ ㄊㄧㄢ ", "沒")
        guesses["ㄐㄧㄤ ㄊㄧㄢ "] = TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = false)
        choose("ㄐㄧㄤ ㄊㄧㄢ ", "江天")
        assertEquals(1, dictionary.words["ㄇㄟˊ ㄐㄧㄤ ㄊㄧㄢ" to "沒江天"])
    }

    @Test
    fun `an unsure guess further down the typed candidates moves up to second place`() {
        guesses["ㄏㄠˋ"] = TypoGuess("ㄏㄠˇ", isFirst = false)
        val result = decoder.input("ㄏㄠˋ")
        assertEquals(listOf("號", "好", "浩"), result.map { it.text })
        assertEquals(result, result.sortedByDescending { it.score })
        choose("ㄏㄠˋ", "好") // 好 也念 ㄏㄠˋ，照打的就對了
        assertEquals(setOf("ㄏㄠˋ" to "好"), dictionary.words.keys)
    }

    @Test
    fun `a guess that is already listed is not repeated`() {
        guesses["ㄐㄧㄤ ㄊㄧㄢ "] = TypoGuess("ㄐㄧㄤ ㄊㄧㄢ", isFirst = true)
        assertEquals(listOf("江天", "江"), texts("ㄐㄧㄤ ㄊㄧㄢ "))
        guesses["ㄐㄧㄤ ㄊㄧㄢ "] = TypoGuess("ㄐㄧㄤ ㄊㄧㄢ", isFirst = false)
        assertEquals(listOf("江天", "江"), texts("ㄐㄧㄤ ㄊㄧㄢ "))
    }

    @Test
    fun `typing still works when the guesser cannot be loaded`() {
        for (failure in listOf(IllegalStateException("壞掉的字典"), UnsatisfiedLinkError("缺符號"))) {
            val errors = mutableListOf<Throwable>()
            val broken = withTypoTolerance(::personalized, { throw failure }, errors::add)
            assertEquals(listOf("江天", "江"), broken.input("ㄐㄧㄤ ㄊㄧㄢ ").map { it.text })
            assertEquals(listOf<Throwable>(failure), errors)
        }

        val working =
            withTypoTolerance(::personalized, { TypoGuesser { TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", true) } }) {
                throw it
            }
        assertEquals("今天", working.input("ㄐㄧㄤ ㄊㄧㄢ ").first().text)
    }
}
