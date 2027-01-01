package com.bopomofobruce.ime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.PressGestureScope
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.bopomofobruce.common.KeyAction
import com.bopomofobruce.common.KeyData
import com.bopomofobruce.common.KeyboardDef
import com.bopomofobruce.common.KeyboardTheme
import com.bopomofobruce.keyboards.emoji.EmojiKeyboards
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_INTERVAL_MS = 50L

// 圓角與字級暫時寫死；W2 前置 §3 裁決放進 KeyboardTheme，等 #9 合併後改讀主題。
private val KEY_SHAPE = RoundedCornerShape(6.dp)
private const val LABEL_SP = 20f
private const val HINT_SP = 11f

/** 字級是 [LABEL_SP] 時，按鍵至少要這麼高才不會切到字；更矮就等比縮小。 */
private const val FULL_LABEL_KEY_HEIGHT_DP = 40f

@Composable
internal fun SoftKeyboard(
    keyboard: KeyboardDef,
    isShifted: Boolean,
    theme: KeyboardTheme,
    keyHeight: Dp,
    onKey: (KeyData) -> Unit,
    onRepeat: (KeyData) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(theme.dimens.keyGapDp.dp),
        Arrangement.spacedBy(theme.dimens.rowGapDp.dp),
    ) {
        val gaps = sideGaps(keyboard.rows)
        val textScale = (keyHeight.value / FULL_LABEL_KEY_HEIGHT_DP).coerceAtMost(1f)
        keyboard.rows.forEachIndexed { rowIndex, row ->
            Row(
                Modifier.fillMaxWidth().height(keyHeight),
                Arrangement.spacedBy(theme.dimens.keyGapDp.dp),
            ) {
                val gap = gaps[rowIndex]
                if (gap > 0f) Spacer(Modifier.weight(gap))
                row.forEachIndexed { index, data ->
                    // 換頁後同一個位置是別的鍵，按住的狀態不可以留下來。
                    key(keyboard.id, index) {
                        Key(
                            data,
                            isShifted,
                            EmojiKeyboards.isTabOf(data, keyboard.id),
                            theme,
                            textScale,
                            onKey,
                            onRepeat,
                            Modifier.weight(data.weight),
                        )
                    }
                }
                if (gap > 0f) Spacer(Modifier.weight(gap))
            }
        }
    }
}

/**
 * 每一列左右各要留多少空白（單位同 `KeyData.weight`），讓各列的鍵一樣寬、短的列置中。
 *
 * 有 Enter 的那一列是控制列，寬度本來就和別列不同，一律撐滿。
 */
internal fun sideGaps(rows: List<List<KeyData>>): List<Float> {
    fun isControl(row: List<KeyData>) = row.any { it.action == KeyAction.Enter }
    fun width(row: List<KeyData>) = row.map { it.weight }.sum()
    val widest = rows.filterNot(::isControl).maxOfOrNull(::width) ?: 0f
    return rows.map { if (isControl(it)) 0f else (widest - width(it)) / 2 }
}

/** 按鍵上顯示的字；Shift 按下時字母變大寫。 */
internal fun shownLabel(key: KeyData, isShifted: Boolean): String =
    if (isShifted && key.action is KeyAction.Character) key.label.uppercase() else key.label

/** 大小 [content] 的字要縮到幾倍，才放得進 [available]；放得下就不縮。 */
internal fun fitScale(content: Int, available: Int): Float =
    if (content <= available) 1f else available.toFloat() / content

/** 字太大時等比縮小到放得下。依實際量到的大小，不看字數：窄螢幕、系統字級調大時，兩三個字也可能放不下。 */
private fun Modifier.shrinkToFit(): Modifier = layout { measurable, constraints ->
    // 不限寬度量：限了寬度，放不下的字會換到第二行，然後整個不見。
    val content = measurable.measure(Constraints())
    val scale =
        minOf(
            fitScale(content.width, constraints.maxWidth),
            fitScale(content.height, constraints.maxHeight),
        )
    layout((content.width * scale).toInt(), (content.height * scale).toInt()) {
        content.placeWithLayer(0, 0) {
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0f, 0f)
        }
    }
}

/** 給螢幕閱讀器念的名字；圖形符號念出來沒有意義。 */
internal fun spokenLabel(key: KeyData, isShifted: Boolean): String =
    when (key.action) {
        KeyAction.Backspace -> "退格"
        KeyAction.Enter -> "Enter"
        KeyAction.Shift -> if (isShifted) "大寫，已開啟" else "大寫"
        else -> EmojiKeyboards.tabName(key) ?: shownLabel(key, isShifted)
    }

/** 長按時送出的鍵；處理鏈只看 `action`，所以要包成新的 [KeyData]。 */
internal fun longPressed(key: KeyData): KeyData? =
    key.longPress?.let { KeyData(it.label, it.action) }

@Composable
private fun Key(
    data: KeyData,
    isShifted: Boolean,
    isCurrentTab: Boolean,
    theme: KeyboardTheme,
    textScale: Float,
    onKey: (KeyData) -> Unit,
    onRepeat: (KeyData) -> Unit,
    modifier: Modifier,
) {
    val currentOnKey by rememberUpdatedState(onKey)
    val currentOnRepeat by rememberUpdatedState(onRepeat)
    // 第一次組合時就找得到：`ComposeView` 要等接上視窗（onAttachedToWindow）才開始組合。
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    var isPressed by remember { mutableStateOf(false) }
    val isAccented = isPressed || isCurrentTab || (isShifted && data.action == KeyAction.Shift)
    val longPress = longPressed(data)
    val spoken = spokenLabel(data, isShifted)
    val textColor = theme.colors.keyText.toColor()

    Box(
        modifier
            .fillMaxSize()
            .clip(KEY_SHAPE)
            .background(
                (if (isAccented) theme.colors.keyAccent else theme.colors.keyFill).toColor()
            )
            .pointerInput(data) {
                suspend fun PressGestureScope.whilePressed(action: suspend () -> Unit) {
                    isPressed = true
                    try {
                        action()
                    } finally {
                        isPressed = false
                    }
                }
                if (data.action == KeyAction.Backspace) {
                    detectTapGestures(
                        onPress = {
                            whilePressed {
                                coroutineScope {
                                    currentOnKey(data)
                                    val repeat = launch {
                                        delay(REPEAT_DELAY_MS)
                                        // 鍵盤收起時不一定收得到「手指離開」，不檢查會一直刪下去。
                                        // 拿不到 lifecycle 時也不連刪：寧可少刪，不要停不下來。
                                        while (lifecycle?.currentState == Lifecycle.State.RESUMED) {
                                            currentOnRepeat(data)
                                            delay(REPEAT_INTERVAL_MS)
                                        }
                                    }
                                    tryAwaitRelease()
                                    repeat.cancel()
                                }
                            }
                        }
                    )
                } else {
                    detectTapGestures(
                        onPress = { whilePressed { tryAwaitRelease() } },
                        onLongPress = longPress?.let { key -> { _ -> currentOnKey(key) } },
                        onTap = { currentOnKey(data) },
                    )
                }
            }
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = spoken
                if (isCurrentTab) selected = true
                onClick {
                    currentOnKey(data)
                    true
                }
                if (longPress != null) {
                    onLongClick(longPress.label) {
                        currentOnKey(longPress)
                        true
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            shownLabel(data, isShifted),
            Modifier.padding(horizontal = 1.dp).shrinkToFit(),
            style = TextStyle(textColor, (LABEL_SP * textScale).sp),
            maxLines = 1,
        )
        if (longPress != null) {
            // 常駐顯示：有些字只有長按打得出來，不畫出來使用者不會知道（見 Keyboards 的 KDoc）。
            BasicText(
                longPress.label,
                Modifier.align(Alignment.TopEnd).padding(horizontal = 3.dp),
                style = TextStyle(textColor.copy(alpha = 0.7f), (HINT_SP * textScale).sp),
                maxLines = 1,
            )
        }
    }
}
