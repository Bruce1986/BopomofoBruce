package com.bopomofobruce.decoder.typo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeTypoGuesserTest {
    private class FakeNative(private val handle: Long = 7) : TypoNative {
        var result = ByteArray(0)
        val calls = mutableListOf<String>()

        override fun init(dataPath: String, dictionaries: String): Long {
            calls += "init $dataPath $dictionaries"
            return handle
        }

        override fun guess(handle: Long, keys: String): ByteArray {
            calls += "guess $handle $keys"
            return result
        }

        override fun free(handle: Long) {
            calls += "free $handle"
        }
    }

    private val native = FakeNative()

    @Test
    fun `reads the rank and the reading`() {
        val guesser = NativeTypoGuesser(native, "/data", listOf("word.dat", "tsi.dat"))
        native.result = byteArrayOf(2) + "ㄐㄧㄣ ㄊㄧㄢ".toByteArray()
        assertEquals(TypoGuess("ㄐㄧㄣ ㄊㄧㄢ", isFirst = true), guesser.guess("ㄍㄧㄣ ㄊㄧㄢ "))
        native.result = byteArrayOf(1) + "ㄕ".toByteArray()
        assertEquals(TypoGuess("ㄕ", isFirst = false), guesser.guess("ㄔ "))
        native.result = ByteArray(0)
        assertNull(guesser.guess("ㄅ"))
        assertEquals("init /data word.dat,tsi.dat", native.calls.first())
        assertEquals("guess 7 ㄍㄧㄣ ㄊㄧㄢ ", native.calls[1])
    }

    @Test
    fun `a dictionary that does not load is an error`() {
        assertThrows(IllegalStateException::class.java) {
            NativeTypoGuesser(FakeNative(handle = 0), "/data", listOf("word.dat"))
        }
    }

    @Test
    fun `nothing reaches the native side after close`() {
        val guesser = NativeTypoGuesser(native, "/data", listOf("word.dat"))
        native.result = byteArrayOf(1) + "ㄕ".toByteArray()
        guesser.close()
        guesser.close()
        assertNull(guesser.guess("ㄔ "))
        assertEquals(listOf("free 7"), native.calls.drop(1))
    }
}
