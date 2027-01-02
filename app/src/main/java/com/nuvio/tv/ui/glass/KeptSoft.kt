package com.nuvio.tv.ui.glass

import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

/**
 * For a blurred picture that fills the page and has something moving in front of it. Every frame of that puts all of
 * the page on the screen again, and a picture with its shading is several full screens of pixels each time. This is
 * drawn once instead, [shrink] times smaller, which doesn't show in what is blurred already, and then shown as it is
 * until it changes.
 */
internal fun Modifier.keptSoft(shrink: Int = 2): Modifier =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) this then KeptSoftElement(shrink) else this

private data class KeptSoftElement(val shrink: Int) : ModifierNodeElement<KeptSoftNode>() {
    override fun create() = KeptSoftNode(shrink)

    override fun update(node: KeptSoftNode) {
        node.shrink = shrink
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "keptSoft"
    }
}

private class KeptSoftNode(var shrink: Int) :
    Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    private var layer: GraphicsLayer? = null

    override fun onAttach() {
        // A window that was stopped loses its layers and doesn't always get all of them back: start with a new one.
        val lifecycle = currentValueOf(LocalLifecycleOwner).lifecycle
        coroutineScope.launch {
            lifecycle.currentStateFlow.collect { if (it <= Lifecycle.State.CREATED) releaseLayer() }
        }
    }

    override fun onDetach() = releaseLayer()

    private fun releaseLayer() {
        val released = layer ?: return
        layer = null
        requireGraphicsContext().releaseGraphicsLayer(released)
        if (isAttached) invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        if (size.minDimension < 1f) {
            drawContent()
            return
        }
        val capture = GlassCapture.of(size, shrink)
        val kept = layer?.takeUnless { it.isReleased }
            ?: requireGraphicsContext().createGraphicsLayer().also {
                it.compositingStrategy = CompositingStrategy.Offscreen
                layer = it
            }
        kept.record(capture.pixels) {
            scale(capture.scaleX, capture.scaleY, Offset.Zero) { this@draw.drawContent() }
        }
        scale(1f / capture.scaleX, 1f / capture.scaleY, Offset.Zero) { drawLayer(kept) }
    }
}
