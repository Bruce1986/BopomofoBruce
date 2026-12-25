package com.bopomofobruce.common

import kotlinx.coroutines.flow.StateFlow

/**
 * `:app` 的 Application 實作，`:ime` 從 `application` 取用（ADR-0004：手動 DI，避免 `:ime` 反向依賴 `:app`）。
 *
 * 要從這裡暴露的型別，介面必須在 `:common`。
 */
interface BpmfDependencyProvider {
    /** 整個 process 共用一個。第一次讀取會載入字典（磁碟 I/O），只能在 `:ime` 的背景執行緒讀；載入失敗時拋例外或 [LinkageError]。 */
    val zhuyinDecoder: ZhuyinDecoder

    val keyboardTheme: StateFlow<KeyboardTheme>

    val learningGate: LearningGate
}

/**
 * 目前的輸入欄位可不可以留下個人化紀錄。`:ime` 在換欄位時寫入，學習的一方（個人字典）每次寫磁碟前要讀取；兩邊都在 `:ime` 的背景執行緒上。
 *
 * 預設不可以：`:ime` 漏寫時是「學不到」，不是「把密碼存下來」。個人字典還沒有讀這個值，接進 App 之前要補上。
 */
class LearningGate {
    @Volatile var isAllowed: Boolean = false
}
