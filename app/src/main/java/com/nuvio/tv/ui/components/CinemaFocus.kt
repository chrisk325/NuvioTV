package com.nuvio.tv.ui.components

import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.LocalView
import android.view.View
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.currentValueOf
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Cinema focus look for [LightweightCard]: the card rises and throws a soft shadow.
 *
 * Everything is a graphics-layer property or a draw-phase read. A card that has never been focused
 * owns no layer and no animation objects, only the small shadow it rests on.
 */
internal enum class CinemaShadowKind { CARD, FOCUS_ONLY, NONE, SYSTEM }

internal data class CinemaCardVisualElement(
    val bridge: LightweightCardFocusBridge,
    val shape: Shape,
    val focusedScale: Float,
    val shadow: CinemaShadowKind
) : ModifierNodeElement<CinemaCardVisualNode>() {
    override fun create() = CinemaCardVisualNode(bridge, shape, focusedScale, shadow)
    override fun update(node: CinemaCardVisualNode) = node.update(bridge, shape, focusedScale, shadow)
    override fun InspectorInfo.inspectableProperties() {
        name = "cinemaCardVisual"
    }
}

/** While a title is closing, the card it returns to stays flat until this uptime. */
internal object CinemaCardRest {
    var until = 0L
}

internal class CinemaCardVisualNode(
    private var bridge: LightweightCardFocusBridge,
    private var shape: Shape,
    private var focusedScale: Float,
    private var shadow: CinemaShadowKind
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode, CardFocusVisual, CinemaMenuAnchor.Card,
    CompositionLocalConsumerModifierNode {

    private class Motion {
        val lift = Animatable(0f)
        val press = Animatable(1f)
    }

    private var motion: Motion? = null
    private var focused = false
    private var zIndex = 0f
    private var liftJob: Job? = null
    private var pressJob: Job? = null

    override val shouldAutoInvalidate: Boolean = false

    fun update(bridge: LightweightCardFocusBridge, shape: Shape, focusedScale: Float, shadow: CinemaShadowKind) {
        if (this.shadow != shadow) {
            this.shadow = shadow
            invalidateDraw()
        }
        val bridgeChanged = this.bridge !== bridge
        if (bridgeChanged) {
            if (this.bridge.visualNode === this) this.bridge.visualNode = null
            this.bridge = bridge
            bridge.visualNode = this
        }
        val visualChanged = this.shape != shape || this.focusedScale != focusedScale
        this.shape = shape
        this.focusedScale = focusedScale
        if (bridgeChanged && focused != bridge.focused) onFocusChanged(bridge.focused)
        if (visualChanged && motion != null) {
            invalidatePlacement()
        }
    }

    override fun onAttach() {
        bridge.visualNode = this
        if (bridge.focused) onFocusChanged(true)
    }

    override val hasFocus: Boolean get() = focused

    override fun windowBounds(): Rect? =
        if (isAttached) requireLayoutCoordinates().takeIf { it.isAttached }?.boundsInWindow() else null

    override fun cornerRadius(): Float {
        val bounds = windowBounds() ?: return 0f
        return requireDensity().cornerRadiusOf(shape, bounds.size)
    }

    override val root: View? get() = if (isAttached) currentValueOf(LocalView).rootView else null

    /** A quick squeeze that answers a long press, and lets go of a press the menu cut short. */
    override fun pulse() {
        val m = motion ?: return
        bridge.updatePressed(false)
        pressJob?.cancel()
        pressJob = coroutineScope.launch {
            m.press.animateTo(0.5f, CinemaTokens.cardPress(true))
            m.press.animateTo(1f, CinemaTokens.cardPress(false))
        }
    }

    override fun onDetach() {
        CinemaMenuAnchor.clear(this)
        if (bridge.visualNode === this) bridge.visualNode = null
        reset()
    }

    override fun onReset() = reset()

    private fun reset() {
        liftJob?.cancel(); pressJob?.cancel()
        liftJob = null; pressJob = null
        focused = false
        zIndex = 0f
        motion = null
        bridge.clearInteractionState()
    }

    override fun onFocusChanged(nowFocused: Boolean) {
        if (focused == nowFocused || !isAttached) return
        focused = nowFocused
        val m = motion ?: Motion().also { motion = it }
        zIndex = if (nowFocused) 1f else 0.5f
        if (nowFocused) CinemaMenuAnchor.set(this)
        invalidatePlacement()
        invalidateDraw()

        liftJob?.cancel()
        liftJob = coroutineScope.launch {
            if (nowFocused) delay(CinemaCardRest.until - android.os.SystemClock.uptimeMillis())
            m.lift.animateTo(if (nowFocused) 1f else 0f, CinemaTokens.cardFocus(nowFocused))
            if (!nowFocused) {
                zIndex = 0f
                invalidatePlacement()
            }
        }
        if (!nowFocused) {
            pressJob?.cancel()
            pressJob = coroutineScope.launch { m.press.animateTo(1f, CinemaTokens.cardPress(false)) }
        }
    }

    override fun onPressChanged(nowPressed: Boolean) {
        if (!isAttached) return
        val m = motion ?: return
        pressJob?.cancel()
        pressJob = coroutineScope.launch {
            m.press.animateTo(if (nowPressed) 0.5f else 1f, CinemaTokens.cardPress(nowPressed))
        }
    }

    private fun Motion.scale() = 1f + (focusedScale - 1f) * lift.value * press.value

    override fun ContentDrawScope.draw() {
        if (shadow == CinemaShadowKind.CARD || shadow == CinemaShadowKind.FOCUS_ONLY) {
            val m = motion
            val lift = if (m == null) 0f else m.lift.value * m.press.value
            if (shadow == CinemaShadowKind.CARD || lift > 0f) {
                with(CinemaShadow) {
                    drawCardShadow(m?.scale() ?: 1f, lift, resting = shadow == CinemaShadowKind.CARD)
                }
            }
        }
        drawContent()
    }

    private val layerBlock: GraphicsLayerScope.() -> Unit = {
        motion?.let { m ->
            val scale = m.scale()
            scaleX = scale
            scaleY = scale
            shadowElevation = if (shadow != CinemaShadowKind.SYSTEM) 0f else 10.dp.toPx() * (m.lift.value * m.press.value).coerceIn(0f, 1f)
            this.shape = this@CinemaCardVisualNode.shape
            clip = false
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            if (motion != null) {
                placeable.placeWithLayer(0, 0, zIndex = zIndex, layerBlock = layerBlock)
            } else {
                placeable.place(0, 0)
            }
        }
    }
}

internal data class CinemaCardBorderElement(
    val bridge: LightweightCardFocusBridge,
    val shape: Shape
) : ModifierNodeElement<CinemaCardBorderNode>() {
    override fun create() = CinemaCardBorderNode(bridge, shape)
    override fun update(node: CinemaCardBorderNode) = node.update(bridge, shape)
    override fun InspectorInfo.inspectableProperties() {
        name = "cinemaCardBorder"
    }
}

/**
 * The Cinema focus border of a card. It sits after the card's shape clip, so it is drawn on the card
 * as the card is drawn: same box, same lift scale, same frame.
 */
internal class CinemaCardBorderNode(
    private var bridge: LightweightCardFocusBridge,
    private var shape: Shape
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    override val shouldAutoInvalidate: Boolean = false

    fun update(bridge: LightweightCardFocusBridge, shape: Shape) {
        if (this.bridge !== bridge) {
            if (this.bridge.borderNode === this) this.bridge.borderNode = null
            this.bridge = bridge
            if (isAttached) bridge.borderNode = this
        }
        this.shape = shape
        if (isAttached) invalidateDraw()
    }

    fun onFocusChanged() {
        if (isAttached) invalidateDraw()
    }

    override fun onAttach() {
        bridge.borderNode = this
    }

    override fun onDetach() {
        if (bridge.borderNode === this) bridge.borderNode = null
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (bridge.focused && currentValueOf(LocalCinemaStyle)) drawCinemaFocusBorder(shape)
    }
}
