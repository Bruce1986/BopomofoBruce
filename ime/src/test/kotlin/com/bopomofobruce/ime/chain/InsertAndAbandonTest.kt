package com.bopomofobruce.ime.chain

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.InputEvent
import com.bopomofobruce.common.InputState
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.ProcessResult
import com.bopomofobruce.common.ZhuyinDecoder
import com.bopomofobruce.common.fakes.FakeImeContextProvider
import com.bopomofobruce.common.fakes.FakeZhuyinDecoder
import com.bopomofobruce.keyboards.Keyboards
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** 插字的 Custom 鍵，以及「組字不是靠選字結束時要通知 decoder」（owner 2026-12-25 裁決）。 */
class InsertAndAbandonTest {
    private val context = FakeImeContextProvider()

    private fun chain(decoder: ZhuyinDecoder) =
        ProcessorChain(defaultProcessors(decoder, context, ShiftLatch()), context)

    private fun ProcessorChain.press(action: KeyAction) =
        dispatch(InputEvent.KeyPressed(KeyData("k", action)))

    private fun ProcessorChain.type(zhuyin: String) =
        zhuyin.forEach { press(KeyAction.Zhuyin(it.toString())) }

    @Test
    fun `insert keys type their text`() {
        val c = chain(FakeZhuyinDecoder())
        for (id in listOf("url_insert_dot_com", "insert_am", "insert_pm")) {
            c.press(KeyAction.Custom(id))
        }
        assertEquals(".comAMPM", context.getCommittedText())
    }

    @Test
    fun `every custom id registered as not switching pages is handled here, and no other`() {
        assertEquals(Keyboards.NON_PAGE_SWITCH_CUSTOM_IDS, INSERTED_TEXT.keys)
        for (id in Keyboards.PAGE_SWITCH_CUSTOM_IDS + "unknown") {
            val c = chain(FakeZhuyinDecoder())
            assertEquals(ProcessResult.Unhandled, c.press(KeyAction.Custom(id)), id)
        }
    }

    @Test
    fun `an insert key sends the raw composing first instead of choosing a candidate`() {
        val decoder = FakeZhuyinDecoder()
        val c = chain(decoder)
        c.type("ㄇㄚ")
        c.press(KeyAction.Space) // 一聲，在 composing 裡是結尾的空白
        c.press(KeyAction.Custom("url_insert_dot_com"))
        assertEquals("ㄇㄚ.com", context.getCommittedText())
        assertEquals(InputState.EMPTY, c.state.value)
        assertEquals(emptyList<Candidate>(), decoder.committedHistory)
    }

    @Test
    fun `an emoji converts the composing first, like any other character`() {
        val decoder = FakeZhuyinDecoder()
        val c = chain(decoder)
        c.press(KeyAction.Custom("insert_text:😀"))
        c.type("ㄋㄧˇ")
        c.press(KeyAction.Custom("insert_text:(^_^)"))
        assertEquals("😀你(^_^)", context.getCommittedText())
        assertEquals(InputState.EMPTY, c.state.value)
        assertEquals(listOf("你"), decoder.committedHistory.map { it.text })
        assertEquals(ProcessResult.Unhandled, c.press(KeyAction.Custom("show_keyboard:x")))
    }

    @Test
    fun `the decoder is told when composing ends without a choice`() {
        val endings =
            mapOf<String, ProcessorChain.() -> Unit>(
                "Enter" to { press(KeyAction.Enter) },
                "插字鍵" to { press(KeyAction.Custom("insert_am")) },
                "退格到空" to { repeat(3) { press(KeyAction.Backspace) } },
            )
        for ((name, end) in endings) {
            val decoder = FakeZhuyinDecoder()
            val c = chain(decoder)
            c.type("ㄋㄧˇ")
            assertEquals(0, decoder.resetCallCount, name)
            c.end()
            assertEquals(1, decoder.resetCallCount, name)
            assertEquals(InputState.EMPTY, c.state.value, name)
        }
    }

    @Test
    fun `a character after composing without candidates also tells the decoder`() {
        val decoder = NoCandidates()
        val c = chain(decoder)
        c.type("ㄅㄅ")
        c.press(KeyAction.Character('a'))
        assertEquals("ㄅㄅa", context.getCommittedText())
        assertEquals(1, decoder.resets)
    }

    @Test
    fun `the decoder is not reset when composing goes on, ends by choosing, or never started`() {
        val decoder = FakeZhuyinDecoder()
        val c = chain(decoder)
        for (action in
            listOf(KeyAction.Enter, KeyAction.Backspace, KeyAction.Custom("insert_am"))) {
            c.press(action)
        }
        c.type("ㄋㄧˇ")
        c.press(KeyAction.Backspace)
        c.press(KeyAction.Zhuyin("ˇ"))
        c.press(KeyAction.Space)
        c.type("ㄋㄧˇ")
        c.press(KeyAction.Character('a'))
        assertEquals(0, decoder.resetCallCount)
        assertEquals("AM你你a", context.getCommittedText())
    }

    @Test
    fun `nothing is typed when telling the decoder fails`() {
        for (action in listOf(KeyAction.Enter, KeyAction.Custom("insert_am"))) {
            val c = chain(NoCandidates(failure = IllegalStateException("broken")))
            c.type("ㄅ")
            val before = c.state.value
            assertThrows<IllegalStateException> { c.press(action) }
            assertEquals("", context.getCommittedText())
            assertEquals(before, c.state.value)
        }
    }

    private class NoCandidates(private val failure: Exception? = null) : ZhuyinDecoder {
        var resets = 0

        override fun input(buffer: String): List<Candidate> = emptyList()

        override fun commit(candidate: Candidate) = Unit

        override fun reset() {
            failure?.let { throw it }
            resets++
        }
    }
}
