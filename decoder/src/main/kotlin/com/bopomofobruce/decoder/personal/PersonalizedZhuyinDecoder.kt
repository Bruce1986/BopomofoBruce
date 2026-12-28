package com.bopomofobruce.decoder.personal

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource
import com.bopomofobruce.common.ZhuyinDecoder

/**
 * 把個人字典疊在另一個 [ZhuyinDecoder] 上（ADR-0001：候選層合併）。
 *
 * 個人詞排在最前、最近選過的第一個，所以改字一次之後，同一個讀音的第一候選就是改過的結果。後面接 [primary] 的候選，重複的只留個人詞那一個。 分數依合併後的名次重給 `1 / (名次 +
 * 1)`，因為 `:ime` 會依分數重排，而兩邊的原始分數不能互比。
 *
 * **只影響候選，不影響 libchewing 的整句組字**：ADR-0007「動工前提之二」還需要把詞寫回 libchewing 的使用者詞庫，不在這裡。
 *
 * [onDictionaryError]：字典讀寫失敗（例如磁碟滿）時呼叫，然後當作沒有個人字典繼續。不往外拋，因為 `:ime` 是先 [commit] 再上屏，拋出去使用者就打不了字。
 *
 * 學習時會寫進磁碟，目前沒有「這一欄不要學習」的開關。`:ime` 接上之前要補：密碼欄位與帶 `IME_FLAG_NO_PERSONALIZED_LEARNING`
 * 的欄位（例如瀏覽器無痕模式）不可以留下紀錄。
 *
 * 執行緒規則同 [ZhuyinDecoder]。不負責關閉 [primary]。
 */
class PersonalizedZhuyinDecoder(
    private val primary: ZhuyinDecoder,
    private val dictionary: PersonalDictionary,
    private val onDictionaryError: (Exception) -> Unit,
) : ZhuyinDecoder {

    private var lastReading: ZhuyinReading? = null

    /**
     * 最近一次 [input] 回傳的候選文字，對應到 [primary] 的原候選；只有個人字典才有的詞對應 null。
     *
     * 用文字當鍵：同一次回傳裡文字不重複，而呼叫端交回來的 [Candidate] 可能是重建過的（分數是浮點數），整個物件比對會漏掉。
     */
    private var lastCandidates: Map<String, Candidate?> = emptyMap()

    override fun input(buffer: String): List<Candidate> {
        val primaryByText = primary.input(buffer).associateByFirst { it.text }
        val reading = ZhuyinReading.parse(buffer)

        val originals = LinkedHashMap<String, Candidate?>()
        val merged = ArrayList<Candidate>()
        fun add(word: String, source: CandidateSource) {
            if (word in originals) return
            originals[word] = primaryByText[word]
            merged.add(Candidate(word, 1f / (merged.size + 1), source))
        }
        reading?.let(::findOrReport)?.forEach { add(it, CandidateSource.PERSONAL) }
        primaryByText.values.forEach { add(it.text, it.source) }

        lastReading = reading
        lastCandidates = originals
        return merged
    }

    /**
     * 轉告 [primary] 並學習。文字不在最近一次 [input] 回傳的候選裡時不做事；文字相同就當作選了最近那一次的同字候選，所以呼叫端不要交回舊清單的候選。
     *
     * 只轉告、不學習的兩種情況：buffer 解析不出讀音；候選的字數和讀音的音節數不同。
     */
    override fun commit(candidate: Candidate) {
        if (candidate.text !in lastCandidates) return
        lastCandidates[candidate.text]?.let(primary::commit)
        val reading = lastReading ?: return
        // primary 目前可能只給最後一個音節的候選（bpmf.h）；字數和音節數對不上就不是整段讀音的詞，學了之後會一直排在第一。
        if (candidate.text.codePointCount(0, candidate.text.length) != reading.syllableCount) return
        try {
            dictionary.record(reading, candidate.text)
        } catch (e: Exception) {
            onDictionaryError(e)
        }
    }

    override fun reset() {
        lastReading = null
        lastCandidates = emptyMap()
        primary.reset()
    }

    private fun findOrReport(reading: ZhuyinReading): List<String> =
        try {
            dictionary.find(reading)
        } catch (e: Exception) {
            onDictionaryError(e)
            emptyList()
        }
}

/** 同鍵時留第一個；標準庫的 `associateBy` 留最後一個，會丟掉名次較前的候選。 */
private fun <T, K> List<T>.associateByFirst(key: (T) -> K): Map<K, T> =
    LinkedHashMap<K, T>().also { map -> forEach { map.putIfAbsent(key(it), it) } }
