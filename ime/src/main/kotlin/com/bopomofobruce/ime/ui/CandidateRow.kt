package com.bopomofobruce.ime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bopomofobruce.common.Candidate
import com.bopomofobruce.common.InputState
import com.bopomofobruce.common.KeyboardTheme

/** 左邊是打到一半的注音，右邊是可以橫向捲動的候選。有 [notice] 時改顯示它。 */
@Composable
internal fun CandidateRow(
    input: InputState,
    notice: String?,
    theme: KeyboardTheme,
    onCandidate: (Int, Candidate) -> Unit,
) {
    val textColor = theme.colors.candidateText.toColor()
    Row(
        Modifier.fillMaxWidth().height(theme.dimens.candidateRowHeightDp.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val labelStyle = TextStyle(textColor, 14.sp)
        if (notice != null) {
            BasicText(
                notice,
                Modifier.widthIn(max = 480.dp).padding(horizontal = 8.dp),
                style = labelStyle,
                overflow = TextOverflow.Ellipsis,
                maxLines = 2,
            )
        } else if (input.composing.isNotEmpty()) {
            // 注音太長時留尾端、裁掉開頭：使用者要看的是剛打的那幾個。Ellipsis 只會從尾端省略，不能用。
            BasicText(
                input.composing,
                Modifier.widthIn(max = 120.dp)
                    .padding(horizontal = 8.dp)
                    .clipToBounds()
                    .wrapContentWidth(Alignment.End, unbounded = true),
                style = labelStyle,
                maxLines = 1,
            )
        }
        val scroll = rememberLazyListState()
        LaunchedEffect(input.candidates, input.cursorIndex) {
            // 不必檢查範圍：InputState 建構時就保證 cursorIndex 在候選範圍內，沒有候選時是 0。
            scroll.scrollToItem(input.cursorIndex)
        }
        LazyRow(Modifier.weight(1f).fillMaxHeight(), scroll) {
            itemsIndexed(input.candidates) { index, candidate ->
                val isHighlighted = index == input.cursorIndex
                // 手指按著時這一格換成別的候選，就取消這次點按，不要送出沒點的字。
                // 不能改用 itemsIndexed 的 key：它要能存進 Bundle，Candidate 不行。
                key(candidate) {
                    Box(
                        Modifier.fillMaxHeight()
                            .background(
                                if (isHighlighted) theme.colors.candidateHighlight.toColor()
                                else theme.colors.background.toColor()
                            )
                            .clickable(role = Role.Button) { onCandidate(index, candidate) }
                            .widthIn(min = 48.dp)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(candidate.text, style = TextStyle(textColor, 20.sp), maxLines = 1)
                    }
                }
            }
        }
    }
}
