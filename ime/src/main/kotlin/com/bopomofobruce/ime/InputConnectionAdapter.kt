package com.bopomofobruce.ime

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection

/**
 * [connection] 是 null（欄位沒有連線）或已經失效時，操作沒有作用；Android 不會為此拋例外。
 *
 * 連線在建立時就固定下來，不要每次去問 `currentInputConnection`：那時可能已經換了欄位。
 */
internal class InputConnectionAdapter(private val connection: InputConnection?) : FieldConnection {
    override fun commitText(text: String) {
        connection?.commitText(text, 1)
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
        connection?.deleteSurroundingText(beforeLength, afterLength)
    }

    override fun sendKey(keyCode: Int) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            connection?.sendKeyEvent(
                KeyEvent(
                    time,
                    time,
                    action,
                    keyCode,
                    0,
                    0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD,
                    0,
                    KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                    InputDevice.SOURCE_KEYBOARD,
                )
            )
        }
    }

    override fun performEnterAction(action: Int) {
        connection?.performEditorAction(action)
    }
}
