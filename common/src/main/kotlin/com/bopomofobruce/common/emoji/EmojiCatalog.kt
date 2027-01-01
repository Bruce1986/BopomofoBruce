package com.bopomofobruce.common.emoji

/**
 * Emoji 的 8 個分類。[id] 會進鍵盤頁 id 與 `Custom` action id，是穩定字串，不要改；[tabEmoji] 是分類頁籤的圖示。
 *
 * 旗幟併進 [SYMBOLS]：Unicode 有 9 個大類，DEVPLAN W2-D 定 8 類。
 */
enum class EmojiCategory(val id: String, val tabEmoji: String) {
    SMILEYS("smileys", "😀"),
    PEOPLE("people", "👋"),
    NATURE("nature", "🐶"),
    FOOD("food", "🍔"),
    ACTIVITIES("activities", "⚽"),
    TRAVEL("travel", "🚗"),
    OBJECTS("objects", "💡"),
    SYMBOLS("symbols", "❤️"),
}

/**
 * 內建 emoji 表。
 *
 * **只收 Emoji 11（2018）以前的字**：minSdk 28（Android 9）的系統字型只到這一版，更新的字在舊機會顯示成方框，而本專案不連網、 也不打算為此內建一份 emoji2
 * 字型。要放寬時，先決定怎麼補字型。
 *
 * 預設以文字樣式顯示的字元（例如 U+2764）後面都帶 U+FE0F，否則有些 App 會畫成單色符號。
 */
object EmojiCatalog {
    fun emojisOf(category: EmojiCategory): List<String> = TABLE[category.ordinal]

    private val TABLE: List<List<String>> = EmojiCategory.entries.map(::entriesOf)

    /** 用列舉完所有分類的 `when`：新增分類卻忘了補內容時，編譯就不會過。 */
    private fun entriesOf(category: EmojiCategory): List<String> =
        when (category) {
            EmojiCategory.SMILEYS ->
                parse(
                    """
                    😀 😃 😄 😁 😆 😅 🤣 😂
                    🙂 🙃 😉 😊 😇 🥰 😍 🤩
                    😘 😗 😚 😙 😋 😛 😜 🤪
                    😝 🤑 🤗 🤭 🤫 🤔 🤐 🤨
                    😐 😑 😶 😏 😒 🙄 😬 🤥
                    😌 😔 😪 🤤 😴 😷 🤒 🤕
                    🤢 🤮 🤧 🥵 🥶 🥴 😵 🤯
                    😎 🥳 🥺 😢 😭 😱 😡 😈
                    """
                )
            EmojiCategory.PEOPLE ->
                parse(
                    """
                    👋 🤚 ✋ 🖖 👌 🤞 🤟 🤘
                    🤙 👈 👉 👆 👇 ☝️ 👍 👎
                    ✊ 👊 🤛 🤜 👏 🙌 👐 🤲
                    🤝 🙏 ✌️ ✍️ 💅 🤳 💪 👂
                    👃 🧠 👀 👅 👄 👶 🧒 👦
                    👧 🧑 👨 👩 🧓 👴 👵 🙅
                    🙆 💁 🙋 🙇 🤦 🤷 👮 👷
                    👸 🤴 🎅 💃 🕺 🚶 🏃 👪
                    """
                )
            EmojiCategory.NATURE ->
                parse(
                    """
                    🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼
                    🐨 🐯 🦁 🐮 🐷 🐸 🐵 🙈
                    🙉 🙊 🐔 🐧 🐦 🐤 🦆 🦉
                    🐺 🐴 🦄 🐝 🦋 🐌 🐞 🐜
                    🐢 🐍 🐙 🦐 🦀 🐠 🐬 🐳
                    🦈 🐘 🐈 🐕 🐾 🌵 🎄 🌲
                    🌴 🌱 🍀 🍁 🌸 🌹 🌻 💐
                    🌙 ⭐ ☀️ ☁️ 🌧️ ❄️ 🌈 🔥
                    """
                )
            EmojiCategory.FOOD ->
                parse(
                    """
                    🍏 🍎 🍐 🍊 🍋 🍌 🍉 🍇
                    🍓 🍈 🍒 🍑 🥭 🍍 🥥 🥝
                    🍅 🍆 🥑 🥦 🥒 🌶️ 🌽 🥕
                    🥔 🍠 🥐 🍞 🧀 🥚 🍳 🥓
                    🥩 🍗 🍖 🌭 🍔 🍟 🍕 🥪
                    🌮 🥗 🍝 🍜 🍲 🍛 🍣 🍱
                    🥟 🍤 🍙 🍚 🍡 🍧 🍨 🍰
                    🎂 🍮 🍭 🍫 🍿 ☕ 🍵 🍺
                    """
                )
            EmojiCategory.ACTIVITIES ->
                parse(
                    """
                    ⚽ 🏀 🏈 ⚾ 🥎 🎾 🏐 🏉
                    🥏 🎱 🏓 🏸 🏒 🏏 🥅 ⛳
                    🏹 🎣 🥊 🥋 🎽 🛹 ⛸️ 🥌
                    🎿 ⛷️ 🏂 🏋️ 🤸 🤺 🤾 🏌️
                    🏇 🧘 🏄 🏊 🧗 🚴 🏆 🥇
                    🥈 🥉 🏅 🎫 🎪 🤹 🎭 🎨
                    🎬 🎤 🎧 🎼 🎹 🥁 🎷 🎺
                    🎸 🎻 🎲 ♟️ 🎯 🎳 🎮 🧩
                    """
                )
            EmojiCategory.TRAVEL ->
                parse(
                    """
                    🚗 🚕 🚙 🚌 🚎 🏎️ 🚓 🚑
                    🚒 🚐 🚚 🚛 🚜 🛴 🚲 🛵
                    🏍️ 🚨 🚡 🚠 🚃 🚞 🚝 🚄
                    🚅 🚈 🚂 🚆 🚇 🚉 ✈️ 🛫
                    🛬 🚀 🛸 🚁 ⛵ 🚤 🛳️ 🚢
                    ⚓ ⛽ 🚧 🚦 🚏 🗺️ 🗿 🗽
                    🗼 🏰 🏯 🏟️ 🎡 🎢 ⛲ 🏖️
                    🏝️ 🌋 ⛰️ 🏕️ 🏠 🏢 🏥 🌃
                    """
                )
            EmojiCategory.OBJECTS ->
                parse(
                    """
                    ⌚ 📱 💻 ⌨️ 🖥️ 🖨️ 🖱️ 💾
                    💿 📷 📹 🎥 📞 ☎️ 📺 📻
                    ⏰ ⌛ 🔋 🔌 💡 🔦 🕯️ 🧯
                    💸 💵 💰 💳 💎 🔧 🔨 🔩
                    ⚙️ 🧲 💣 🔪 🛡️ 🔮 💊 💉
                    🌡️ 🧹 🚽 🚿 🛁 🔑 🚪 🛏️
                    🧸 🎁 🎈 🎉 ✉️ 📦 📜 📅
                    📌 📎 ✂️ 📝 🔍 🔒 📚 👓
                    """
                )
            EmojiCategory.SYMBOLS ->
                parse(
                    """
                    ❤️ 🧡 💛 💚 💙 💜 🖤 💔
                    💕 💞 💓 💗 💖 💘 💝 💯
                    💢 💥 💫 💦 💨 💤 💬 💭
                    ✅ ❌ ⭕ 🚫 ❗ ❓ ‼️ ⁉️
                    ⚠️ ♻️ 🔴 🔵 ⚪ ⚫ 🔺 🔻
                    ⬆️ ⬇️ ⬅️ ➡️ 🔄 ▶️ ⏸️ ⏹️
                    🎵 🎶 ➕ ➖ ➗ ✖️ ™️ 🆗
                    🇹🇼 🇯🇵 🇰🇷 🇺🇸 🇬🇧 🏁 🚩 🏳️
                    """
                )
        }

    private fun parse(table: String): List<String> =
        table.split(Regex("\\s+")).filter { it.isNotEmpty() }
}
