package com.bopomofobruce.ime

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource.PRIMARY
import com.bopomofobruce.common.ImeInputType
import com.bopomofobruce.common.InputState
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.LearningGate
import com.bopomofobruce.common.ZhuyinDecoder
import java.io.IOException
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
    private val decoder = SentenceDecoder(gate)
    private var loads = 0
    private var time = 10_000L
    private val unknown = mutableListOf<KeyAction>()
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
            unknown::add,
            { time },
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
    fun `a tap on a candidate that has moved to another place is ignored`() {
        val field = controller.start()
        controller.type("ㄇㄟˊ")
        val seen = state.input.candidates[1] // 梅
        controller.select(0, seen)
        assertEquals(emptyList<String>(), field.log)
        assertEquals("ㄇㄟˊ", state.input.composing)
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
    fun `a zhuyin key pressed before the password keyboard shows up does nothing`() {
        for ((inputType, page) in
            listOf(0x81 to KeyboardPage.PASSWORD, 0x12 to KeyboardPage.NUMBER)) {
            controller.start()
            isPaused = true
            val field = controller.start(fieldInfo(inputType, 0, mayLearn = false, id = null))
            controller.type("ㄇㄟˊ") // 畫面還沒換，手指按到的是舊的注音鍵
            controller.press(KeyAction.Character('1'))
            isPaused = false
            while (queue.isNotEmpty()) queue.removeFirst().run()
            assertEquals(ImeUiState(page, hasZhuyin = false), state)
            assertEquals(listOf("1"), field.log)
        }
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
    fun `a reconnection right after typing keeps the rest of the composing`() {
        val first = controller.start()
        controller.type("ㄇㄟˊㄒ")
        controller.select(1, state.input.candidates[1]) // 梅，只用掉一個音節
        val before = state
        assertEquals("ㄒ", before.input.composing)
        time += 500
        val second = controller.start(text.copy(enterAction = 3), isRestart = true)
        assertEquals(before, state)
        controller.press(KeyAction.Enter, KeyAction.Enter)
        assertEquals(listOf("梅"), first.log)
        assertEquals(listOf("ㄒ", "action 3"), second.log)
    }

    @Test
    fun `any other reconnection may be another field, so the composing is dropped`() {
        val first = controller.start()
        controller.press(KeyAction.Character('a'), KeyAction.LanguageToggle)
        time += 501
        controller.type("ㄇㄟˊ")
        val second = controller.start(isRestart = true)
        assertEquals(ImeUiState(KeyboardPage.ENGLISH), state) // 頁面留著
        controller.press(KeyAction.Space)
        assertEquals(listOf("a"), first.log)
        assertEquals(listOf(" "), second.log)
    }

    @Test
    fun `a reconnection asked for while the text is still going out keeps the composing`() {
        val first = controller.start()
        val second = RecordingConnection()
        controller.type("ㄇㄟˊㄒ")
        first.onCommit = {
            isPaused = true
            controller.startInput(text, second, isRestart = true)
            isPaused = false
            time += 1 // commitText 返回得比 App 的反應晚
        }
        controller.select(1, state.input.candidates[1])
        queue.forEach { it.run() }
        assertEquals("ㄒ", state.input.composing)
        controller.press(KeyAction.Enter)
        assertEquals(listOf("梅"), first.log)
        assertEquals(listOf("ㄒ"), second.log)
    }

    @Test
    fun `a reconnection asked for before the text went out is not a reaction to it`() {
        val first = controller.start()
        controller.type("ㄇㄟˊㄒ")
        isPaused = true
        controller.select(1, state.input.candidates[1]) // 梅，還在排隊
        val second = controller.start(isRestart = true)
        time += 100 // 輪到上屏時，重新連線早就要求過了
        isPaused = false
        queue.forEach { it.run() }
        assertEquals(InputState.EMPTY, state.input)
        controller.press(KeyAction.Space)
        assertEquals(listOf("梅"), first.log)
        assertEquals(listOf(" "), second.log)
    }

    @Test
    fun `the decoder is only ever cleared while learning is closed`() {
        val hidden = text.copy(mayLearn = false)
        for (field in listOf(text, hidden, text)) {
            controller.start(field)
            assertEquals(field.mayLearn, gate.isAllowed)
            controller.type("ㄇㄟˊ")
        }
        val resets = decoder.resets
        controller.finishInput()
        assertEquals(resets + 1, decoder.resets)
        assertEquals(emptyList<Boolean>(), decoder.resetsWithLearning)
    }

    @Test
    fun `a decoder that cannot be cleared does not stop a field from starting or ending`() {
        controller.start()
        decoder.isResetBroken = true
        controller.start(text.copy(type = ImeInputType.PASSWORD, mayLearn = false))
        assertEquals(1, errors.size)
        assertEquals(KeyboardPage.PASSWORD, state.page)
        controller.finishInput()
        assertEquals(2, errors.size)
        assertFalse(gate.isAllowed)
    }

    @Test
    fun `a reconnection in a field where nothing has gone out yet drops the composing`() {
        controller.start()
        controller.type("ㄇㄟˊ")
        controller.start(isRestart = true)
        assertEquals(InputState.EMPTY, state.input)
    }

    @Test
    fun `what was typed where learning is not allowed is never learned elsewhere`() {
        val hidden = text.copy(mayLearn = false)
        controller.start(hidden)
        controller.press(KeyAction.Character('a')) // 剛上屏完
        controller.type("ㄇㄟˊ")
        val open = controller.start(isRestart = true)
        controller.press(KeyAction.Space)
        assertEquals(listOf(" "), open.log)
        assertEquals(emptyList<Boolean>(), decoder.commitsWithLearning)
    }

    @Test
    fun `a restart in a field that is visibly another one, or comes first, starts over`() {
        controller.start(text.copy(type = ImeInputType.PASSWORD), isRestart = true)
        assertEquals(KeyboardPage.PASSWORD, state.page)
        for (other in listOf(text.copy(type = ImeInputType.PASSWORD), text.copy(id = "other"))) {
            controller.start()
            controller.press(KeyAction.Character('a'), KeyAction.SymbolToggle)
            controller.type("ㄇㄟˊ")
            controller.start(other, isRestart = true)
            val fresh = KeyboardNavigator(other.type)
            assertEquals(ImeUiState(fresh.current, hasZhuyin = fresh.hasZhuyin), state)
        }
    }

    @Test
    fun `the right keyboard is shown before the dictionary is loaded`() {
        val seen = mutableListOf<ImeUiState>()
        lateinit var slow: InputController
        slow = controllerWith {
            seen += slow.state.value
            decoder
        }
        slow.start(text.copy(type = ImeInputType.PASSWORD))
        assertEquals(listOf(ImeUiState(KeyboardPage.PASSWORD, hasZhuyin = false)), seen)
    }

    @Test
    fun `a field that only takes ASCII starts in English`() {
        controller.start(text.copy(isAsciiOnly = true))
        assertEquals(KeyboardPage.ENGLISH, state.page)
    }

    @Test
    fun `emoji are typed from their own keyboard`() {
        val field = controller.start()
        controller.press(KeyAction.SymbolToggle, KeyAction.Custom("switch_to_emoji"))
        assertEquals("emoji-smileys-1", state.keyboard(isLandscape = false).id)
        controller.press(KeyAction.Custom("show_keyboard:kaomoji-laugh"))
        assertEquals("kaomoji-laugh", state.keyboard(isLandscape = true).id)
        controller.press(KeyAction.Custom("insert_text:(^_^)"), KeyAction.Custom("switch_back"))
        assertEquals("symbol-standard-page1", state.keyboard(isLandscape = false).id)
        assertEquals(listOf("(^_^)"), field.log)
        assertEquals(emptyList<KeyAction>(), unknown)
    }

    @Test
    fun `held keys do not pile up`() {
        val field = controller.start()
        val delete = KeyData("⌫", KeyAction.Backspace)
        controller.press(delete)
        field.log.clear()
        isPaused = true
        repeat(5) { controller.repeat(delete) }
        isPaused = false
        queue.forEach { it.run() }
        assertEquals(listOf("key 67"), field.log)
        controller.repeat(delete)
        assertEquals(listOf("key 67", "key 67"), field.log)
    }

    @Test
    fun `a held key is not queued again while the previous one is still being handled`() {
        val field = controller.start()
        val delete = KeyData("⌫", KeyAction.Backspace)
        controller.press(delete)
        field.log.clear()
        field.onSendKey = {
            field.onSendKey = null
            isPaused = true
            controller.repeat(delete)
            isPaused = false
        }
        controller.repeat(delete)
        assertEquals(0, queue.size)
        controller.repeat(delete)
        assertEquals(listOf("key 67", "key 67"), field.log)
    }

    @Test
    fun `only backspace is remembered as held, so what was typed does not stay in memory`() {
        val field = controller.start()
        val key = KeyData("4", KeyAction.Character('4'))
        controller.press(key)
        controller.repeat(key)
        assertEquals(listOf("4"), field.log)
    }

    @Test
    fun `a key held while the field changes does not go on in the new field`() {
        val delete = KeyData("⌫", KeyAction.Backspace)
        for ((next, isRestart) in listOf(text to false, text.copy(id = "next") to true)) {
            val old = controller.start()
            controller.press(delete)
            val new = controller.start(next, isRestart)
            controller.repeat(delete)
            controller.press(KeyData("a", KeyAction.Character('a'))) // 別的手指按別的鍵也不算
            controller.repeat(delete)
            assertEquals(listOf("key 67"), old.log)
            assertEquals(listOf("a"), new.log)
            controller.press(delete)
            controller.repeat(delete)
            assertEquals(listOf("a", "key 67", "key 67"), new.log)
        }
    }

    @Test
    fun `a held key goes on when the app reconnects the same field after every deletion`() {
        val delete = KeyData("⌫", KeyAction.Backspace)
        controller.start()
        controller.press(delete)
        repeat(2) {
            val again = controller.start(isRestart = true)
            controller.repeat(delete)
            assertEquals(listOf("key 67"), again.log)
        }
    }

    @Test
    fun `only keys nobody knows are reported as unknown`() {
        controller.start()
        val strange = KeyAction.Custom("unknown")
        controller.press(KeyAction.SymbolToggle, KeyAction.Custom("insert_am"), strange)
        assertEquals(listOf<KeyAction>(strange), unknown)
        assertEquals(emptyList<Throwable>(), errors)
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
        for (failure in
            listOf(IllegalStateException("broken"), UnsatisfiedLinkError("no symbol"))) {
            errors.clear()
            controller.type("ㄇㄟˊ")
            decoder.failure = failure
            controller.press(KeyAction.Zhuyin("ㄒ"))
            assertEquals(listOf<Throwable>(failure), errors)
            assertEquals(InputState.EMPTY, state.input)
            decoder.failure = null
        }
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
            assertEquals(InputState.EMPTY, broken.state.value.input)
            broken.press(KeyAction.Backspace, KeyAction.LanguageToggle, KeyAction.Character('a'))
            assertEquals(listOf("key 67", "a"), field.log) // 退格刪的是欄位裡的字，不是看不見的注音
            broken.start()
            assertTrue(broken.state.value.isZhuyinUnavailable)
            assertEquals(listOf<Throwable>(cause), errors)
            assertEquals(1, loads)
        }
    }

    @Test
    fun `loading is tried again in the next field after an IO error, but not on every key`() {
        var isDiskFull = true
        val recovering = controllerWith {
            if (isDiskFull) throw IOException("no space") else decoder
        }
        recovering.start()
        recovering.press(KeyAction.Zhuyin("ㄇ"), KeyAction.Zhuyin("ㄟ"))
        assertEquals(1, loads)
        recovering.start()
        assertEquals(2, loads)
        assertTrue(recovering.state.value.isZhuyinUnavailable)
        isDiskFull = false
        recovering.start()
        recovering.type("ㄇㄟˊ")
        assertEquals(3, loads)
        assertFalse(recovering.state.value.isZhuyinUnavailable)
        assertTrue(recovering.state.value.input.candidates.isNotEmpty())
        recovering.start()
        assertEquals(3, loads)
    }

    @Test
    fun `a decoder that fails to load while no field is active is still reported as unavailable`() {
        val broken = controllerWith { throw IllegalStateException("no data") }
        broken.finishInput()
        assertTrue(broken.state.value.isZhuyinUnavailable)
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
        var onSendKey: (() -> Unit)? = null
        var onCommit: (() -> Unit)? = null

        override fun commitText(text: String) {
            log += text
            onCommit?.invoke()
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) = error("不該呼叫")

        override fun sendKey(keyCode: Int) {
            log += "key $keyCode"
            onSendKey?.invoke()
        }

        override fun performEnterAction(action: Int) {
            log += "action $action"
        }
    }

    private class SentenceDecoder(private val gate: LearningGate) : ZhuyinDecoder {
        /** 選字當下可以學習的那幾次。 */
        val commitsWithLearning = mutableListOf<Boolean>()
        var failure: Throwable? = null
        var isResetBroken = false
        var resets = 0

        /** reset 當下可以學習的那幾次。 */
        val resetsWithLearning = mutableListOf<Boolean>()

        override fun input(buffer: String): List<Candidate> {
            failure?.let { throw it }
            return if (buffer.startsWith("ㄇㄟˊ"))
                listOf(
                    Candidate(if (buffer == "ㄇㄟˊ") "沒" else "沒有", 1f, PRIMARY),
                    Candidate("梅", 0.5f, PRIMARY, syllableCount = 1),
                )
            else emptyList()
        }

        override fun commit(candidate: Candidate) {
            if (gate.isAllowed) commitsWithLearning += true
        }

        override fun reset() {
            resets++
            if (gate.isAllowed) resetsWithLearning += true
            if (isResetBroken) throw IllegalStateException("reset")
        }
    }
}
