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

/**
 * [animatedHeight] for content that is laid out from the bottom. That is laid out once, in the [settled]
 * height the animation ends at, and then only moves along with the bottom edge.
 */
internal fun Modifier.animatedHeightFromBottom(
    settled: Dp,
    height: () -> Dp
): Modifier = layout { measurable, constraints ->
    val shown = constraints.constrainHeight(height().roundToPx().coerceAtLeast(0))
    val full = constraints.constrainHeight(settled.roundToPx().coerceAtLeast(0))
    val placeable = measurable.measure(constraints.copy(minHeight = full, maxHeight = full))
    layout(placeable.width, shown) { placeable.placeRelative(0, shown - placeable.height) }
}

/**
 * Takes up [scale] times the room of the element and draws it that much larger. For text whose size is
 * being animated: its lines are laid out once, and not anew for every size on the way.
 */
internal fun Modifier.animatedScale(scale: () -> Float): Modifier = layout { measurable, constraints ->
    val now = scale()
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    val width = constraints.constrainWidth((placeable.width * now).roundToInt())
    val height = constraints.constrainHeight((placeable.height * now).roundToInt())
    layout(width, height) {
        val x = (width - placeable.width) / 2
        val y = (height - placeable.height) / 2
        if (now == 1f) {
            placeable.placeRelative(x, y)
        } else {
            placeable.placeRelativeWithLayer(x, y) {
                scaleX = now
                scaleY = now
            }
        }
    }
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
    drawRoundBorder(brush, width(), alpha().coerceIn(0f, 1f), radius())
}

/** [animatedBorder] in a [brush] that is being animated too. */
internal fun Modifier.animatedOutline(
    width: () -> Dp,
    brush: () -> Brush,
    radius: DrawScope.() -> Float
): Modifier = drawWithContent {
    drawContent()
    drawRoundBorder(brush(), width(), 1f, radius())
}

private fun DrawScope.drawRoundBorder(brush: Brush, width: Dp, alpha: Float, radius: Float) {
    if (alpha <= 0f || size.minDimension <= 0f) return
    val stroke = minOf(ceil(width.toPx()), ceil(size.minDimension / 2f))
    val half = stroke / 2f
    drawRoundRect(
        brush = brush,
        topLeft = Offset(half, half),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius((radius - half).coerceAtLeast(0f)),
        alpha = alpha,
        style = Stroke(stroke)
    )
}

private fun MeasureScope.measureIn(measurable: Measurable, constraints: Constraints): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}
