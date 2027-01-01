package com.nuvio.tv.ui.screens.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text

private val HintFill = Color(0xE6101114)
private val HintEdge = Color.White.copy(alpha = 0.12f)

/**
 * A player button with a small pill under it naming the button while it has focus. The pill
 * takes no room of its own, so the buttons keep their spacing and nothing around them moves.
 */
@Composable
internal fun WithPlayerButtonHint(
    label: String,
    focused: Boolean,
    gap: Dp = 8.dp,
    button: @Composable () -> Unit
) {
    Box(contentAlignment = Alignment.Center) {
        button()
        PlayerButtonHint(label, focused, gap, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun PlayerButtonHint(label: String, visible: Boolean, gap: Dp, modifier: Modifier) {
    val shown by animateFloatAsState(
        if (visible) 1f else 0f,
        tween(if (visible) 160 else 110),
        label = "playerButtonHint"
    )
    val gone by remember { derivedStateOf { shown <= 0f } }
    if (gone || label.isBlank()) return
    Box(
        modifier
            // Measured at its own size and placed centred below the button, reporting no size.
            .layout { measurable, _ ->
                val pill = measurable.measure(Constraints())
                layout(0, 0) { pill.place(-pill.width / 2, gap.roundToPx()) }
            }
            .graphicsLayer {
                alpha = shown
                translationY = (1f - shown) * -4.dp.toPx()
            }
            .clip(CircleShape)
            .background(HintFill)
            .border(0.75.dp, HintEdge, CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip
        )
    }
}
