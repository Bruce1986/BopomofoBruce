package com.bopomofobruce.decoder.personal

/**
 * 正規化過的讀音：音節之間固定一個空白，例如 `"ㄍㄨㄥ ㄖㄣˊ"`。
 *
 * composing buffer 對同一個讀音有好幾種寫法，直接拿 buffer 當鍵會查不到先前學過的詞。這裡照 libchewing 讀 buffer 的方式（見 `bpmf.h`）還原：
 * - buffer 最後一個音節是一聲時，結尾的空白可有可無；已有聲調的音節後面多一個空白沒有作用。
 * - 音節還沒結束時，聲母、介音、韻母各只有一格，後打的蓋掉先打的：誤按 ㄏ 再打成的 `ㄏㄋㄧˇ` 就是 `ㄋㄧˇ`。
 */
@JvmInline
value class ZhuyinReading private constructor(val key: String) {
    val syllableCount: Int
        get() = key.count { it == ' ' } + 1

    /** 前 [count] 個音節；[count] 要在 `1..syllableCount`。 */
    internal fun take(count: Int): ZhuyinReading = slice(0, count)

    /** 去掉前 [count] 個音節；[count] 要在 `0..<syllableCount`。 */
    internal fun drop(count: Int): ZhuyinReading = slice(count, syllableCount)

    internal operator fun plus(other: ZhuyinReading) = ZhuyinReading("$key ${other.key}")

    internal fun startsWith(other: ZhuyinReading) = "$key ".startsWith("${other.key} ")

    private fun slice(from: Int, to: Int): ZhuyinReading {
        val syllables = key.split(' ')
        require(from in 0..<to && to <= syllables.size) { "$from..<$to of ${syllables.size}" }
        return ZhuyinReading(syllables.subList(from, to).joinToString(" "))
    }

    companion object {
        private const val TONE_MARKS = "ˊˇˋ˙"

        /** [buffer] 是空的、含注音以外的字，或有聲調前面沒有注音時回 null。 */
        fun parse(buffer: String): ZhuyinReading? {
            val syllables = mutableListOf<String>()
            val pending = PendingSyllable()
            for (char in buffer) {
                when (char) {
                    ' ' -> if (!pending.isEmpty()) syllables.add(pending.finish(""))
                    in TONE_MARKS -> {
                        if (pending.isEmpty()) return null
                        syllables.add(pending.finish(char.toString()))
                    }
                    in 'ㄅ'..'ㄙ' -> pending.initial = char.toString()
                    in 'ㄧ'..'ㄩ' -> pending.medial = char.toString()
                    in 'ㄚ'..'ㄦ' -> pending.rhyme = char.toString()
                    else -> return null
                }
            }
            if (!pending.isEmpty()) syllables.add(pending.finish(""))
            return if (syllables.isEmpty()) null else ZhuyinReading(syllables.joinToString(" "))
        }
    }

    private class PendingSyllable {
        var initial = ""
        var medial = ""
        var rhyme = ""

        fun isEmpty() = initial.isEmpty() && medial.isEmpty() && rhyme.isEmpty()

        fun finish(tone: String): String {
            val syllable = initial + medial + rhyme + tone
            initial = ""
            medial = ""
            rhyme = ""
            return syllable
        }
    }
}
