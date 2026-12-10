package com.nuvio.tv.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints

/**
 * Draws this element above its siblings while it, or anything inside it, has focus.
 *
 * A z-index only orders children of the same parent, so a card that pops out on focus has to be
 * raised at the level of the list item, not inside it, or the next item in a LazyRow draws over
 * the enlarged card. Focus changes only re-run placement: nothing recomposes or re-measures.
 */
fun Modifier.raiseOnFocusWithin(): Modifier = this then RaiseOnFocusWithinElement

private const val RAISED_Z_INDEX = 1f

private object RaiseOnFocusWithinElement : ModifierNodeElement<RaiseOnFocusWithinNode>() {
    override fun create() = RaiseOnFocusWithinNode()

    override fun update(node: RaiseOnFocusWithinNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "raiseOnFocusWithin"
    }

    override fun hashCode(): Int = "raiseOnFocusWithin".hashCode()

    override fun equals(other: Any?): Boolean = other === this
}

private class RaiseOnFocusWithinNode : FocusEventModifierNode, LayoutModifierNode, Modifier.Node() {
    private var raised = false

    override fun onFocusEvent(focusState: FocusState) {
        val nowRaised = focusState.hasFocus
        if (nowRaised == raised) return
        raised = nowRaised
        if (isAttached) invalidatePlacement()
    }

    override fun onReset() {
        raised = false
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.place(0, 0, zIndex = if (raised) RAISED_Z_INDEX else 0f)
        }
    }
}
