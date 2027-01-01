package com.bopomofobruce.ime

import com.bopomofobruce.common.ImeInputType.DATE_TIME
import com.bopomofobruce.common.ImeInputType.EMAIL
import com.bopomofobruce.common.ImeInputType.NUMBER
import com.bopomofobruce.common.ImeInputType.PASSWORD
import com.bopomofobruce.common.ImeInputType.PHONE
import com.bopomofobruce.common.ImeInputType.TEXT
import com.bopomofobruce.common.ImeInputType.URL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 輸入值寫死 Android 文件上的數字，不用常數：常數用錯時，兩邊一起錯會看不出來。 */
class FieldInfoTest {
    @Test
    fun `input types`() {
        val expected =
            mapOf(
                0x1 to TEXT,
                0x2C001 to TEXT, // 多行、自動校正
                0x0 to TEXT,
                0x81 to PASSWORD,
                0x91 to PASSWORD,
                0xE1 to PASSWORD,
                0x11 to URL,
                0x21 to EMAIL,
                0xD1 to EMAIL,
                0x80081 to PASSWORD, // 帶旗標（不要建議）也照樣認得
                0x80011 to URL,
                0x80021 to EMAIL,
                0x2 to NUMBER,
                0x3002 to NUMBER, // 小數、正負號
                0x12 to NUMBER, // PIN
                0x3 to PHONE,
                0x4 to DATE_TIME,
                0x24 to DATE_TIME,
            )
        assertEquals(expected, expected.mapValues { imeInputType(it.key) })
    }

    @Test
    fun `everything the controller needs is taken from the field`() {
        val field = fieldInfo(0x81, 0x3 or Int.MIN_VALUE, mayLearn = false, id = "a")
        assertEquals(FieldInfo(PASSWORD, 3, false, isAsciiOnly = true, listOf(0x81, "a")), field)
        assertEquals(false, fieldInfo(0x1, 0x3, mayLearn = true, id = null).isAsciiOnly)
        assertEquals(true, fieldInfo(0x1, 0, mayLearn = true, id = null).mayLearn)
    }

    @Test
    fun `numeric passwords count as passwords too`() {
        val expected =
            mapOf(
                0x81 to true,
                0x91 to true,
                0x12 to true, // PIN
                0x3012 to true, // 帶旗標
                0x2 to false,
                0x1 to false,
                0x11 to false, // 網址：variation 的數字和 PIN 一樣
                0x14 to false, // 日期
            )
        assertEquals(expected, expected.mapValues { fieldInfo(it.key, 0, false, null).isPassword })
    }

    @Test
    fun `fields that cannot be the same`() {
        val field = fieldInfo(0x1, 0x3, mayLearn = true, id = "a")
        assertEquals(true, field.mayBeSameAs(fieldInfo(0x1, 0x6, mayLearn = true, id = "a")))
        for (other in
            listOf(
                fieldInfo(0x1, 0x3, mayLearn = false, id = "a"),
                fieldInfo(0x1, 0x3, mayLearn = true, id = "b"),
                fieldInfo(0x80001, 0x3, mayLearn = true, id = "a"),
                fieldInfo(0x1, 0x3 or Int.MIN_VALUE, mayLearn = true, id = "a"), // 只收英數
                field.copy(isPin = true),
            )) {
            assertEquals(false, field.mayBeSameAs(other), "$other")
        }
    }

    @Test
    fun `enter does the action the field asks for, unless it says enter is a newline`() {
        val expected =
            mapOf(
                0x0 to null, // 沒說
                0x1 to null, // NONE
                0x2 to 2, // GO
                0x3 to 3, // SEARCH
                0x6 to 6, // DONE
                0x3 or 0x2000000 to 3, // 帶其他旗標
                0x3 or 0x40000000 to null, // NO_ENTER_ACTION
            )
        assertEquals(expected, expected.mapValues { enterAction(it.key) })
    }
}
