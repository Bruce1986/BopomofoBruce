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
                variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation != InputType.TYPE_NUMBER_VARIATION_PASSWORD
        InputType.TYPE_CLASS_PHONE,
        InputType.TYPE_CLASS_DATETIME -> true
        else -> false
    }
}
