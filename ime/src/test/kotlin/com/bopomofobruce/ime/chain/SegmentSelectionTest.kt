package com.bopomofobruce.ime.chain

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource.PRIMARY
import com.bopomofobruce.common.InputEvent
import com.bopomofobruce.common.InputState
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.ProcessResult
import com.bopomofobruce.common.ZhuyinDecoder
import com.bopomofobruce.common.fakes.FakeImeContextProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** 空白鍵當一聲，以及選到只涵蓋前幾個音節的候選時的行為。 */
class SegmentSelectionTest {
    private val decoder = SentenceDecoder()
    private val context = FakeImeContextProvider()
    private val chain = ProcessorChain(defaultProcessors(decoder, context, ShiftLatch()), context)

    private val composing
        get() = chain.state.value.composing

    private val texts
        get() = chain.state.value.candidates.map { it.text }

    /** 空白也走空白鍵，和使用者實際打字一樣。 */
    private fun type(keys: String) =
        keys.forEach { char ->
            press(if (char == ' ') KeyAction.Space else KeyAction.Zhuyin(char.toString()))
        }

    private fun press(action: KeyAction) =
        chain.dispatch(InputEvent.KeyPressed(KeyData("k", action)))

    private fun choose(text: String) =
        chain.dispatch(InputEvent.CandidateSelected(texts.indexOf(text)))

    @Test
    fun `space ends a first-tone syllable, and only commits once the syllable is finished`() {
        type("ㄐㄧㄣ ㄊㄧㄢ ")
        assertEquals("ㄐㄧㄣ ㄊㄧㄢ ", composing)
        assertEquals(listOf("今天", "今", "金"), texts)
        assertEquals("", context.getCommittedText())

        press(KeyAction.Space)
        assertEquals("今天", context.getCommittedText())
        assertEquals(InputState.EMPTY, chain.state.value)
    }

    @Test
    fun `space commits right away after a tone mark`() {
        type("ㄏㄠˇ ")
        assertEquals("好", context.getCommittedText())
    }

    @Test
    fun `space does nothing while the last syllable cannot be a word yet`() {
        type("ㄏㄠˇㄏ")
        val before = chain.state.value
        assertEquals(ProcessResult.StateChanged(before), press(KeyAction.Space))
        assertEquals(before, chain.state.value)
        assertEquals("", context.getCommittedText())
    }

    @Test
    fun `space ends a misspelt syllable when that brings up a guess`() {
        // 附近鍵預測要等音節結束才猜：ㄐㄛㄣ 沒有候選，ㄐㄛㄣ 加空白才有。
        val guessing =
            object : ZhuyinDecoder by decoder {
                override fun input(buffer: String) =
                    if (buffer == "ㄐㄛㄣ ") listOf(Candidate("今", 1f, PRIMARY)) else emptyList()

                override fun commit(candidate: Candidate) = Unit
            }
        val c = ProcessorChain(defaultProcessors(guessing, context, ShiftLatch()), context)
        for (action in listOf("ㄐ", "ㄛ", "ㄣ").map(KeyAction::Zhuyin) + KeyAction.Space) {
            c.dispatch(InputEvent.KeyPressed(KeyData("k", action)))
        }
        assertEquals("ㄐㄛㄣ ", c.state.value.composing)
        assertEquals(listOf("今"), c.state.value.candidates.map { it.text })
        assertEquals("", context.getCommittedText())
        c.dispatch(InputEvent.KeyPressed(KeyData("k", KeyAction.Space)))
        assertEquals("今", context.getCommittedText())
    }

    @Test
    fun `a guess that takes over first place when the syllable ends is what space commits`() {
        val guessing =
            object : ZhuyinDecoder by decoder {
                override fun input(buffer: String): List<Candidate> {
                    val typed = Candidate("漏失", 0.5f, PRIMARY)
                    return if (buffer.endsWith(' ')) listOf(Candidate("老師", 1f, PRIMARY), typed)
                    else listOf(typed)
                }

                override fun commit(candidate: Candidate) = Unit
            }
        val c = ProcessorChain(defaultProcessors(guessing, context, ShiftLatch()), context)
        c.dispatch(InputEvent.KeyPressed(KeyData("k", KeyAction.Zhuyin("ㄕ"))))
        repeat(2) { c.dispatch(InputEvent.KeyPressed(KeyData("k", KeyAction.Space))) }
        assertEquals("老師", context.getCommittedText())
    }

    @Test
    fun `choosing a leading word commits it and keeps composing the rest`() {
        type("ㄐㄧㄣ ㄊㄧㄢ ㄏㄠˇ")
        choose("今")
        assertEquals("今", context.getCommittedText())
        assertEquals("ㄊㄧㄢ ㄏㄠˇ", composing)
        assertEquals(listOf("天好", "天", "添"), texts)
        assertEquals(0, chain.state.value.cursorIndex)

        choose("添")
        choose("好")
        assertEquals("今添好", context.getCommittedText())
        assertEquals(InputState.EMPTY, chain.state.value)
        assertEquals(listOf("今", "添", "好"), decoder.committed)
    }

    @Test
    fun `space on a highlighted leading word also keeps the rest`() {
        type("ㄐㄧㄣ ㄊㄧㄢ ㄏㄠˇ")
        val state = chain.state.value
        val c =
            ProcessorChain(
                defaultProcessors(decoder, context, ShiftLatch()),
                context,
                state.copy(cursorIndex = texts.indexOf("今天")),
            )
        c.dispatch(InputEvent.KeyPressed(KeyData("k", KeyAction.Space)))
        assertEquals("今天", context.getCommittedText())
        assertEquals("ㄏㄠˇ", c.state.value.composing)
    }

    @Test
    fun `a character commits the highlighted word, the rest, then itself`() {
        type("ㄐㄧㄣ ㄊㄧㄢ ㄏㄠˇ")
        val c =
            ProcessorChain(
                defaultProcessors(decoder, context, ShiftLatch()),
                context,
                chain.state.value.copy(cursorIndex = texts.indexOf("金")),
            )
        c.dispatch(InputEvent.KeyPressed(KeyData("k", KeyAction.Character('，'))))
        assertEquals("金天好，", context.getCommittedText())
        assertEquals(InputState.EMPTY, c.state.value)
        assertEquals(listOf("金", "天好"), decoder.committed)
    }

    @Test
    fun `raw zhuyin keeps the first-tone space inside but not at the end`() {
        type("ㄐㄧㄣ ㄊㄧㄢ ")
        press(KeyAction.Enter)
        assertEquals("ㄐㄧㄣ ㄊㄧㄢ", context.getCommittedText())
    }

    @Test
    fun `ending a first-tone syllable keeps the highlighted candidate`() {
        type("ㄐㄧㄣ")
        val c =
            ProcessorChain(
                defaultProcessors(decoder, context, ShiftLatch()),
                context,
                chain.state.value.copy(cursorIndex = texts.indexOf("金")),
            )
        repeat(2) { c.dispatch(InputEvent.KeyPressed(KeyData("k", KeyAction.Space))) }
        assertEquals("金", context.getCommittedText())
    }

    @Test
    fun `when looking up the rest fails, nothing is committed and the state is kept`() {
        type("ㄐㄧㄣ ㄊㄧㄢ ㄏㄠˇ")
        val before = chain.state.value
        decoder.isBroken = true
        assertThrows<IllegalStateException> { choose("今") }
        assertEquals("", context.getCommittedText())
        assertEquals(before, chain.state.value)
    }

    @Test
    fun `backspace takes the first-tone space back`() {
        type("ㄐㄧㄣ ")
        press(KeyAction.Backspace)
        assertEquals("ㄐㄧㄣ", composing)
    }

    @Test
    fun `syllables are dropped the way the decoder counts them`() {
        assertEquals("ㄏㄠˇ", dropSyllables("ㄋㄧˇㄏㄠˇ", 1))
        assertEquals("ㄖㄣˊ", dropSyllables("ㄍㄨㄥ ㄖㄣˊ", 1))
        assertEquals("ㄏㄠˇ", dropSyllables("ㄋㄧˇ  ㄏㄠˇ", 1))
        assertEquals("ㄏㄠˇ", dropSyllables(" ㄋㄧˇㄏㄠˇ", 1))
        // 多按的聲調併進下一個音節，不自成一個。
        assertEquals("ㄇㄚ", dropSyllables("ㄋㄧˇˇㄏㄠˇㄇㄚ", 2))
        assertEquals("ㄇㄚ", dropSyllables("ㄐㄧㄣ ˇㄏㄠˇㄇㄚ", 2))
        assertEquals("", dropSyllables("ㄋㄧˇㄏㄠˇ", 2))
        assertEquals("", dropSyllables("ㄋㄧˇ", 5))
    }

    /** 依音節查表：第一個候選是整句，後面是第一個音節起的詞，由長到短；有查不到的音節就沒有候選。 */
    private class SentenceDecoder : ZhuyinDecoder {
        val committed = mutableListOf<String>()
        var isBroken = false
        private var lastResult = emptyList<Candidate>()

        private val words =
            mapOf(
                listOf("ㄐㄧㄣ", "ㄊㄧㄢ") to listOf("今天"),
                listOf("ㄐㄧㄣ") to listOf("今", "金"),
                listOf("ㄊㄧㄢ") to listOf("天", "添"),
                listOf("ㄏㄠˇ") to listOf("好"),
            )

        override fun input(buffer: String): List<Candidate> {
            check(!isBroken) { "decoder down" }
            lastResult = convert(buffer)
            return lastResult
        }

        private fun convert(buffer: String): List<Candidate> {
            val syllables = buffer.replace("ˇ", "ˇ ").trim().split(Regex(" +"))
            if (syllables.any { listOf(it) !in words }) return emptyList()
            val sentence = syllables.joinToString("") { words.getValue(listOf(it)).first() }
            val leading = (syllables.size downTo 1).flatMap { words[syllables.take(it)].orEmpty() }
            return (listOf(sentence) + leading).distinct().mapIndexed { index, text ->
                Candidate(text, 1f / (index + 1), PRIMARY, syllableCount = text.length)
            }
        }

        override fun commit(candidate: Candidate) {
            // 真的 decoder 只認得最近一次 input 給的候選（ChewingZhuyinDecoder 用它找回 index）。
            require(candidate in lastResult) { "stale candidate" }
            committed.add(candidate.text)
        }

        override fun reset() = Unit
    }
}
