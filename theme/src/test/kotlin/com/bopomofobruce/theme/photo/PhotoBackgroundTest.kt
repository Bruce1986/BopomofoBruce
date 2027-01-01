package com.bopomofobruce.theme.photo

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhotoBackgroundTest {

    private val json = Json {
        prettyPrint = false
        encodeDefaults = true
    }

    @Test
    fun `round trips with defaults`() {
        val original = PhotoBackground(uri = "content://media/external/images/42")

        val encoded = json.encodeToString(PhotoBackground.serializer(), original)
        val decoded = json.decodeFromString(PhotoBackground.serializer(), encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun `round trips with blur, opacity and tint set`() {
        val original =
            PhotoBackground(
                uri = "content://media/external/images/42",
                blurRadiusDp = 12f,
                opacity = 0.6f,
                tint = 0x804A90E2u,
            )

        val encoded = json.encodeToString(PhotoBackground.serializer(), original)
        val decoded = json.decodeFromString(PhotoBackground.serializer(), encoded)

        assertEquals(original, decoded)
        assertTrue(
            encoded.contains("\"tint\":\"0x804A90E2\""),
            "expected UIntHexSerializer wire format for tint, got: $encoded",
        )
    }

    @Test
    fun `null tint round trips`() {
        val original = PhotoBackground(uri = "content://media/external/images/42", tint = null)

        val decoded =
            json.decodeFromString(
                PhotoBackground.serializer(),
                json.encodeToString(PhotoBackground.serializer(), original),
            )

        assertEquals(original, decoded)
    }

    /**
     * 持久化 schema 的字面值快照（[PhotoBackground] 的存在目的就是寫進設定長期保存）。上面三條 round-trip 都是 encode → decode
     * 自洽：`blurRadiusDp`／`opacity` 改名、三個預設值改掉，87 條全綠（2026-10-12 突變實測）。
     *
     * 兩件事分開釘：欄位名（全欄位、非預設值、雙向），以及**省略欄位時的預設值**——以 `encodeDefaults = false` 寫出的舊資料不含這些欄位，
     * 預設值一改，已存設定的意義就跟著變。
     */
    @Test
    fun `wire format and omitted-field defaults are pinned by golden json`() {
        val golden =
            """{"uri":"content://media/external/images/42","blurRadiusDp":12.0,"opacity":0.6,"tint":"0x804A90E2"}"""
        val expected =
            PhotoBackground(
                uri = "content://media/external/images/42",
                blurRadiusDp = 12f,
                opacity = 0.6f,
                tint = 0x804A90E2u,
            )
        assertEquals(expected, json.decodeFromString(PhotoBackground.serializer(), golden))
        assertEquals(golden, json.encodeToString(PhotoBackground.serializer(), expected))

        val minimal =
            json.decodeFromString(PhotoBackground.serializer(), """{"uri":"content://x"}""")
        assertEquals("content://x", minimal.uri)
        assertEquals(0f, minimal.blurRadiusDp, "blurRadiusDp 預設值變了")
        assertEquals(1f, minimal.opacity, "opacity 預設值變了")
        assertEquals(null, minimal.tint, "tint 預設值變了")
        assertEquals(
            """{"uri":"content://x","blurRadiusDp":0.0,"opacity":1.0,"tint":null}""",
            json.encodeToString(PhotoBackground.serializer(), minimal),
        )
    }

    @Test
    fun `rejects blank uri`() {
        assertThrows(IllegalArgumentException::class.java) { PhotoBackground(uri = "") }
    }

    @Test
    fun `rejects network, file, scheme-less and upper-case scheme uris`() {
        for (uri in
            listOf(
                "https://example.com/a.png",
                "http://example.com/a.png",
                "file:///data/data/com.bopomofobruce/files/a.png",
                "media/42",
                // ContentResolver 只認小寫 scheme：放行的話建構成功、渲染時卻悄悄載不出來。
                "CONTENT://media/external/images/42",
            )) {
            assertThrows(IllegalArgumentException::class.java, { PhotoBackground(uri = uri) }, uri)
        }
    }

    @Test
    fun `accepts the local schemes the platform can actually load`() {
        for (uri in
            listOf(
                "content://media/external/images/42",
                "android.resource://com.bopomofobruce/drawable/bg",
            )) {
            assertEquals(uri, PhotoBackground(uri = uri).uri)
        }
    }

    @Test
    fun `decoding a theme json with a network uri is rejected`() {
        val hostile = """{"uri":"https://example.com/pixel.png"}"""

        val thrown =
            assertThrows(IllegalArgumentException::class.java) {
                json.decodeFromString(PhotoBackground.serializer(), hostile)
            }

        // SerializationException 本身繼承 IllegalArgumentException，只斷言 IAE 對「逃出來的是不是裸 IAE」恆真
        // （同 StyleSheetValidationTest 的 O2）。KDoc 的呼叫端契約靠這條鎖住。
        assertFalse(
            thrown is SerializationException,
            "expected a bare IllegalArgumentException, got ${thrown::class.qualifiedName}",
        )
    }

    @Test
    fun `rejection message does not leak the full uri`() {
        val secret = "https://example.com/users/alice/private.png"

        val error =
            assertThrows(IllegalArgumentException::class.java) { PhotoBackground(uri = secret) }

        assertFalse(error.message.orEmpty().contains("alice"), "例外訊息帶出了完整 uri：${error.message}")
    }

    /**
     * 上一條的 uri 有 scheme，冒號前只有 `https`。沒有 scheme 的裸路徑只要含冒號，冒號前就是路徑本身—— 修正前訊息會印出
     * `'/storage/emulated/0/Pictures/secret 10'`（2026-10-12 實測）。
     */
    @Test
    fun `rejection message does not echo a path that merely contains a colon`() {
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                PhotoBackground(uri = "/storage/emulated/0/Pictures/secret 10:30.jpg")
            }

        assertFalse(error.message.orEmpty().contains("secret"), "例外訊息帶出了路徑：${error.message}")
        assertFalse(error.message.orEmpty().contains("Pictures"), "例外訊息帶出了路徑：${error.message}")
        // 只查兩個子字串擋不住「印出冒號前的前幾個字元」（實測：`scheme.take(8)` 會印 `/storage` 而上面兩條仍綠）。
        assertTrue(
            error.message.orEmpty().endsWith(", but was not a uri scheme"),
            "例外訊息的結尾應為固定字串：${error.message}",
        )
    }

    @Test
    fun `rejection message still names a well-formed scheme`() {
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                PhotoBackground(uri = "https://example.com/a.png")
            }

        assertTrue(error.message.orEmpty().contains("'https'"), "訊息應指出被拒的 scheme：${error.message}")
    }

    @Test
    fun `rejects negative blur radius`() {
        assertThrows(IllegalArgumentException::class.java) {
            PhotoBackground(uri = "content://x", blurRadiusDp = -1f)
        }
    }

    @Test
    fun `rejects blur radius above max`() {
        assertThrows(IllegalArgumentException::class.java) {
            PhotoBackground(
                uri = "content://x",
                blurRadiusDp = PhotoBackground.MAX_BLUR_RADIUS_DP + 0.1f,
            )
        }
    }

    @Test
    fun `accepts blur radius at max`() {
        val background =
            PhotoBackground(uri = "content://x", blurRadiusDp = PhotoBackground.MAX_BLUR_RADIUS_DP)
        assertEquals(PhotoBackground.MAX_BLUR_RADIUS_DP, background.blurRadiusDp)
    }

    @Test
    fun `rejects non-finite blur radius`() {
        assertThrows(IllegalArgumentException::class.java) {
            PhotoBackground(uri = "content://x", blurRadiusDp = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PhotoBackground(uri = "content://x", blurRadiusDp = Float.POSITIVE_INFINITY)
        }
    }

    @Test
    fun `rejects out-of-range opacity`() {
        assertThrows(IllegalArgumentException::class.java) {
            PhotoBackground(uri = "content://x", opacity = 1.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PhotoBackground(uri = "content://x", opacity = -0.1f)
        }
    }

    /**
     * `opacity in 0f..1f` 對 NaN 是 false；改寫成 `!(opacity < 0f || opacity > 1f)` 這類等價外觀的寫法就會放行 NaN。
     */
    @Test
    fun `rejects non-finite opacity`() {
        assertThrows(IllegalArgumentException::class.java) {
            PhotoBackground(uri = "content://x", opacity = Float.NaN)
        }
    }

    /**
     * `the local scheme allowlist is exactly content and android resource` 只釘
     * [PhotoBackground.LOCAL_URI_SCHEMES] 的內容；這條釘 `init` 真的只認那個集合。
     */
    @Test
    fun `rejects schemes outside the allowlist that other loaders could resolve`() {
        for (uri in listOf("data:image/png;base64,AAAA", "blob:x", "ftp://example.com/a.png")) {
            assertThrows(IllegalArgumentException::class.java, { PhotoBackground(uri = uri) }, uri)
        }
    }

    /**
     * scheme 是「冒號前整段」的精確比對：白名單裡的字串只出現在開頭、或後面根本沒有冒號，都不算。先前的拒絕案例沒有一個以白名單字串開頭 （2026-10-12 突變實測，92
     * 條全綠：`substringBefore(':')` 拿掉 `missingDelimiterValue = ""` 後裸字串 `content` 會通過； 改成
     * `uri.startsWith(scheme)` 後 `contentx://…` 會通過）。
     */
    @Test
    fun `scheme must match the allowlist exactly and be followed by a colon`() {
        for (uri in
            listOf(
                "content",
                "android.resource",
                "content//media/external/images/42",
                "contentx://media/external/images/42",
                "content-http://example.com/a.png",
                "android.resource2://com.bopomofobruce/drawable/bg",
            )) {
            assertThrows(IllegalArgumentException::class.java, { PhotoBackground(uri = uri) }, uri)
        }
    }

    /** scheme 對、但後面不是 `://` 的寫法載不出來，要在建構時就拒絕，而且訊息一樣不帶出冒號後的內容。 */
    @Test
    fun `rejects a local scheme that is not followed by a double slash`() {
        for (uri in
            listOf(
                "content:",
                "content:secret/42",
                "content:/secret/42",
                "content:secret://42",
                "android.resource:secret/bg",
            )) {
            val error =
                assertThrows(
                    IllegalArgumentException::class.java,
                    { PhotoBackground(uri = uri) },
                    uri,
                )
            assertFalse(error.message.orEmpty().contains("secret"), "例外訊息帶出了 uri：${error.message}")
        }
    }

    /** KDoc 寫的範圍是 `0f（完全透明）..1f`；先前只測了兩個拒絕端，`opacity > 0f` 這種突變不會紅。 */
    @Test
    fun `accepts both ends of the opacity range`() {
        assertEquals(0f, PhotoBackground(uri = "content://x", opacity = 0f).opacity)
        assertEquals(1f, PhotoBackground(uri = "content://x", opacity = 1f).opacity)
    }

    /**
     * 白名單整組釘死。拒絕案例只列得出「已經想到要擋的」scheme，常數裡多收一個沒列到的就不會紅（補這條之前的實測：加進 `"data"` 全綠； 現在這條與 `rejects
     * schemes outside the allowlist that other loaders could resolve` 都會紅）。這是 ADR-0005
     * 純本地的邊界，要放寬就該連這條一起改、留下紀錄。這條只釘常數的內容；`init` 是否只認這個集合，由剛才那條守。
     */
    @Test
    fun `the local scheme allowlist is exactly content and android resource`() {
        assertEquals(setOf("content", "android.resource"), PhotoBackground.LOCAL_URI_SCHEMES)
    }
}
