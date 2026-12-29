package com.bopomofobruce.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * 在這個輸入欄位打的字可不可以記進個人字典。
 *
 * 分不出來時一律當作不可以：少學一次只是下次多選一次字，多學一次會把密碼留在磁碟上。下列欄位不學：
 * - App 要求不要學（`IME_FLAG_NO_PERSONALIZED_LEARNING`，例如瀏覽器無痕模式）。
 * - 密碼欄：文字的三種（含「顯示密碼」）與數字密碼。
 * - App 要求不要給建議（`TYPE_TEXT_FLAG_NO_SUGGESTIONS`）：帳號、驗證碼常這樣標。
 * - 欄位的細分種類不是 Android 目前定義的。
 * - 沒有欄位（null）或沒有說明類型（`TYPE_NULL`，例如終端機，密碼就打在同一個畫面）。
 */
fun EditorInfo?.allowsPersonalizedLearning(): Boolean =
    this != null && allowsPersonalizedLearning(inputType, imeOptions)

internal fun allowsPersonalizedLearning(inputType: Int, imeOptions: Int): Boolean {
    if (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return false
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT ->
            inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0 &&
                variation != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
                variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
                // 網頁密碼是目前最大的值，再大的都不認得。
                variation < InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_NORMAL
        InputType.TYPE_CLASS_PHONE -> variation == 0 // 電話欄沒有定義細分種類
        // 日期時間、日期、時間；時間是最大的值。
        InputType.TYPE_CLASS_DATETIME -> variation <= InputType.TYPE_DATETIME_VARIATION_TIME
        else -> false
    }
}
