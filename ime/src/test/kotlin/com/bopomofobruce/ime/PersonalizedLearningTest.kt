package com.bopomofobruce.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class PersonalizedLearningTest {
    private val text = InputType.TYPE_CLASS_TEXT

    /** 值寫死成 Android 文件上的數字，不用常數：常數用錯時，兩邊一起錯會看不出來。 */
    @Test
    fun `fields that may be learned from`() {
        val allowed =
            mapOf(
                "一般文字" to 0x1,
                "句首大寫、自動校正、多行" to 0x2C001,
                "Email" to 0x21,
                "網址" to 0x11,
                "簡訊" to 0x41,
                "人名" to 0x61,
                "網頁文字" to 0xA1,
                "網頁 Email" to 0xD1,
                "數字" to 0x2,
                "小數、正負號" to 0x3002,
                "電話" to 0x3,
                "日期時間" to 0x4,
                "日期" to 0x14,
                "時間" to 0x24,
            )
        assertEquals(allowed.keys, allowed.filterValues { allowsPersonalizedLearning(it, 0) }.keys)
    }

    @Test
    fun `fields that must leave no trace`() {
        val forbidden =
            mapOf(
                "密碼" to 0x81,
                "顯示中的密碼" to 0x91,
                "網頁密碼" to 0xE1,
                "密碼加其他旗標" to 0x2C081,
                "數字密碼" to 0x12,
                "不要建議" to 0x80001,
                "沒有類型" to 0x0,
                "沒有類型但帶旗標" to 0x20000,
                "未知的類型" to 0xF,
                "網頁密碼和網址疊在一起" to 0xF1,
                "未知的數字欄位" to 0x22,
                "未知的電話欄位" to 0x13,
                "未知的日期欄位" to 0x34,
            )
        assertEquals(
            emptySet<String>(),
            forbidden.filterValues { allowsPersonalizedLearning(it, 0) }.keys,
        )
    }

    @Test
    fun `an app can ask not to learn whatever the field is`() {
        for (type in listOf(text, InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE)) {
            assertFalse(allowsPersonalizedLearning(type, 0x1000000))
            assertFalse(allowsPersonalizedLearning(type, 0x1000000 or EditorInfo.IME_ACTION_SEARCH))
        }
        assertEquals(true, allowsPersonalizedLearning(text, EditorInfo.IME_ACTION_SEARCH))
    }

    @Test
    fun `no field means no learning`() {
        assertFalse(null.allowsPersonalizedLearning())
    }
}
