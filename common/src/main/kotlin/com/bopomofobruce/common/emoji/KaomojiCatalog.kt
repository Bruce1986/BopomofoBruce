package com.bopomofobruce.common.emoji

/** 顏文字的 5 個分類（DEVPLAN W2-D）。[id] 是穩定字串，不要改；[tabLabel] 是分類頁籤的文字。 */
enum class KaomojiCategory(val id: String, val tabLabel: String) {
    LAUGH("laugh", "笑"),
    SWEAT("sweat", "汗"),
    SURPRISE("surprise", "驚"),
    SAD("sad", "悲"),
    ANGRY("angry", "不悅"),
}

/** 內建顏文字表。顏文字本身可能含空格，所以逐條列，不像 [EmojiCatalog] 用空白切。 */
object KaomojiCatalog {
    fun kaomojisOf(category: KaomojiCategory): List<String> = TABLE[category.ordinal]

    private val TABLE: List<List<String>> = KaomojiCategory.entries.map(::entriesOf)

    /** 用列舉完所有分類的 `when`：新增分類卻忘了補內容時，編譯就不會過。 */
    private fun entriesOf(category: KaomojiCategory): List<String> =
        when (category) {
            KaomojiCategory.LAUGH ->
                listOf(
                    "(^_^)",
                    "(^o^)",
                    "(≧▽≦)",
                    "(*^▽^*)",
                    "(´▽`)",
                    "(・∀・)",
                    "(￣▽￣)",
                    "(≧ω≦)",
                    "(=^・^=)",
                    "ヽ(^o^)ノ",
                    "(｡･ω･｡)",
                    "(o^▽^o)",
                )
            KaomojiCategory.SWEAT ->
                listOf(
                    "(^_^;)",
                    "(-_-;)",
                    "(・_・;)",
                    "(；´∀`)",
                    "(´-ω-`)",
                    "(￣▽￣;)",
                    "(；一_一)",
                    "(~_~;)",
                    "(・・;)",
                    "(；^ω^)",
                    "(´Д`)",
                    "(>_<)",
                )
            KaomojiCategory.SURPRISE ->
                listOf(
                    "(°o°)",
                    "(⊙_⊙)",
                    "Σ(°Д°)",
                    "(ﾟДﾟ)",
                    "(O_O)",
                    "(o_O)",
                    "w(°o°)w",
                    "Σ(￣□￣)",
                    "(@_@)",
                    "(?_?)",
                    "(・o・)",
                    "!(°△°)!",
                )
            KaomojiCategory.SAD ->
                listOf(
                    "(T_T)",
                    "(;_;)",
                    "(QAQ)",
                    "(TдT)",
                    "(´;ω;`)",
                    "(ToT)",
                    "(>﹏<)",
                    "(╥_╥)",
                    "(´・ω・`)",
                    "orz",
                    "(｡•́︿•̀｡)",
                    "(つ﹏⊂)",
                )
            KaomojiCategory.ANGRY ->
                listOf(
                    "(-_-)",
                    "(¬_¬)",
                    "(`Д´)",
                    "(｀へ´)",
                    "(￣ヘ￣)",
                    "(╬°Д°)",
                    "(#`Д´)",
                    "(-_-#)",
                    "(눈_눈)",
                    "(＃￣ω￣)",
                    "(╯°□°)╯",
                    "(╯°□°)╯︵ ┻━┻",
                )
        }
}
