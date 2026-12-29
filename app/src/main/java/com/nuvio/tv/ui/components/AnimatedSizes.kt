package com.nuvio.tv.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.offset
import kotlin.math.ceil
import kotlin.math.roundToInt

/*
 * The size modifiers for a size that is being animated. They lay out exactly as `width`, `height`,
 * `heightIn(min)`, `fillMaxWidth(fraction)` and `padding(bottom)` do, but read the size while
 * laying out: each frame of the animation measures the element again, and composes nothing.
 */

internal fun Modifier.animatedWidth(width: () -> Dp): Modifier = layout { measurable, constraints ->
    val px = width().roundToPx().coerceAtLeast(0)
    measureIn(measurable, constraints.constrain(Constraints(minWidth = px, maxWidth = px)))
}

internal fun Modifier.animatedHeight(height: () -> Dp): Modifier = layout { measurable, constraints ->
    val px = height().roundToPx().coerceAtLeast(0)
    measureIn(measurable, constraints.constrain(Constraints(minHeight = px, maxHeight = px)))
}

internal fun Modifier.animatedMinHeight(height: () -> Dp): Modifier = layout { measurable, constraints ->
    val px = height().roundToPx().coerceAtLeast(0)
    measureIn(measurable, constraints.constrain(Constraints(minHeight = px)))
}

internal fun Modifier.animatedFillWidth(fraction: () -> Float): Modifier = layout { measurable, constraints ->
    val now = fraction()
    if (!constraints.hasBoundedWidth) {
        measureIn(measurable, constraints)
    } else {
        val px = (constraints.maxWidth * now).roundToInt().coerceIn(constraints.minWidth, constraints.maxWidth)
        measureIn(measurable, constraints.copy(minWidth = px, maxWidth = px))
    }
}

internal fun Modifier.animatedBottomPadding(bottom: () -> Dp): Modifier = layout { measurable, constraints ->
    val px = bottom().roundToPx().coerceAtLeast(0)
    val placeable = measurable.measure(constraints.offset(vertical = -px))
    layout(placeable.width, constraints.constrainHeight(placeable.height + px)) {
        placeable.placeRelative(0, 0)
    }
}

/** `padding(end, top)`. */
internal fun Modifier.animatedEndTopPadding(padding: () -> Dp): Modifier = layout { measurable, constraints ->
    val px = padding().roundToPx().coerceAtLeast(0)
    val placeable = measurable.measure(constraints.offset(horizontal = -px, vertical = -px))
    layout(constraints.constrainWidth(placeable.width + px), constraints.constrainHeight(placeable.height + px)) {
        placeable.placeRelative(0, px)
    }
}

/** `heightIn(max)`. */
internal fun Modifier.animatedMaxHeight(height: () -> Dp): Modifier = layout { measurable, constraints ->
    val px = height().roundToPx().coerceAtLeast(0)
    measureIn(measurable, constraints.constrain(Constraints(maxHeight = px)))
}

/** `size(size)`. */
internal fun Modifier.animatedSize(size: () -> Dp): Modifier = layout { measurable, constraints ->
    val px = size().roundToPx().coerceAtLeast(0)
    measureIn(measurable, constraints.constrain(Constraints(px, px, px, px)))
}

/** `alpha(value)`, read while drawing. Like it, this clips the element while it is see-through. */
internal fun Modifier.animatedAlpha(value: () -> Float): Modifier = graphicsLayer {
    val now = value()
    alpha = now
    clip = now != 1f
}

/**
 * `border(width, brush)` for a rounded shape of [radius], in a width and strength that are being
 * animated: they are read while drawing.
 */
internal fun Modifier.animatedBorder(
    brush: Brush,
    width: () -> Dp,
    alpha: () -> Float,
    radius: DrawScope.() -> Float
): Modifier = drawWithContent {
    drawContent()
    val strength = alpha().coerceIn(0f, 1f)
    if (strength <= 0f || size.minDimension <= 0f) return@drawWithContent
    val stroke = minOf(ceil(width().toPx()), ceil(size.minDimension / 2f))
    val half = stroke / 2f
    drawRoundRect(
        brush = brush,
        topLeft = Offset(half, half),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius((radius() - half).coerceAtLeast(0f)),
        alpha = strength,
        style = Stroke(stroke)
    )
}

private fun MeasureScope.measureIn(measurable: Measurable, constraints: Constraints): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}
