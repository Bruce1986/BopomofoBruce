package com.bopomofobruce.ime

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource.PRIMARY
import com.bopomofobruce.common.ImeInputType
import com.bopomofobruce.common.InputState
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.LearningGate
import com.bopomofobruce.common.ZhuyinDecoder
import java.util.concurrent.Executor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InputControllerTest {
    private val queue = ArrayDeque<Runnable>()
    private var isPaused = false
    private val worker = Executor { if (isPaused) queue.add(it) else it.run() }
    private val gate = LearningGate()
    private val errors = mutableListOf<Throwable>()
    private val decoder = SentenceDecoder()
    private var loads = 0
    private val controller = controllerWith { decoder }

    private fun controllerWith(load: () -> ZhuyinDecoder) =
        InputController(
            worker,
            {
                loads++
                load()
            },
            gate,
            errors::add,
        )

    private val text = FieldInfo(ImeInputType.TEXT, enterAction = null, mayLearn = true)
    private val state
        get() = controller.state.value

    private fun InputController.press(vararg actions: KeyAction) =
        actions.forEach { press(KeyData("k", it)) }

    private fun InputController.type(zhuyin: String) =
        zhuyin.forEach { press(KeyAction.Zhuyin(it.toString())) }

    private fun InputController.start(
        field: FieldInfo = text,
        isRestart: Boolean = false,
        connection: RecordingConnection = RecordingConnection(),
    ) = connection.also { startInput(field, it, isRestart) }

    @Test
    fun `typing and choosing a candidate reaches the field`() {
        val field = controller.start()
        controller.type("ㄇㄟˊ")
        assertEquals(listOf("沒", "梅"), state.input.candidates.map { it.text })
        controller.select(1, state.input.candidates[1])
        assertEquals(listOf("梅"), field.log)
        assertEquals(InputState.EMPTY, state.input)
    }

    @Test
    fun `a tap on a candidate that has changed meanwhile is ignored`() {
        val field = controller.start()
        controller.type("ㄇㄟˊ")
        val seen = state.input.candidates[0]
        controller.type("ㄒ")
        controller.select(0, seen)
        assertEquals(emptyList<String>(), field.log)
        assertEquals("ㄇㄟˊㄒ", state.input.composing)
    }

    @Test
    fun `keys still queued for the old field never reach the new one`() {
        val old = controller.start()
        isPaused = true
        controller.press(KeyAction.Character('a'))
        val new = controller.start()
        controller.press(KeyAction.Character('b'))
        isPaused = false
        queue.forEach { it.run() }
        assertEquals(listOf("a"), old.log)
        assertEquals(listOf("b"), new.log)
    }

    @Test
    fun `a new field starts clean`() {
        val old = controller.start()
        controller.type("ㄇㄟˊ")
        controller.press(KeyAction.Shift, KeyAction.SymbolToggle)
        assertTrue(state.isShifted)
        val resets = decoder.resets
        controller.start()
        assertEquals(ImeUiState(), state)
        assertEquals(resets + 1, decoder.resets)
        assertEquals(emptyList<String>(), old.log)
    }

    @Test
    fun `reconnecting to the same field keeps the composing and uses the new connection`() {
        val first = controller.start()
        controller.type("ㄇㄟˊ")
        controller.press(KeyAction.SymbolToggle)
        val before = state
        val second = controller.start(text.copy(enterAction = 3), isRestart = true)
        assertEquals(before, state)
        controller.press(KeyAction.Space, KeyAction.Enter)
        assertEquals(emptyList<String>(), first.log)
        assertEquals(listOf("沒", "action 3"), second.log)
    }

    @Test
    fun `a restart that changes the kind of field, or comes first, starts over`() {
        controller.start(isRestart = true)
        assertEquals(KeyboardPage.ZHUYIN, state.page)
        controller.type("ㄇㄟˊ")
        controller.start(text.copy(type = ImeInputType.PASSWORD), isRestart = true)
        assertEquals(ImeUiState(KeyboardPage.PASSWORD), state)
    }

    @Test
    fun `learning is allowed only while a field that allows it is active`() {
        assertFalse(gate.isAllowed)
        controller.start()
        assertTrue(gate.isAllowed)
        controller.start(text.copy(mayLearn = false), isRestart = true)
        assertFalse(gate.isAllowed)
        controller.start()
        isPaused = true
        controller.start(text.copy(mayLearn = false))
        assertTrue(gate.isAllowed) // 前一欄還在排隊的按鍵仍照前一欄的規則
        isPaused = false
        queue.forEach { it.run() }
        assertFalse(gate.isAllowed)
        controller.start()
        controller.finishInput()
        assertFalse(gate.isAllowed)
    }

    @Test
    fun `enter performs the field's action only when nothing is being composed`() {
        val field = controller.start(text.copy(enterAction = 3))
        controller.type("ㄇㄟˊ")
        controller.press(KeyAction.Enter)
        assertEquals(listOf("ㄇㄟˊ"), field.log)
        controller.press(KeyAction.Enter)
        assertEquals(listOf("ㄇㄟˊ", "action 3"), field.log)
        val multiline = controller.start()
        controller.press(KeyAction.Enter)
        assertEquals(listOf("key 66"), multiline.log)
    }

    @Test
    fun `switching the keyboard keeps the composing`() {
        val field = controller.start()
        controller.type("ㄇㄟˊ")
        controller.press(KeyAction.LanguageToggle)
        assertEquals(KeyboardPage.ENGLISH, state.page)
        assertEquals("ㄇㄟˊ", state.input.composing)
        controller.press(KeyAction.Character('a'), KeyAction.Custom("unknown"))
        assertEquals(listOf("沒a"), field.log)
        assertEquals(KeyboardPage.ENGLISH, state.page)
    }

    @Test
    fun `a failure is reported, and typing goes on from a clean state`() {
        val field = controller.start()
        controller.type("ㄇㄟˊ")
        decoder.failure = IllegalStateException("broken")
        controller.press(KeyAction.Zhuyin("ㄒ"))
        assertEquals(1, errors.size)
        assertEquals(InputState.EMPTY, state.input)
        decoder.failure = null
        controller.type("ㄇㄟˊ")
        controller.press(KeyAction.Space)
        assertEquals(listOf("沒"), field.log)
    }

    @Test
    fun `even a failing reset does not leave the old composing behind`() {
        val field = controller.start()
        controller.type("ㄇㄟˊ")
        controller.press(KeyAction.Shift)
        decoder.failure = IllegalStateException("broken")
        decoder.isResetBroken = true
        controller.press(KeyAction.Zhuyin("ㄒ"))
        assertEquals(2, errors.size)
        assertEquals(ImeUiState(), state)
        controller.press(KeyAction.Character('a'))
        assertEquals(listOf("a"), field.log)
    }

    @Test
    fun `without a decoder the other keyboards still work`() {
        for (cause in listOf(IllegalStateException("no data"), UnsatisfiedLinkError("no so"))) {
            loads = 0
            errors.clear()
            val broken = controllerWith { throw cause }
            val field = broken.start()
            broken.press(KeyAction.Zhuyin("ㄇ"))
            assertTrue(broken.state.value.isZhuyinUnavailable)
            assertEquals(emptyList<Candidate>(), broken.state.value.input.candidates)
            broken.press(KeyAction.Backspace, KeyAction.LanguageToggle, KeyAction.Character('a'))
            assertEquals(listOf("a"), field.log)
            broken.start()
            assertTrue(broken.state.value.isZhuyinUnavailable)
            assertEquals(listOf<Throwable>(cause), errors)
            assertEquals(1, loads)
        }
    }

    @Test
    fun `the decoder is loaded on the worker, once`() {
        isPaused = true
        controller.start()
        controller.press(KeyAction.Zhuyin("ㄇ"))
        assertEquals(0, loads)
        isPaused = false
        queue.forEach { it.run() }
        controller.start()
        assertEquals(1, loads)
    }

    @Test
    fun `nothing is typed outside a field, and the page stays while the keyboard closes`() {
        controller.press(KeyAction.Character('a'))
        val field = controller.start()
        controller.press(KeyAction.LanguageToggle, KeyAction.Shift)
        controller.type("ㄇ")
        controller.finishInput()
        assertEquals(ImeUiState(KeyboardPage.ENGLISH), state)
        controller.press(KeyAction.Character('a'))
        assertEquals(emptyList<String>(), field.log)
        assertEquals(emptyList<Throwable>(), errors)
    }

    private class RecordingConnection : FieldConnection {
        val log = mutableListOf<String>()

        override fun commitText(text: String) {
            log += text
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) = error("不該呼叫")

        override fun sendKey(keyCode: Int) {
            log += "key $keyCode"
        }

        override fun performEnterAction(action: Int) {
            log += "action $action"
        }
    }

    private class SentenceDecoder : ZhuyinDecoder {
        var failure: Exception? = null
        var isResetBroken = false
        var resets = 0

        override fun input(buffer: String): List<Candidate> {
            failure?.let { throw it }
            return if (buffer.startsWith("ㄇㄟˊ"))
                listOf(
                    Candidate(if (buffer == "ㄇㄟˊ") "沒" else "沒有", 1f, PRIMARY),
                    Candidate("梅", 0.5f, PRIMARY),
                )
            else emptyList()
        }

        override fun commit(candidate: Candidate) = Unit

        override fun reset() {
            resets++
            if (isResetBroken) throw IllegalStateException("reset")
        }
    }
}
