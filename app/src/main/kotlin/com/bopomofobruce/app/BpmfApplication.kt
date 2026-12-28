package com.bopomofobruce.app

import android.app.Application
import android.util.Log
import com.bopomofobruce.BuildConfig
import com.bopomofobruce.common.BpmfDependencyProvider
import com.bopomofobruce.common.KeyboardTheme
import com.bopomofobruce.common.LearningGate
import com.bopomofobruce.common.ZhuyinDecoder
import com.bopomofobruce.decoder.DecoderModule
import com.bopomofobruce.decoder.personal.PersonalizedZhuyinDecoder
import com.bopomofobruce.decoder.personal.RoomPersonalDictionary
import com.bopomofobruce.decoder.typo.withTypoTolerance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 手動 DI（ADR-0004）：整個 process 共用的物件都在這裡建立，`:ime` 透過 [BpmfDependencyProvider] 取用。 */
class BpmfApplication : Application(), BpmfDependencyProvider {
    override val learningGate = LearningGate()

    /** 還不能換：主題與設定頁在 #9、W2-C。 */
    override val keyboardTheme: StateFlow<KeyboardTheme> = MutableStateFlow(DefaultKeyboardTheme)

    override val zhuyinDecoder: ZhuyinDecoder by lazy {
        val primary = DecoderModule.create(this)
        val dictionary = RoomPersonalDictionary.open(this)
        fun personalized() =
            PersonalizedZhuyinDecoder(
                primary,
                dictionary,
                mayLearn = { learningGate.isAllowed },
                // 不印訊息：SQLite 的例外訊息可能帶著使用者打的字。
                onDictionaryError = { Log.e("BpmfApp", "個人字典讀寫失敗：${it.javaClass.name}") },
            )
        if (BuildConfig.TYPO_TOLERANCE) {
            withTypoTolerance(
                ::personalized,
                createGuesser = { DecoderModule.createTypoGuesser(this) },
                onError = { Log.e("BpmfApp", "附近鍵預測載入失敗：${it.javaClass.name}") },
            )
        } else {
            personalized()
        }
    }
}
