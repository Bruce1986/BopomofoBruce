package com.bopomofobruce.keyboards.emoji

import com.bopomofobruce.common.KeyAction

/**
 * emoji／顏文字鍵的 [KeyAction.Custom] id 格式：前綴＋內容。
 *
 * 不用 [KeyAction.Character]：它只裝得下一個 `Char`，大部分 emoji 是兩個以上的 UTF-16 code unit。也不逐個 emoji 登記 id：
 * 內容直接放在 id 裡，`:ime` 只要處理兩種前綴，之後增刪 emoji 都不必動 `:ime`。
 *
 * `:ime` 收到 `Custom` 時先問 [insertedText]、再問 [targetKeyboardId]，兩者都是 null 才是其他 `Custom`。
 */
object EmojiActions {
    private const val INSERT_TEXT_PREFIX = "insert_text:"
    private const val SHOW_KEYBOARD_PREFIX = "show_keyboard:"

    internal fun insertText(text: String): KeyAction.Custom {
        require(text.isNotEmpty()) { "Inserted text cannot be empty" }
        return KeyAction.Custom(INSERT_TEXT_PREFIX + text)
    }

    internal fun showKeyboard(keyboardId: String): KeyAction.Custom {
        require(keyboardId.isNotEmpty()) { "Target keyboard id cannot be empty" }
        return KeyAction.Custom(SHOW_KEYBOARD_PREFIX + keyboardId)
    }

    /**
     * 這顆鍵要上屏的文字；不是插字鍵時回 null。
     *
     * `:ime` 上屏前要先結清 composing（比照 [KeyAction.Character]：先送 highlight 候選，沒有候選就送原文）。處理鏈對 `Custom` 回
     * `Unhandled` 且保留 composing，直接 `commitText` 的話，emoji 會跑到還沒選完的字前面。
     *
     * 這和 `.com`、AM／PM 不同：那些鍵送的是注音原文。emoji 是接在句子後面的，注音原文夾在句子和 emoji 之間沒有用。
     */
    fun insertedText(action: KeyAction): String? = contentAfter(INSERT_TEXT_PREFIX, action)

    /**
     * 這顆鍵要切去的鍵盤 id（用 [EmojiKeyboards.byId] 查）；不是切頁鍵時回 null。
     *
     * `switch_back` 的來源只在**從別的鍵盤進來時**記：目前頁的 id 用 [EmojiKeyboards.byId] 查得到，就表示只是在這些頁之間切換，不要更新來源，否則
     * 「返回」只會退到上一個 emoji 頁，回不到原本的鍵盤。
     */
    fun targetKeyboardId(action: KeyAction): String? = contentAfter(SHOW_KEYBOARD_PREFIX, action)

    private fun contentAfter(prefix: String, action: KeyAction): String? =
        (action as? KeyAction.Custom)
            ?.id
            ?.takeIf { it.startsWith(prefix) }
            ?.removePrefix(prefix)
            ?.takeIf { it.isNotEmpty() }
}
