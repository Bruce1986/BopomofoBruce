package com.bopomofobruce.ime.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.KeyboardDef
import com.bopomofobruce.common.KeyboardDimens
import com.bopomofobruce.common.KeyboardTheme
import com.bopomofobruce.ime.ImeUiState
import com.bopomofobruce.ime.KeyboardPage
import com.bopomofobruce.keyboards.Keyboards

/** 整個輸入法畫面：上面一條候選列，下面是鍵盤。候選列一直佔著位置，出現候選時鍵盤才不會跳動。 */
@Composable
fun KeyboardScreen(
    state: ImeUiState,
    theme: KeyboardTheme,
    onKey: (KeyData) -> Unit,
    onRepeat: (KeyData) -> Unit,
    onCandidate: (Int, Candidate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val keyboard = shownKeyboard(state.page.layout(isLandscape), state.hasZhuyin)
    // 系統語言由右到左時也不可以翻轉：鍵位是固定的，注音與候選也是由左到右讀。
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            modifier
                .fillMaxWidth()
                .background(theme.colors.background.toColor())
                .navigationBarsPadding()
        ) {
            CandidateRow(
                input = state.input,
                notice =
                    if (state.isZhuyinUnavailable && state.page == KeyboardPage.ZHUYIN)
                        "注音載入失敗，換個輸入欄再試（檢查儲存空間）"
                    else null,
                theme = theme,
                onCandidate = onCandidate,
            )
            val density = LocalDensity.current
            val navigationBar =
                with(density) { WindowInsets.navigationBars.getBottom(density).toDp().value }
            val keyHeight =
                keyHeightDp(
                    theme.dimens,
                    keyboard.rowCount,
                    configuration.screenHeightDp,
                    navigationBar,
                )
            SoftKeyboard(keyboard, state.isShifted, theme, keyHeight.dp, onKey, onRepeat)
        }
    }
}

/** 不能用注音的欄位不畫「注音」鍵；它在控制列，少一顆時其他鍵會撐滿。 */
internal fun shownKeyboard(keyboard: KeyboardDef, hasZhuyin: Boolean): KeyboardDef {
    if (hasZhuyin) return keyboard
    val toZhuyin = KeyAction.Custom(Keyboards.SWITCH_TO_ZHUYIN_CUSTOM_ID)
    return object : KeyboardDef by keyboard {
        override val rows = keyboard.rows.map { row -> row.filterNot { it.action == toZhuyin } }
    }
}

/** 整個輸入法最多佔螢幕高度的比例；再高就看不到正在打字的欄位。 */
private const val MAX_SCREEN_FRACTION = 0.6f

/** 主題要的鍵高；橫向放不下時縮小，讓鍵盤、候選列與底部導覽列（[navigationBarDp]）合計不超過 [MAX_SCREEN_FRACTION]。 */
internal fun keyHeightDp(
    dimens: KeyboardDimens,
    rowCount: Int,
    screenHeightDp: Int,
    navigationBarDp: Float,
): Float {
    if (rowCount <= 0) return 0f
    // SoftKeyboard 上下各留一個 keyGap，列與列之間是 rowGap。
    val gaps = dimens.rowGapDp * (rowCount - 1) + dimens.keyGapDp * 2
    val available =
        screenHeightDp * MAX_SCREEN_FRACTION - navigationBarDp - dimens.candidateRowHeightDp - gaps
    return minOf(dimens.keyHeightDp, available / rowCount).coerceAtLeast(0f)
}

/** 主題的顏色是 ARGB 的 UInt（見 `KeyboardColors`）。 */
internal fun UInt.toColor(): Color = Color(toInt())
