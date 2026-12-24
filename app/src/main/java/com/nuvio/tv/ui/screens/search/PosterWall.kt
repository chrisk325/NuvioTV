package com.nuvio.tv.ui.screens.search

import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Scale
import coil3.transform.RoundedCornersTransformation
import com.nuvio.tv.core.cache.rememberPosterImageLoader
import com.nuvio.tv.core.image.CustomPosterFallbackInterceptor
import com.nuvio.tv.domain.model.MetaPreview
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

@Immutable
internal data class PosterWallPoster(val id: String, val url: String, val fallbackUrl: String?)

private class PosterWallTile(val painter: AsyncImagePainter, val alpha: State<Float>)

private val MetaPreview.wallId: String get() = "${apiType}:$id"

/**
 * The posters the wall shows for a Discover selection. Its titles are taken once per [selection]
 * and kept, so loading more pages does not reshuffle the wall, and the old wall stays up until
 * the next selection has titles of its own.
 * Artwork that reaches the results later (AIOMetadata's, say) replaces a poster in place.
 */
@Composable
internal fun rememberPosterWallPosters(
    selection: String,
    items: List<MetaPreview>,
    isLoading: Boolean,
): List<PosterWallPoster> {
    var held by remember { mutableStateOf<Pair<String, List<MetaPreview>>?>(null) }
    LaunchedEffect(selection, items) {
        val settled = held?.let { (heldFor, titles) ->
            heldFor == selection && titles.size >= PosterWallMinPosters
        } == true
        if (settled || items.isEmpty()) return@LaunchedEffect
        held = selection to items.distinctBy { it.wallId }.take(PosterWallMaxPosters)
    }
    val titles = held?.second.orEmpty()
    val current = remember(titles, items) {
        val latest = items.associateBy { it.wallId }
        titles.map { latest[it.wallId] ?: it }
    }
    val posters = remember(current) {
        current.mapNotNull { item ->
            item.poster?.takeIf { it.isNotBlank() }?.let { url ->
                PosterWallPoster(
                    id = item.wallId,
                    url = url,
                    fallbackUrl = item.rawPosterUrl?.takeIf { it.isNotBlank() && it != url }
                )
            }
        }
    }
    // Too few posters would only repeat each other.
    return if (posters.size < PosterWallMinPosters || (items.isEmpty() && !isLoading)) emptyList() else posters
}

/**
 * A tilted wall of posters whose columns slowly drift past each other. It is a single drawing,
 * so a frame of movement costs no recomposition or layout. [lightweight] halves how often it moves,
 * and so does [pageScrolling], which leaves those frames to the posters scrolling over the wall.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
internal fun PosterWall(
    posters: List<PosterWallPoster>,
    lightweight: Boolean,
    modifier: Modifier = Modifier,
    posterWidth: Dp = 104.dp,
    pageScrolling: () -> Boolean = { false },
) {
    val drift = rememberPosterWallDrift(
        moving = posters.isNotEmpty(),
        lightweight = lightweight,
        pageScrolling = pageScrolling
    )
    // Crossfades between walls of different titles; new artwork for the same ones just loads in.
    updateTransition(posters, label = "posterWall").Crossfade(
        modifier = modifier.clipToBounds(),
        animationSpec = tween(PosterWallCrossfadeMs),
        contentKey = { shown -> shown.map { it.id } },
    ) { shown ->
        if (shown.isNotEmpty()) PosterWallGrid(shown, posterWidth, drift)
    }
}

@Composable
private fun PosterWallGrid(posters: List<PosterWallPoster>, posterWidth: Dp, drift: FloatState) {
    val context = LocalContext.current
    val imageLoader = rememberPosterImageLoader()
    val tile = with(LocalDensity.current) { Size(posterWidth.toPx(), posterWidth.toPx() * 1.5f) }
    val corner = with(LocalDensity.current) { PosterWallCorner.toPx() }
    val tiles = posters.map { poster ->
        key(poster.id) {
            val request = remember(poster, tile, corner, context) {
                ImageRequest.Builder(context)
                    .data(poster.url)
                    .size(tile.width.roundToInt(), tile.height.roundToInt())
                    // Cropped and rounded once while decoding: clipping every poster on every
                    // frame is too much for a TV's GPU.
                    .scale(Scale.FILL)
                    .transformations(RoundedCornersTransformation(corner))
                    .apply {
                        poster.fallbackUrl?.let {
                            memoryCacheKeyExtras(mapOf(CustomPosterFallbackInterceptor.FALLBACK_URL_KEY to it))
                        }
                    }
                    .build()
            }
            val painter = rememberAsyncImagePainter(
                model = request,
                imageLoader = imageLoader,
                contentScale = ContentScale.Crop,
            )
            val state by painter.state.collectAsState()
            val alpha = animateFloatAsState(
                targetValue = if (state is AsyncImagePainter.State.Success) 1f else 0f,
                animationSpec = tween(PosterWallTileFadeMs),
                label = "posterWallTile",
            )
            remember(painter, alpha) { PosterWallTile(painter, alpha) }
        }
    }
    val pattern = remember(tiles.size) { PosterWallPattern(tiles.size) }
    Canvas(Modifier.fillMaxSize()) {
        drawPosterWall(tiles, pattern, tile, drift.floatValue) { item ->
            val alpha = item.alpha.value
            if (alpha > 0f) with(item.painter) { draw(tile, alpha) }
        }
    }
}

/** Distance drifted so far. Only read while drawing, so moving never recomposes anything. */
@Composable
private fun rememberPosterWallDrift(
    moving: Boolean,
    lightweight: Boolean,
    pageScrolling: () -> Boolean,
): FloatState {
    val drift = remember { mutableFloatStateOf(0f) }
    val speed = with(LocalDensity.current) { PosterWallSpeed.toPx() }
    LaunchedEffect(moving, speed, lightweight, pageScrolling) {
        if (!moving) return@LaunchedEffect
        // The wall drifts whatever the device's animation setting, and on weak devices too. There
        // it is redrawn on every other frame, which at this speed looks the same.
        // The distance follows the clock, so the speed is the same however often it is redrawn.
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val step = when {
                    pageScrolling() -> if (lightweight) PosterWallLightScrollStepNanos else PosterWallLightStepNanos
                    lightweight -> PosterWallLightStepNanos
                    else -> 0L
                }
                if (last == 0L) {
                    last = now
                } else if (now - last >= step) {
                    drift.floatValue += speed * ((now - last) / 1e9f).coerceAtMost(0.1f)
                    last = now
                }
            }
        }
    }
    return drift
}

private fun DrawScope.drawPosterWall(
    tiles: List<PosterWallTile>,
    pattern: PosterWallPattern,
    tile: Size,
    drift: Float,
    drawTile: DrawScope.(PosterWallTile) -> Unit,
) {
    val gap = PosterWallGap.toPx()
    val cellWidth = tile.width + gap
    val cellHeight = tile.height + gap
    val radians = PosterWallTilt * PI.toFloat() / 180f
    val cosine = cos(radians)
    val sine = sin(radians)
    // How far the tilted grid has to reach from the centre to still cover the corners.
    val reachX = (size.width * cosine + size.height * abs(sine)) / 2f
    val reachY = (size.width * abs(sine) + size.height * cosine) / 2f
    // Half the room a tilted poster takes on screen.
    val tileReachX = (tile.width * cosine + tile.height * abs(sine)) / 2f
    val tileReachY = (tile.width * abs(sine) + tile.height * cosine) / 2f
    val columns = ceil(reachX * 2f / cellWidth).toInt() + 1
    val left = center.x - columns * cellWidth / 2f
    val travelled = drift % (pattern.period * cellHeight)

    rotate(PosterWallTilt) {
        for (column in 0 until columns) {
            val x = left + column * cellWidth
            // Every other column moves the opposite way, half a poster out of step.
            val offset = if (column % 2 == 0) -travelled else travelled - cellHeight / 2f
            val firstRow = floor((center.y - reachY - offset) / cellHeight).toInt()
            val lastRow = floor((center.y + reachY - offset) / cellHeight).toInt()
            for (row in firstRow..lastRow) {
                val y = row * cellHeight + offset
                val dx = x + tile.width / 2f - center.x
                val dy = y + tile.height / 2f - center.y
                val screenX = center.x + dx * cosine - dy * sine
                val screenY = center.y + dx * sine + dy * cosine
                if (screenX < -tileReachX || screenX > size.width + tileReachX) continue
                if (screenY < -tileReachY || screenY > size.height + tileReachY) continue
                translate(x, y) { drawTile(tiles[pattern.posterAt(column, row)]) }
            }
        }
    }
}

/** Which poster each cell of a [PosterWall] shows, for a wall fed by [count] posters. */
internal class PosterWallPattern(count: Int) {
    // Neighbouring columns drift past each other, so they draw from separate halves of the
    // posters: whatever the drift, the same poster never ends up next to itself.
    private val half = (count / 2).coerceAtLeast(1)
    private val step = intArrayOf(5, 3, 2).firstOrNull { it < half && gcd(it, half) == 1 } ?: 1
    private val available = count.coerceAtLeast(1)

    /** Rows after which every column repeats, so the drift can wrap without a jump. */
    val period: Int get() = half

    fun posterAt(column: Int, row: Int): Int =
        (2 * (row * step + column.floorDiv(2)).mod(half) + column.mod(2)).mod(available)

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}

/** Opaque until [start], then eased down to clear at [end]; a mask for `BlendMode.DstIn`. */
internal fun posterWallFade(start: Float, end: Float, strength: Float = 1f): Brush {
    val steps = 8
    val stops = Array(steps + 1) { index ->
        val t = index / steps.toFloat()
        val eased = t * t * (3f - 2f * t)
        (start + (end - start) * t) to Color.Black.copy(alpha = strength * (1f - eased))
    }
    return Brush.verticalGradient(*stops)
}

internal const val PosterWallMinPosters = 6
internal const val PosterWallMaxPosters = 32
private const val PosterWallTilt = -14f
private const val PosterWallCrossfadeMs = 700
private const val PosterWallTileFadeMs = 450
private val PosterWallGap = 8.dp
private val PosterWallCorner = 9.dp
private val PosterWallSpeed = 10.dp
/** Just under two frames at 60 Hz, so a frame that comes a little early still counts. */
private const val PosterWallLightStepNanos = 30_000_000L
/** Likewise for four frames. */
private const val PosterWallLightScrollStepNanos = 62_000_000L
