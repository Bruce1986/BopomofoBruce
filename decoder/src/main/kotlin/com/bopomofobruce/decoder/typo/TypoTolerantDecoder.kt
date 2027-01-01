package com.bopomofobruce.decoder.typo

import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.CandidateSource
import com.bopomofobruce.common.ZhuyinDecoder
import com.bopomofobruce.decoder.personal.ZhuyinReading

/**
 * 在照打的候選之外，加上「如果按錯一個鄰鍵」的猜測（docs/IMPROVEMENT_PLAN-20261228-0330-zhuyin-typo.md）。
 * - 有把握時（[TypoGuess.isFirst]）猜的排最前面，同讀音的其他字也列出來，讓使用者挑。
 * - 沒把握時只給一個，排第二；照打的候選裡已經有這個字，就把它搬到第二。
 * - 沒把握而照打的沒有候選時不猜：只有它一個就成了第一候選，按空白會上屏（例如聲調多按一下）。
 * - 照打的整段是使用者選過的詞，就不管多有把握都排第二：他真的打過這個音。
 *
 * 猜的候選涵蓋整段 composing，選了就整段上屏。
 *
 * [typed] 與 [corrected] 是兩個各自記得「上一次查了什麼」的 decoder，底下可以共用同一個引擎與個人字典；選了猜的字， 只有 [corrected] 收到
 * [commit]，所以個人字典記的是正確的讀音（owner 2026-12-28 裁決）。分兩個是因為個人字典靠前後兩次的 buffer 判斷是不是接著選，中間插進另一個讀音會讓它認錯。
 *
 * 執行緒規則同 [ZhuyinDecoder]。
 */
class TypoTolerantDecoder(
    private val typed: ZhuyinDecoder,
    private val corrected: ZhuyinDecoder,
    private val guesser: TypoGuesser,
) : ZhuyinDecoder {
    /** 最近一次 [input] 給的候選裡，哪些是猜的。 */
    private var guessedTexts: Set<String> = emptySet()

    override fun input(buffer: String): List<Candidate> {
        guessedTexts = emptySet()
        val guess = guesser.guess(buffer)
        val guessed = guess?.let(::wholeCandidates).orEmpty()
        // 後查照打的：共用的引擎要停在使用者打的讀音上。
        val own = typed.input(buffer)
        if (guess == null || guessed.isEmpty() || (own.isEmpty() && !guess.isFirst)) return own

        val merged =
            if (guess.isFirst && !isChosenBefore(own.firstOrNull(), buffer)) {
                guessedTexts = guessed.mapTo(HashSet()) { it.text }
                guessed + own.filter { it.text !in guessedTexts }
            } else {
                val best = guessed.first()
                // 照打的候選裡就有這個字時只是往前搬，選了記照打的讀音：它本來就念這個音。
                val listed = own.find { it.text == best.text }
                if (listed == null) guessedTexts = setOf(best.text)
                (own.take(1) + (listed ?: best) + own.drop(1)).distinctBy { it.text }
            }
        return merged.mapIndexed { index, candidate -> candidate.copy(score = 1f / (index + 1)) }
    }

    /**
     * 猜的讀音整段的候選。含注音符號的不要：猜的讀音有單獨一個聲母時，引擎會把符號本身當成字（「你ㄑ」）。
     *
     * `syllableCount` 換成 null（整段）：音節數是照猜的算，和使用者打的可能不同。
     */
    private fun wholeCandidates(guess: TypoGuess): List<Candidate> {
        val total = guess.reading.count { it == ' ' } + 1
        return corrected
            .input(guess.reading)
            .filter { (it.syllableCount ?: total) == total && it.text.none(BOPOMOFO::contains) }
            .map { it.copy(syllableCount = null) }
    }

    /** 第一候選一定是整段的。有鍵被後面的同類鍵蓋掉時不算：學過的是剩下那些鍵的讀音，不是他打的這一串。 */
    private fun isChosenBefore(first: Candidate?, buffer: String): Boolean {
        if (first?.source != CandidateSource.PERSONAL) return false
        val used = ZhuyinReading.parse(buffer)?.key.orEmpty()
        return used.count { it != ' ' } == buffer.count { it != ' ' }
    }

    private companion object {
        val BOPOMOFO = '\u3105'..'\u312F'
    }

    override fun commit(candidate: Candidate) {
        if (candidate.text in guessedTexts) {
            guessedTexts = emptySet()
            corrected.commit(candidate)
        } else {
            typed.commit(candidate)
        }
    }

    override fun reset() {
        guessedTexts = emptySet()
        corrected.reset()
        typed.reset()
    }
}

/**
 * 用 [createDecoder] 建兩個 decoder 接上猜測。猜測只是附加功能：[createGuesser] 失敗時交給 [onError]，然後照常打字、沒有猜測。
 * libchewing 會略過壞掉的字典檔繼續用其他的，猜測器則是少一份就不載入，所以真的可能只有它失敗。
 */
fun withTypoTolerance(
    createDecoder: () -> ZhuyinDecoder,
    createGuesser: () -> TypoGuesser,
    onError: (Throwable) -> Unit,
): ZhuyinDecoder {
    val guesser =
        try {
            createGuesser()
        } catch (e: Exception) {
            onError(e)
            return createDecoder()
        } catch (e: LinkageError) { // `.so` 缺符號
            onError(e)
            return createDecoder()
        }
    return TypoTolerantDecoder(typed = createDecoder(), corrected = createDecoder(), guesser)
}
