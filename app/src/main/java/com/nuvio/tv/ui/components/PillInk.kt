package com.nuvio.tv.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.roundToInt

/**
 * The words on a button whose colour fades as it gains or loses focus.
 *
 * [ink] is only read while drawing, so the fade repaints these letters and nothing else. A colour
 * passed as a value composes the button again on every frame of the fade, on the two buttons focus
 * moves between, just when the list around them is scrolling. Like the TV Text, the letters are kept as
 * a picture, which stays steady while the button steps up in size.
 */
@Composable
internal fun PillText(
    text: String,
    style: TextStyle,
    ink: () -> Color,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip
) {
    BasicText(
        text = text,
        modifier = modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        style = style,
        overflow = overflow,
        maxLines = maxLines,
        color = remember(ink, alpha) {
            ColorProducer { ink().let { if (alpha == 1f) it else it.copy(alpha = alpha) } }
        }
    )
}

/** The symbol beside [PillText]. [modifier] sets its size. */
@Composable
internal fun PillIcon(
    icon: ImageVector,
    ink: () -> Color,
    modifier: Modifier,
    description: String? = null
) {
    PillIcon(rememberVectorPainter(icon), ink, modifier, description)
}

@Composable
internal fun PillIcon(
    painter: Painter,
    ink: () -> Color,
    modifier: Modifier,
    description: String? = null
) {
    Box(
        modifier
            .drawBehind {
                // Fitted and centred, as an Icon is.
                val natural = painter.intrinsicSize
                val fitted = if (natural.isSpecified && natural.width > 0f && natural.height > 0f) {
                    natural * minOf(size.width / natural.width, size.height / natural.height)
                } else {
                    size
                }
                if (fitted == Size.Zero) return@drawBehind
                translate(
                    ((size.width - fitted.width) / 2f).roundToInt().toFloat(),
                    ((size.height - fitted.height) / 2f).roundToInt().toFloat()
                ) {
                    with(painter) { draw(fitted, colorFilter = ColorFilter.tint(ink())) }
                }
            }
            .then(
                if (description == null) Modifier else Modifier.semantics {
                    contentDescription = description
                    role = Role.Image
                }
            )
    )
}
