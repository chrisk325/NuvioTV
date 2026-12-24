package com.nuvio.tv.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.util.BlurTransformation
import kotlinx.coroutines.delay
import kotlin.math.ceil

/** The picture a focused title lends the page behind it: its backdrop, else its art. */
fun MetaPreview.focusBackdropUrl(): String? =
    listOf(background, landscapePoster, poster).firstOrNull { !it.isNullOrBlank() }

/** Decoded small: a blur this strong keeps no detail, so a small bitmap is all it needs. */
private const val DECODE_WIDTH = 480
private const val DECODE_HEIGHT = 270

/** How long focus must rest on a title before the page takes its picture. */
private const val SETTLE_MS = 280L

/** How much smaller than the screen the shading is painted. It is all soft gradients. */
private const val SHADE_DOWNSCALE = 8f

private fun DrawScope.drawBackdropShade() {
    drawRect(Color.Black.copy(alpha = 0.45f))
    drawRect(
        Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.25f),
            0.5f to Color.Transparent,
            1f to Color.Black.copy(alpha = 0.55f)
        )
    )
    drawRect(
        Brush.radialGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = 0.4f)),
            center = center,
            radius = size.maxDimension * 0.75f
        )
    )
}

/**
 * Cinema's page backdrop: the focused title's picture, heavily blurred and darkened, filling the
 * screen behind a page. It changes only once focus rests, and crossfades between titles.
 */
@Composable
fun CinemaFocusBackdrop(url: String?, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(url) }
    LaunchedEffect(url) {
        if (url != shown) {
            delay(SETTLE_MS)
            shown = url
        }
    }
    val context = LocalContext.current
    Box(modifier.fillMaxSize()) {
        Crossfade(targetState = shown, animationSpec = tween(650), label = "cinemaFocusBackdrop") { picture ->
            if (picture != null) {
                val request = remember(picture) {
                    ImageRequest.Builder(context)
                        .data(picture)
                        .size(DECODE_WIDTH, DECODE_HEIGHT)
                        .memoryCacheKey("cinema_focus_backdrop_$picture")
                        .transformations(BlurTransformation(radius = 40, downscale = 2))
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        // Darker towards the edges and the bottom, so cards and text stay easy to read.
        Box(
            Modifier.fillMaxSize().drawWithCache {
                // Painted together once, small, then drawn as one picture: three full-screen
                // blends in every frame are more than a weak TV's GPU keeps up with.
                val shade = ImageBitmap(
                    ceil(size.width / SHADE_DOWNSCALE).toInt().coerceAtLeast(1),
                    ceil(size.height / SHADE_DOWNSCALE).toInt().coerceAtLeast(1)
                )
                CanvasDrawScope().draw(
                    this,
                    layoutDirection,
                    Canvas(shade),
                    Size(shade.width.toFloat(), shade.height.toFloat())
                ) { drawBackdropShade() }
                val area = IntSize(ceil(size.width).toInt(), ceil(size.height).toInt())
                onDrawBehind { drawImage(shade, dstSize = area) }
            }
        )
    }
}
