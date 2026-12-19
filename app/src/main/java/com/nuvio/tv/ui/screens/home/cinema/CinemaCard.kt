package com.nuvio.tv.ui.screens.home.cinema

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.ui.components.FocusMarqueeText
import com.nuvio.tv.ui.theme.CinemaTokens

/**
 * Title and subtitle that only show under the focused card. The space is always reserved, so a row
 * never changes height, and the text is only composed while it can be seen.
 */
@Composable
internal fun CinemaCaption(
    title: String,
    subtitle: String?,
    focused: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = CinemaTokens.CaptionHeight
) {
    val reveal = remember { Animatable(0f) }
    var present by remember { mutableStateOf(focused) }
    LaunchedEffect(focused) {
        if (focused) present = true
        reveal.animateTo(if (focused) 1f else 0f, tween(180, easing = FastOutSlowInEasing))
        if (!focused) present = false
    }
    Box(modifier.fillMaxWidth().height(height)) {
        if (present || focused) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // Clears the part of the lifted card that grows over this space.
                    .padding(top = 11.dp)
                    .graphicsLayer {
                        alpha = reveal.value
                        translationY = (1f - reveal.value) * 6.dp.toPx()
                    }
            ) {
                FocusMarqueeText(
                    text = listOfNotNull(title, subtitle?.takeIf { it.isNotBlank() }).joinToString("  ·  "),
                    focused = focused,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = CinemaTokens.TextPrimary
                )
            }
        }
    }
}
