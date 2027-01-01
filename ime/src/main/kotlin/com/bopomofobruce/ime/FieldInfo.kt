package com.bopomofobruce.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.bopomofobruce.common.ImeInputType

/**
 * 一個輸入欄位裡 `:ime` 在意的事。
 * - [enterAction]：Enter 要執行的 `EditorInfo.IME_ACTION_*`；null 表示 Enter 就是換行。
 * - [isAsciiOnly]：App 要求要能打英數（`IME_FLAG_FORCE_ASCII`），一開始就給英文鍵盤。
 * - [isPin]：數字密碼。[type] 照樣是 NUMBER（要給數字鍵盤），所以「是不是密碼」要看 [isPassword]。
 * - [id]：分辨兩次連線是不是同一欄的線索，不保證分得出來（見 [InputController]）。
 */
data class FieldInfo(
    val type: ImeInputType,
    val enterAction: Int?,
    val mayLearn: Boolean,
    val isAsciiOnly: Boolean = false,
    val id: Any? = null,
    val isPin: Boolean = false,
) {
    val isPassword: Boolean
        get() = isPin || type == ImeInputType.PASSWORD

    /** 看起來不是同一欄時回 false；同一欄改了 inputType（例如按「顯示密碼」）也算。不比 [enterAction]：同一欄的 Enter 動作會隨內容改變。 */
    fun mayBeSameAs(other: FieldInfo): Boolean =
        type == other.type &&
            mayLearn == other.mayLearn &&
            isAsciiOnly == other.isAsciiOnly &&
            isPin == other.isPin &&
            id == other.id
}

/** [mayLearn] 由呼叫端算好傳進來；這裡不看欄位類型，也不看 `IME_FLAG_NO_PERSONALIZED_LEARNING`。 */
internal fun fieldInfo(inputType: Int, imeOptions: Int, mayLearn: Boolean, id: Any?): FieldInfo =
    FieldInfo(
        type = imeInputType(inputType),
        enterAction = enterAction(imeOptions),
        mayLearn = mayLearn,
        isAsciiOnly = imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII != 0,
        id = listOf(inputType, id),
        isPin =
            inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION) ==
                (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
    )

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
