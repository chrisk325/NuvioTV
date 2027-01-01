package com.nuvio.tv.ui.screens.home.cinema

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.node.requireLayoutDirection
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The line along the bottom of a poster that grows under focus. It is there while the card is [focused], as far as the
 * card has [growth].
 *
 * It comes up on the very frame on which the card starts to rise and the row to move. So nothing is composed for it then
 * and no text is laid out: that has been done in the background by the time the card is reached, and from there on it is
 * one layer that fades.
 */
@Composable
internal fun GrownCaption(text: String, growth: State<Float>, focused: State<Boolean>) {
    Spacer(Modifier.fillMaxSize().then(GrownCaptionElement(text, growth, focused)))
}

private val Shade = Brush.verticalGradient(
    0f to Color.Transparent,
    0.45f to Color.Black.copy(alpha = 0.35f),
    1f to Color.Black.copy(alpha = 0.78f)
)
private val Style = cinemaText(11f, 14.5f)
    .copy(color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center)
private val Side = 5.dp
private val Above = 40.dp
private val Below = 6.5.dp

private data class GrownCaptionElement(
    val text: String,
    val growth: State<Float>,
    val focused: State<Boolean>
) : ModifierNodeElement<GrownCaptionNode>() {
    override fun create() = GrownCaptionNode(text, growth, focused)
    override fun update(node: GrownCaptionNode) = node.update(text, growth, focused)
    override fun InspectorInfo.inspectableProperties() {
        name = "grownCaption"
    }
}

private class GrownCaptionNode(
    private var text: String,
    private var growth: State<Float>,
    private var focused: State<Boolean>
) : Modifier.Node(),
    DrawModifierNode,
    LayoutAwareModifierNode,
    SemanticsModifierNode,
    CompositionLocalConsumerModifierNode {

    override val shouldAutoInvalidate: Boolean = false

    /** A line laid out for a card [width] pixels wide. */
    private class Line(val text: String, val width: Int, val density: Density, val result: TextLayoutResult)

    private var line: Line? = null
    private var drawn: Line? = null
    private var layer: GraphicsLayer? = null
    private var ahead: Job? = null
    private var width = 0

    fun update(text: String, growth: State<Float>, focused: State<Boolean>) {
        val reworded = this.text != text
        this.text = text
        this.growth = growth
        this.focused = focused
        if (reworded) {
            layOutAhead()
            invalidateSemantics()
        }
        invalidateDraw()
    }

    override fun onRemeasured(size: IntSize) {
        if (size.width == width) return
        width = size.width
        layOutAhead()
    }

    private fun layOutAhead() {
        ahead?.cancel()
        if (!isAttached || width <= 0 || text.isEmpty()) return
        val wanted = request()
        ahead = coroutineScope.launch {
            val made = withContext(Dispatchers.Default) { wanted() }
            if (line?.fits() != true) line = made
        }
    }

    /** What it takes to lay the line out, on whichever thread. */
    private fun request(): () -> Line {
        val density = requireDensity()
        val direction = requireLayoutDirection()
        val fonts = currentValueOf(LocalFontFamilyResolver)
        val text = text
        val width = width
        return {
            val room = (width - 2 * with(density) { Side.roundToPx() }).coerceAtLeast(0)
            val measurer = TextMeasurer(fonts, density, direction, cacheSize = 0)
            Line(
                text, width, density,
                measurer.measure(
                    text = text,
                    style = Style,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    constraints = Constraints.fixedWidth(room)
                )
            )
        }
    }

    private fun Line.fits() =
        text == this@GrownCaptionNode.text && width == this@GrownCaptionNode.width && density == requireDensity()

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused.value || text.isEmpty() || width <= 0) return
        val shown = growth.value
        if (shown <= 0f) return
        val current = line?.takeIf { it.fits() } ?: request()().also { line = it }
        val height = Above.roundToPx() + current.result.size.height + Below.roundToPx()
        val kept = layer ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        if (drawn !== current) {
            drawn = current
            val textAt = Offset(Side.roundToPx().toFloat(), Above.roundToPx().toFloat())
            val nodeDensity = requireDensity()
            kept.record(IntSize(width, height)) {
                // What is drawn in here would look for its density in this very scope, and go round in circles.
                val outer = drawContext.density
                drawContext.density = nodeDensity
                try {
                    drawRect(Shade)
                    drawText(current.result, topLeft = textAt)
                } finally {
                    drawContext.density = outer
                }
            }
        }
        kept.alpha = shown.coerceAtMost(1f)
        kept.topLeft = IntOffset(0, size.height.toInt() - height)
        drawLayer(kept)
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        if (focused.value) text = AnnotatedString(this@GrownCaptionNode.text)
    }

    override fun onDetach() {
        ahead?.cancel()
        layer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        layer = null
        drawn = null
        line = null
        width = 0
    }
}
