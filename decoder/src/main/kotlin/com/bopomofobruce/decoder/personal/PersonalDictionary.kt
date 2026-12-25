package com.bopomofobruce.decoder.personal

/**
 * 使用者選過的詞。[ZhuyinReading] 是查詢鍵，同一個讀音可以有多個詞。
 *
 * 全部是同步 I/O，要和 [com.bopomofobruce.common.ZhuyinDecoder] 在同一個背景 dispatcher 上呼叫，不可以在 main thread。
 */
interface PersonalDictionary {
    /** [reading] 的所有詞，最近選過的在前。 */
    fun find(reading: ZhuyinReading): List<String>

    /** 記下使用者為 [reading] 選了 [word]：沒有就新增，有就次數加一，並把它變成最近選過的。 */
    fun record(reading: ZhuyinReading, word: String)

    /** 忘掉 [reading] 的 [word]；本來就沒有時不做事。 */
    fun delete(reading: ZhuyinReading, word: String)
}
