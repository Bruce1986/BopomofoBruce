package com.bopomofobruce.ime.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.KeyboardTheme
import com.bopomofobruce.ime.ImeUiState
import com.bopomofobruce.ime.KeyboardPage

/** 整個輸入法畫面：上面一條候選列，下面是鍵盤。候選列一直佔著位置，出現候選時鍵盤才不會跳動。 */
@Composable
fun KeyboardScreen(
    state: ImeUiState,
    theme: KeyboardTheme,
    onKey: (KeyData) -> Unit,
    onCandidate: (Int, Candidate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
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
                    "注音引擎載入失敗，請重新安裝 App"
                else null,
            theme = theme,
            onCandidate = onCandidate,
        )
        SoftKeyboard(state.page.layout(isLandscape), state.isShifted, theme, onKey)
    }
}

/** 主題的顏色是 ARGB 的 UInt（見 `KeyboardColors`）。 */
internal fun UInt.toColor(): Color = Color(toInt())
