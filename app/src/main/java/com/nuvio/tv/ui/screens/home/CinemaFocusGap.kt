package com.nuvio.tv.ui.screens.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.offset
import com.nuvio.tv.ui.components.NuvioScrollDefaults
import kotlinx.coroutines.launch

/**
 * Opens [gap] on either side of a card while it, or anything inside it, has focus, and for as long
 * as [held] is true.
 *
 * A step to another row runs two of these at once, one closing and one opening, while the page
 * itself scrolls. So the animation only measures the card's row again, on the frames where the gap
 * changes by a whole pixel, and never recomposes the card. At rest it costs a card nothing.
 */
internal fun Modifier.cinemaFocusGap(gap: Dp, held: State<Boolean>): Modifier =
    this then CinemaFocusGapElement(gap, held)

private data class CinemaFocusGapElement(
    val gap: Dp,
    val held: State<Boolean>
) : ModifierNodeElement<CinemaFocusGapNode>() {
    override fun create() = CinemaFocusGapNode(gap, held)

    override fun update(node: CinemaFocusGapNode) = node.update(gap, held)

    override fun InspectorInfo.inspectableProperties() {
        name = "cinemaFocusGap"
    }
}

/** The spring the row itself moves on, so that the cards before and after part as it slides. */
private val GapSpring = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = NuvioScrollDefaults.SCROLL_STIFFNESS,
    visibilityThreshold = 0.01f
)

private class CinemaFocusGapNode(
    private var gap: Dp,
    private var held: State<Boolean>
) : FocusEventModifierNode, LayoutModifierNode, ObserverModifierNode, Modifier.Node() {

    private var hasFocus = false
    private var isHeld = false

    /** How far open the gap is, from 0 to 1. Only made for a card that has opened one. */
    private var opening: Animatable<Float, AnimationVector1D>? = null
    private val gapPx = mutableIntStateOf(0)

    /** Where the gap was last sent. The animation's own target lags until its coroutine starts. */
    private var sentTo = 0f

    private val target: Float get() = if (hasFocus || isHeld) 1f else 0f

    fun update(gap: Dp, held: State<Boolean>) {
        this.gap = gap
        this.held = held
        if (isAttached) onObservedReadsChanged()
    }

    // Also runs for a card taken from the reuse pool, which must not keep the gap it had before.
    // A held card starts with its gap open.
    override fun onAttach() {
        hasFocus = false
        opening = null
        readHeld()
        sentTo = target
        if (sentTo > 0f) opening = Animatable(sentTo)
        show(sentTo)
    }

    override fun onObservedReadsChanged() {
        readHeld()
        settle()
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (hasFocus == focusState.hasFocus) return
        hasFocus = focusState.hasFocus
        if (isAttached) settle()
    }

    private fun readHeld() = observeReads { isHeld = held.value }

    private fun settle() {
        val wanted = target
        if (sentTo == wanted) return
        sentTo = wanted
        val animation = opening ?: Animatable(0f).also { opening = it }
        // Not cancelled by hand first: a new animateTo takes over with the velocity of the last.
        coroutineScope.launch {
            animation.animateTo(wanted, GapSpring) { show(value) }
        }
    }

    private fun show(share: Float) {
        gapPx.intValue = with(requireDensity()) { (gap * share).roundToPx() }.coerceAtLeast(0)
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val side = gapPx.intValue
        val placeable = measurable.measure(constraints.offset(horizontal = -2 * side))
        return layout(constraints.constrainWidth(placeable.width + 2 * side), placeable.height) {
            placeable.placeRelative(side, 0)
        }
    }
}
