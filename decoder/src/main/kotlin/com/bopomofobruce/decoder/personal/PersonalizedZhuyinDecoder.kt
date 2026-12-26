package com.bopomofobruce.decoder.personal

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource
import com.bopomofobruce.common.ZhuyinDecoder

/**
 * 把個人字典疊在另一個 [ZhuyinDecoder] 上（ADR-0001：候選層合併）。
 *
 * 候選的順序：
 * 1. 整段 composing 的個人詞，最近選過的在前。所以改字一次之後，同一個讀音的第一候選就是改過的結果。
 * 2. [primary] 給整段 composing 的候選（整句）。
 * 3. 只涵蓋前幾個音節的候選，由長到短；同樣長度時個人詞在前。
 * 4. [primary] 給的音節數和這裡解析出來的對不上的候選。
 *
 * 重複的只留第一個。分數依合併後的名次重給 `1 / (名次 + 1)`，因為 `:ime` 會依分數重排，而兩邊的原始分數不能互比。
 *
 * **分段選字會合起來學**：整句是「眉心聞」時，先選「沒」、再選「新聞」，除了各學一次，還會學到整段是「沒新聞」。
 *
 * **只影響候選，不影響 libchewing 的整句組字**：學過「沒新聞」之後，「沒新聞」是同讀音的第一候選，但夾在更長的句子裡時仍由 libchewing
 * 決定。ADR-0007「動工前提之二」還需要把詞寫回 libchewing 的使用者詞庫，不在這裡。
 *
 * [onDictionaryError]：字典讀寫失敗（例如磁碟滿）時呼叫，然後當作沒有個人字典繼續。不往外拋，因為 `:ime` 是先 [commit] 再上屏，拋出去使用者就打不了字。
 *
 * [mayLearn]：目前的輸入欄位可不可以留下紀錄，每次 [commit] 都會問；`:ime` 用 `EditorInfo.allowsPersonalizedLearning()`
 * 回答。回 false 時什麼都不寫（連已學過的詞也不更新次數），但學過的詞照樣列在候選裡。刻意不給預設值：忘了接會編譯不過，而不是默默把密碼存進磁碟。
 *
 * 執行緒規則同 [ZhuyinDecoder]。不負責關閉 [primary]。
 */
class PersonalizedZhuyinDecoder(
    private val primary: ZhuyinDecoder,
    private val dictionary: PersonalDictionary,
    private val mayLearn: () -> Boolean,
    private val onDictionaryError: (Exception) -> Unit,
) : ZhuyinDecoder {

    private var lastReading: ZhuyinReading? = null

    /**
     * 最近一次 [input] 回傳的候選，以文字為鍵。
     *
     * 同一次回傳裡文字不重複，而呼叫端交回來的 [Candidate] 可能是重建過的（分數是浮點數），整個物件比對會漏掉。
     */
    private var lastOffers: Map<String, Offer> = emptyMap()

    /** 還沒選完的一段 composing：前面已經選了什麼。 */
    private var chosenSoFar: ChosenSoFar? = null

    override fun input(buffer: String): List<Candidate> {
        // 先拿走、查完才放回：primary 拋例外時不要留著，否則下一段會被當成接著選。代價是選了兩段以上、查剩下的注音失敗後再選，
        // 整段只會從重選的那一段接起。
        val pending = chosenSoFar
        chosenSoFar = null
        val fromPrimary = primary.input(buffer)
        val reading = ZhuyinReading.parse(buffer)
        val total = reading?.syllableCount

        // 重複的文字留第一個（分數較高）。
        val primaryByText = HashMap<String, Candidate>()
        for (candidate in fromPrimary) primaryByText.putIfAbsent(candidate.text, candidate)

        val offers = LinkedHashMap<String, Offer>()
        var isDictionaryUsable = true // 壞掉時每種長度都會失敗，一次按鍵只回報一次
        fun addPersonal(count: Int) {
            if (reading == null || count > MAX_LEARNED_SYLLABLES || !isDictionaryUsable) return
            val words = findOrReport(reading.take(count))
            isDictionaryUsable = words != null
            for (word in words.orEmpty()) {
                offers.putIfAbsent(
                    word,
                    Offer(primaryByText[word], CandidateSource.PERSONAL, count),
                )
            }
        }
        fun addPrimary(candidate: Candidate) {
            offers.putIfAbsent(
                candidate.text,
                Offer(candidate, candidate.source, candidate.syllableCount),
            )
        }

        if (total == null) {
            fromPrimary.forEach(::addPrimary)
        } else {
            val byCount = fromPrimary.groupBy { it.syllableCount ?: total }
            addPersonal(total)
            byCount[total]?.forEach(::addPrimary)
            // primary 沒有候選，表示 buffer 裡有打錯或沒打完的音節；這時不要單獨給前幾個音節的詞。
            if (fromPrimary.isNotEmpty()) {
                for (count in total - 1 downTo 1) {
                    addPersonal(count)
                    byCount[count]?.forEach(::addPrimary)
                }
            }
            // 音節數對不上解析結果的（兩邊切法不同）排最後，不要無聲丟掉。
            fromPrimary.forEach(::addPrimary)
        }

        lastReading = reading
        lastOffers = offers
        chosenSoFar = pending?.continuedBy(buffer, reading)
        return offers.entries.mapIndexed { index, (text, offer) ->
            Candidate(text, 1f / (index + 1), offer.source, offer.syllableCount)
        }
    }

    /**
     * 轉告 [primary] 並學習。文字不在最近一次 [input] 回傳的候選裡時不做事；文字相同就當作選了最近那一次的同字候選，所以呼叫端不要交回舊清單的候選。
     *
     * 只轉告、不學習的情況：buffer 解析不出讀音；候選的字數和它用掉的音節數不同；候選用掉的音節比解析出來的多；超過 [MAX_LEARNED_SYLLABLES]
     * 個音節；[mayLearn] 回 false。
     */
    override fun commit(candidate: Candidate) {
        val offer = lastOffers[candidate.text] ?: return
        offer.original?.let(primary::commit)
        // 選了一段之後還沒查過剩下的注音，就又交來一次：不是接著選。
        val soFar = chosenSoFar?.takeIf { it.lastBuffer != null }
        chosenSoFar = null
        // 分段選到一半也不留：否則換到可以學習的欄位後，會把這裡選過的字一起存下來。
        if (!mayLearn()) return

        val reading = lastReading ?: return
        val text = candidate.text
        val count = offer.syllableCount ?: reading.syllableCount
        if (text.codePointCount(0, text.length) != count || count > reading.syllableCount) return
        val chosen = reading.take(count)
        learn(chosen, text)

        // 已經長到不會學的就不再累積，但仍要留著：清掉的話，後面幾段會被當成新的一段合起來學。
        val isFull = soFar != null && soFar.reading.syllableCount > MAX_LEARNED_SYLLABLES
        val wholeReading =
            if (soFar == null) chosen else if (isFull) soFar.reading else soFar.reading + chosen
        val wholeText = if (isFull) soFar.text else soFar?.text.orEmpty() + text
        if (count < reading.syllableCount) {
            chosenSoFar = ChosenSoFar(wholeReading, wholeText, rest = reading.drop(count))
        } else if (soFar != null) {
            learn(wholeReading, wholeText)
        }
    }

    override fun reset() {
        lastReading = null
        lastOffers = emptyMap()
        chosenSoFar = null
        primary.reset()
    }

    private fun learn(reading: ZhuyinReading, word: String) {
        if (reading.syllableCount > MAX_LEARNED_SYLLABLES) return
        try {
            dictionary.record(reading, word)
        } catch (e: Exception) {
            onDictionaryError(e)
        }
    }

    private fun findOrReport(reading: ZhuyinReading): List<String>? =
        try {
            dictionary.find(reading)
        } catch (e: Exception) {
            onDictionaryError(e)
            null
        }

    /** [original] 是 [primary] 的原候選；只有個人字典才有的詞是 null。 */
    private class Offer(
        val original: Candidate?,
        val source: CandidateSource,
        val syllableCount: Int?,
    )

    /** [rest] 是選完之後剩下的讀音；[lastBuffer] 是之後最近一次查的 buffer，還沒查過時是 null。 */
    private class ChosenSoFar(
        val reading: ZhuyinReading,
        val text: String,
        val rest: ZhuyinReading,
        val lastBuffer: String? = null,
    ) {
        /**
         * [buffer] 還是同一段 composing 時回更新過的自己，否則回 null。
         *
         * 處理鏈在 Enter 送出、退格刪光、插字時會呼叫 [reset]，但這裡不靠它：沒有 [reset] 時，看得出來的只有下一個 buffer
         * 不再接著上一個變長。所以中途退格過的（只刪掉一部分時處理鏈不會 [reset]），也當作不是同一段。
         *
         * 一樣長也不算接著：處理鏈只在 buffer 變了才查，又查到同一串，代表前一段已經送出、使用者重新打了一樣的音。
         */
        fun continuedBy(buffer: String, bufferReading: ZhuyinReading?): ChosenSoFar? {
            val isContinued =
                if (lastBuffer == null) bufferReading == rest
                else buffer.length > lastBuffer.length && buffer.startsWith(lastBuffer)
            return if (isContinued) ChosenSoFar(reading, text, rest, buffer) else null
        }
    }

    private companion object {
        /** libchewing 最長的詞（`MAX_PHRASE_LEN`）。更長的是整句話，不是詞；存進字典只會留下使用者打過什麼。 */
        const val MAX_LEARNED_SYLLABLES = 11
    }
}
