package com.bopomofobruce.app

import com.bopomofobruce.common.KeyboardColors
import com.bopomofobruce.common.KeyboardDimens
import com.bopomofobruce.common.KeyboardTheme

/** `:theme`（#9）接上之前的預設外觀。 */
internal object DefaultKeyboardTheme : KeyboardTheme {
    override val id = "default-dark"

    override val colors =
        KeyboardColors(
            background = 0xFF1B1B1Fu,
            keyFill = 0xFF35363Au,
            keyText = 0xFFF2F2F2u,
            keyAccent = 0xFF3D6FB4u,
            candidateText = 0xFFF2F2F2u,
            candidateHighlight = 0xFF3D6FB4u,
        )

    override val dimens =
        KeyboardDimens(keyHeightDp = 48f, rowGapDp = 5f, keyGapDp = 4f, candidateRowHeightDp = 44f)
}
