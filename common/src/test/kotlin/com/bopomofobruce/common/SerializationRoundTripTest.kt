package com.bopomofobruce.common

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * 對所有 @Serializable 的 contract type 做 serialize → string → deserialize → assertEquals。
 *
 * 目的：W0-2 訂下來的 wire format 之後不能無聲打破。任何 serial name 改動會在這層先炸。
 */
class SerializationRoundTripTest {

    private val json = Json {
        prettyPrint = false
        encodeDefaults = true
    }

    @Test
    fun `Candidate syllableCount is optional in JSON and must be positive`() {
        val old = """{"text":"你","score":0.5,"source":"primary"}"""
        assertEquals(null, json.decodeFromString(Candidate.serializer(), old).syllableCount)
        val partial = Candidate("你", 0.5f, CandidateSource.PRIMARY, syllableCount = 1)
        val encoded = json.encodeToString(Candidate.serializer(), partial)
        assertTrue("\"syllableCount\":1" in encoded.replace(" ", ""), encoded)
        assertEquals(partial, json.decodeFromString(Candidate.serializer(), encoded))
        assertThrows(IllegalArgumentException::class.java) { partial.copy(syllableCount = 0) }
    }

    @Test
    fun `Candidate round trips`() {
        val original = Candidate(text = "你", score = 0.95f, source = CandidateSource.PRIMARY)

        val encoded = json.encodeToString(Candidate.serializer(), original)
        val decoded = json.decodeFromString(Candidate.serializer(), encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun `KeyData with simple action round trips`() {
        val original =
            KeyData(label = "ㄅ", action = KeyAction.Zhuyin("ㄅ"), weight = 1f, longPress = null)

        val encoded = json.encodeToString(KeyData.serializer(), original)
        val decoded = json.decodeFromString(KeyData.serializer(), encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun `KeyData with long-press round trips`() {
        val original =
            KeyData(
                label = " ",
                action = KeyAction.Space,
                weight = 5f,
                longPress = LongPressData(label = "符號", action = KeyAction.SymbolToggle),
            )

        val encoded = json.encodeToString(KeyData.serializer(), original)
        val decoded = json.decodeFromString(KeyData.serializer(), encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun `KeyAction polymorphic encoding uses stable SerialName discriminator`() {
        val actions: List<KeyAction> =
            listOf(
                KeyAction.Character('a'),
                KeyAction.Zhuyin("ㄋ"),
                KeyAction.Backspace,
                KeyAction.Space,
                KeyAction.Enter,
                KeyAction.Shift,
                KeyAction.SymbolToggle,
                KeyAction.LanguageToggle,
                KeyAction.Custom("paste"),
            )

        for (action in actions) {
            val encoded = json.encodeToString(KeyAction.serializer(), action)
            val decoded = json.decodeFromString(KeyAction.serializer(), encoded)
            assertEquals(action, decoded, "round-trip failed for $action (json=$encoded)")
        }
    }

    @Test
    fun `KeyAction SerialName discriminator strings are the contracted stable ids`() {
        // 釘住 wire format：之後任何人改 @SerialName 都會在這裡炸。
        val expectedDiscriminators =
            mapOf(
                KeyAction.Character('x') to "character",
                KeyAction.Zhuyin("ㄋ") to "zhuyin",
                KeyAction.Backspace to "backspace",
                KeyAction.Space to "space",
                KeyAction.Enter to "enter",
                KeyAction.Shift to "shift",
                KeyAction.SymbolToggle to "symbol_toggle",
                KeyAction.LanguageToggle to "language_toggle",
                KeyAction.Custom("foo") to "custom",
            )

        for ((action, expected) in expectedDiscriminators) {
            val encoded = json.encodeToString(KeyAction.serializer(), action)
            assertTrue(
                encoded.contains("\"type\":\"$expected\""),
                "expected discriminator '$expected' in json=$encoded",
            )
        }
    }

    @Test
    fun `KeyboardColors and KeyboardDimens round trip`() {
        val colors =
            KeyboardColors(
                background = 0xFF1E1E1Eu,
                keyFill = 0xFF2E2E2Eu,
                keyText = 0xFFEAEAEAu,
                keyAccent = 0xFF4A90E2u,
                candidateText = 0xFFEAEAEAu,
                candidateHighlight = 0xFF4A90E2u,
            )
        val dimens =
            KeyboardDimens(
                keyHeightDp = 48f,
                rowGapDp = 4f,
                keyGapDp = 4f,
                candidateRowHeightDp = 40f,
            )

        val colorsRt =
            json.decodeFromString(
                KeyboardColors.serializer(),
                json.encodeToString(KeyboardColors.serializer(), colors),
            )
        val dimensRt =
            json.decodeFromString(
                KeyboardDimens.serializer(),
                json.encodeToString(KeyboardDimens.serializer(), dimens),
            )

        assertEquals(colors, colorsRt)
        assertEquals(dimens, dimensRt)
    }

    @Test
    fun `KeyboardColors deserializes 6-digit hex as opaque ARGB`() {
        // 6-digit hex（無 alpha）應被解成完全不透明：自動補 FF 高位。
        // 同時驗證三種寫法（#prefix / 0x prefix / 無 prefix）都接受。
        val jsonStr =
            """
            {
                "background": "#1E1E1E",
                "keyFill": "0x2E2E2E",
                "keyText": "EAEAEA",
                "keyAccent": "4A90E2",
                "candidateText": "EAEAEA",
                "candidateHighlight": "4A90E2"
            }
        """
                .trimIndent()
        val colors = json.decodeFromString(KeyboardColors.serializer(), jsonStr)
        assertEquals(0xFF1E1E1Eu, colors.background)
        assertEquals(0xFF2E2E2Eu, colors.keyFill)
        assertEquals(0xFFEAEAEAu, colors.keyText)
        assertEquals(0xFF4A90E2u, colors.keyAccent)
    }

    @Test
    fun `KeyboardColors rejects hex string with wrong digit count`() {
        // UIntHexSerializer 只接受 6-digit(RGB) 或 8-digit(ARGB)；其餘長度應該
        // 丟 SerializationException，而不是靜默截斷/補值或丟出錯誤型別的例外。
        val badLengths = listOf("1E1E1", "1E1E1E1", "", "1E1E1E1E1")
        for (bad in badLengths) {
            val jsonStr =
                """
                {
                    "background": "$bad",
                    "keyFill": "FF000000",
                    "keyText": "FF000000",
                    "keyAccent": "FF000000",
                    "candidateText": "FF000000",
                    "candidateHighlight": "FF000000"
                }
            """
                    .trimIndent()
            val e =
                assertThrows<SerializationException>("bad=\"$bad\"") {
                    json.decodeFromString(KeyboardColors.serializer(), jsonStr)
                }
            // 確認是長度檢查丟的，而不是缺欄位等其他 SerializationException。
            assertTrue(
                e.message?.contains("Hex value must be") == true,
                "bad=\"$bad\": ${e.message}",
            )
        }
    }

    @Test
    fun `KeyboardColors rejects non-hex characters`() {
        val jsonStr =
            """
            {
                "background": "GGGGGG",
                "keyFill": "FF000000",
                "keyText": "FF000000",
                "keyAccent": "FF000000",
                "candidateText": "FF000000",
                "candidateHighlight": "FF000000"
            }
        """
                .trimIndent()
        val e =
            assertThrows<SerializationException> {
                json.decodeFromString(KeyboardColors.serializer(), jsonStr)
            }
        assertTrue(e.message?.contains("Invalid hex format") == true, e.message)
    }

    @Test
    fun `CandidateSource enum round trips for every value`() {
        for (source in CandidateSource.entries) {
            val candidate = Candidate("x", 0.5f, source)
            val rt =
                json.decodeFromString(
                    Candidate.serializer(),
                    json.encodeToString(Candidate.serializer(), candidate),
                )
            assertEquals(source, rt.source)
        }
    }
}
