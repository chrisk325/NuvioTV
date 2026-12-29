package com.nuvio.tv.ui.components

import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.LocalView
import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSimple
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.theme.LocalCinemaStyle

/*
 * The Cinema focus border: a white border on the element that has focus, and only on it.
 *
 * Each element draws its own border in its own draw pass, inside its own focus scale. The border
 * therefore moves, scales and scrolls in the same frame as the element, and goes the moment focus
 * leaves. Its shape is the element's own shape: the border is the band just inside that outline.
 *
 * Who draws it:
 * - Cinema cards (CinemaCardBorderNode, inside the card's clip) and LightweightCard.
 * - The tv-material wrappers in `ui.components.tv` (Card, Button, IconButton, Surface, FilterChip).
 * - Hand-built focusables, marked with [cinemaFocusShape].
 * - A selection drawn inside one focusable (the home hero's buttons): [cinemaVirtualFocus].
 * - A container while focus is inside it (a text field's box): [cinemaFocusWithin].
 */

internal val CinemaFocusBorderWidth = 2.dp

/**
 * Draws the focus border just inside [shape] laid out at [size]. [scale] is a scale the caller has
 * already applied to the canvas, so the border keeps the same width on screen.
 */
internal fun DrawScope.drawCinemaFocusBorder(shape: Shape, size: Size = this.size, scale: Float = 1f) {
    if (size.width <= 0f || size.height <= 0f) return
    val width = CinemaFocusBorderWidth.toPx() / scale.coerceAtLeast(0.01f)
    val outline = shape.createOutline(size, layoutDirection, this)
    if (outline is Outline.Rounded) {
        val rect = outline.roundRect
        val radius = rect.topLeftCornerRadius
        // The same band as below for the usual shape, as one stroke along its middle: no paths and
        // no clip, on the element that is being animated.
        if (rect.isSimple && radius.x == radius.y && radius.x >= width) {
            drawRoundRect(
                Color.White,
                topLeft = Offset(rect.left + width / 2f, rect.top + width / 2f),
                size = Size(rect.width - width, rect.height - width),
                cornerRadius = CornerRadius(radius.x - width / 2f),
                style = Stroke(width)
            )
            return
        }
    }
    val path = Path()
    when (outline) {
        is Outline.Rectangle -> path.addRect(outline.rect)
        is Outline.Rounded -> path.addRoundRect(outline.roundRect)
        is Outline.Generic -> path.addPath(outline.path)
    }
    // A stroke centred on the outline, clipped to it: exactly [width] wide along every curve.
    clipPath(path) { drawPath(path, Color.White, style = Stroke(width = width * 2f)) }
}

/**
 * Gives the focusable that follows in this chain the Cinema focus border, in [shape].
 *
 * Put it straight before the `focusable`/`clickable`, and after any scale layer of the element, so
 * the border is drawn with the element as it is drawn. It is drawn over the element's content.
 *
 * [drawn] is false for menu rows whose border travels with the highlight ([menuGlide]).
 */
fun Modifier.cinemaFocusShape(shape: Shape, drawn: Boolean = true): Modifier =
    this then CinemaFocusBorderElement(shape, within = false, drawn = drawn)

/**
 * Gives this container the Cinema focus border while focus is anywhere inside it: on the container
 * itself or on a child such as the text field it holds.
 */
fun Modifier.cinemaFocusWithin(shape: Shape): Modifier = this then CinemaFocusBorderElement(shape, within = true, drawn = true)

/**
 * Gives this element the Cinema focus border while [active]: for an element drawn as focused inside
 * a focused container that moves its own selection (the home hero's buttons). Put it after any
 * scale layer of the element.
 */
fun Modifier.cinemaVirtualFocus(active: Boolean, shape: Shape): Modifier =
    this then CinemaVirtualFocusElement(active, shape)

private data class CinemaFocusBorderElement(val shape: Shape, val within: Boolean, val drawn: Boolean) :
    ModifierNodeElement<CinemaFocusBorderNode>() {
    override fun create() = CinemaFocusBorderNode(shape, within, drawn)
    override fun update(node: CinemaFocusBorderNode) = node.update(shape, within, drawn)
    override fun InspectorInfo.inspectableProperties() {
        name = if (within) "cinemaFocusWithin" else "cinemaFocusShape"
    }
}

private class CinemaFocusBorderNode(
    private var shape: Shape,
    private var within: Boolean,
    private var drawn: Boolean
) :
    Modifier.Node(),
    CinemaMenuAnchor.Card,
    FocusEventModifierNode,
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    override val shouldAutoInvalidate: Boolean = false

    private var focusState: FocusState? = null
    private var shown = false

    fun update(shape: Shape, within: Boolean, drawn: Boolean) {
        val changed = this.shape != shape || this.within != within || this.drawn != drawn
        this.shape = shape
        this.within = within
        this.drawn = drawn
        if (changed) refresh(force = true)
    }

    override fun onFocusEvent(focusState: FocusState) {
        this.focusState = focusState
        refresh(force = false)
    }

    private fun refresh(force: Boolean) {
        val state = focusState
        val now = state != null && (if (within) state.hasFocus else state.isFocused)
        if (now != shown || force) {
            shown = now
            if (now && !within) CinemaMenuAnchor.addSurface(this) else CinemaMenuAnchor.removeSurface(this)
            if (isAttached) invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (shown && drawn && currentValueOf(LocalCinemaStyle)) drawCinemaFocusBorder(shape)
    }

    override val hasFocus: Boolean get() = shown

    override fun windowBounds(): Rect? =
        if (isAttached) requireLayoutCoordinates().takeIf { it.isAttached }?.boundsInWindow() else null

    override fun cornerRadius(): Float {
        val bounds = windowBounds() ?: return 0f
        return requireDensity().cornerRadiusOf(shape, bounds.size)
    }

    override val root: View? get() = if (isAttached) currentValueOf(LocalView).rootView else null

    override fun pulse() = Unit

    override fun onDetach() {
        CinemaMenuAnchor.removeSurface(this)
        focusState = null
        shown = false
    }
}

private data class CinemaVirtualFocusElement(val active: Boolean, val shape: Shape) :
    ModifierNodeElement<CinemaVirtualFocusNode>() {
    override fun create() = CinemaVirtualFocusNode(active, shape)
    override fun update(node: CinemaVirtualFocusNode) = node.update(active, shape)
    override fun InspectorInfo.inspectableProperties() {
        name = "cinemaVirtualFocus"
    }
}

private class CinemaVirtualFocusNode(private var active: Boolean, private var shape: Shape) :
    Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    override val shouldAutoInvalidate: Boolean = false

    fun update(active: Boolean, shape: Shape) {
        if (this.active == active && this.shape == shape) return
        this.active = active
        this.shape = shape
        if (isAttached) invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (active && currentValueOf(LocalCinemaStyle)) drawCinemaFocusBorder(shape)
    }
}
