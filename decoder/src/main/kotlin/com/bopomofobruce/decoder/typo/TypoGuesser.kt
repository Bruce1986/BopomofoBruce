package com.bopomofobruce.decoder.typo

import com.bopomofobruce.decoder.JniBpmfNative
import java.io.Closeable

/** 猜按錯一個鄰鍵時原本要打的讀音。 */
fun interface TypoGuesser {
    /** [buffer] 同 `ZhuyinDecoder.input`；沒有猜測時回 null。 */
    fun guess(buffer: String): TypoGuess?
}

/** [reading] 是一個音節一個空白的讀音，和 buffer 一樣可以直接拿去查候選。[isFirst]：夠有把握，可以排在照打的前面。 */
data class TypoGuess(val reading: String, val isFirst: Boolean)

/** `bpmf_typo.h` 的 Kotlin 端；JVM 測試注入 fake。語意照標頭，[guess] 的回傳格式見 `bpmf_jni.c`。 */
internal interface TypoNative {
    fun init(dataPath: String, dictionaries: String): Long

    fun guess(handle: Long, keys: String): ByteArray

    fun free(handle: Long)
}

internal object JniTypoNative : TypoNative {
    init {
        JniBpmfNative // 它負責載入兩個 .so
    }

    external override fun init(dataPath: String, dictionaries: String): Long

    external override fun guess(handle: Long, keys: String): ByteArray

    external override fun free(handle: Long)
}

/**
 * 生命週期與執行緒規則同 `ChewingZhuyinDecoder`：建立者負責 [close]，不 thread-safe；關閉後一律沒有猜測。
 *
 * @throws IllegalStateException 字典載入失敗。
 */
class NativeTypoGuesser
internal constructor(private val native: TypoNative, dataPath: String, dictionaries: List<String>) :
    TypoGuesser, Closeable {
    private var handle = native.init(dataPath, dictionaries.joinToString(","))

    init {
        check(handle != 0L) { "bpmf_typo_init() failed for chewing data path: $dataPath" }
    }

    override fun guess(buffer: String): TypoGuess? {
        if (handle == 0L) return null
        val result = native.guess(handle, buffer)
        if (result.isEmpty()) return null
        return TypoGuess(
            reading = String(result, 1, result.size - 1, Charsets.UTF_8),
            isFirst = result[0] == RANK_FIRST,
        )
    }

    override fun close() {
        val toFree = handle
        handle = 0L
        if (toFree != 0L) native.free(toFree)
    }

    private companion object {
        const val RANK_FIRST: Byte = 2
    }
}
