package com.bopomofobruce.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.bopomofobruce.common.ImeInputType

/**
 * 一個輸入欄位裡 `:ime` 在意的事。
 *
 * [enterAction]：Enter 要執行的 `EditorInfo.IME_ACTION_*`；null 表示 Enter 就是換行。
 */
data class FieldInfo(val type: ImeInputType, val enterAction: Int?, val mayLearn: Boolean)

internal fun imeInputType(inputType: Int): ImeInputType {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        // 數字密碼（PIN）也給數字鍵盤：密碼鍵盤的數字要長按才打得出來。
        InputType.TYPE_CLASS_NUMBER -> ImeInputType.NUMBER
        InputType.TYPE_CLASS_PHONE -> ImeInputType.PHONE
        InputType.TYPE_CLASS_DATETIME -> ImeInputType.DATE_TIME
        InputType.TYPE_CLASS_TEXT ->
            when (variation) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> ImeInputType.PASSWORD
                InputType.TYPE_TEXT_VARIATION_URI -> ImeInputType.URL
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> ImeInputType.EMAIL
                else -> ImeInputType.TEXT
            }
        else -> ImeInputType.TEXT
    }
}

/** 多行欄位會帶 `IME_FLAG_NO_ENTER_ACTION`，這時就算有動作，Enter 也是換行。 */
internal fun enterAction(imeOptions: Int): Int? {
    if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return null
    val action = imeOptions and EditorInfo.IME_MASK_ACTION
    return action.takeIf {
        it != EditorInfo.IME_ACTION_NONE && it != EditorInfo.IME_ACTION_UNSPECIFIED
    }
}
