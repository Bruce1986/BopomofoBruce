package com.bopomofobruce.ime.chain

private const val TONE_MARKS = "ˊˇˋ˙"

/**
 * [buffer] 裡每個音節結束的位置（不含）。最後一個音節還沒標聲調時，結束位置就是字串結尾。
 *
 * 切法要和 decoder 讀 buffer 的方式一致（`bpmf.h`）：聲調符號或空白結束一個音節；前面沒有注音的聲調符號併進下一個音節，不自成一個。
 */
private fun syllableEnds(buffer: String): List<Int> {
    val ends = mutableListOf<Int>()
    var isOpen = false
    buffer.forEachIndexed { index, char ->
        when (char) {
            ' ' -> {
                if (isOpen) ends.add(index)
                isOpen = false
            }
            in TONE_MARKS -> {
                if (isOpen) ends.add(index + 1)
                isOpen = false
            }
            else -> isOpen = true
        }
    }
    if (isOpen) ends.add(buffer.length)
    return ends
}

/** 最後一個音節還沒標聲調，也還沒用空白（一聲）結束。 */
internal fun endsWithOpenSyllable(buffer: String): Boolean =
    buffer.isNotEmpty() && buffer.last() != ' ' && buffer.last() !in TONE_MARKS

/** 拿掉 [buffer] 開頭的 [count] 個音節；不夠拿時回空字串。 */
internal fun dropSyllables(buffer: String, count: Int): String {
    require(count > 0) { "count must be positive, but was $count" }
    val end = syllableEnds(buffer).getOrNull(count - 1) ?: return ""
    return buffer.substring(end).trimStart(' ')
}
