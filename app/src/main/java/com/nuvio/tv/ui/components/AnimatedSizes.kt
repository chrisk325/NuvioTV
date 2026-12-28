package com.nuvio.tv.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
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

private fun MeasureScope.measureIn(measurable: Measurable, constraints: Constraints): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}
