package com.nuvio.tv.ui.screens.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.nuvio.tv.R
import com.nuvio.tv.core.cache.rememberBackgroundImageLoader
import com.nuvio.tv.core.xray.SceneCastState
import com.nuvio.tv.ui.components.rememberStillGlass
import kotlinx.coroutines.delay

/** How long one scene holds before the next fades in. */
private const val SCENE_HOLD_MS = 7_000

/** The crossfade from one scene to the next. */
private const val SCENE_FADE_MS = 2_200

/** How far a scene is enlarged as it comes up and as it goes, and on the way. */
private const val SCENE_START_ZOOM = 1.06f
private const val SCENE_END_ZOOM = 1.16f
private const val SCENE_MEAN_ZOOM = (SCENE_START_ZOOM + SCENE_END_ZOOM) / 2f

/** How long the resume hint stays before it fades away. */
private const val RESUME_HINT_MS = 4_000L

/**
 * The Cinema pause screen: once playback has been paused for a while the controls give way to
 * stills from the title, drifting slowly and crossfading into one another as if a scene from the
 * same film were playing in slow motion. A "Paused" label sits top start and the title's [details]
 * bottom start.
 *
 * Keys are handled by the player screen, as for [PauseOverlay]: play resumes, left and right move
 * along the cards of who is in the scene, any other key brings the controls back.
 */
@Composable
internal fun PauseScenesOverlay(
    visible: Boolean,
    scenes: List<String>,
    fallbackBackdrop: String?,
    modifier: Modifier = Modifier,
    sceneCast: SceneCastState = SceneCastState(),
    sceneCastSelection: SceneCastSelection = remember { SceneCastSelection() },
    details: @Composable () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(900)),
        exit = fadeOut(animationSpec = tween(300)),
        modifier = modifier
    ) {
        val stills = remember(scenes, fallbackBackdrop) {
            scenes.ifEmpty { listOfNotNull(fallbackBackdrop?.takeIf { it.isNotBlank() }) }
        }
        val showSceneCast = !sceneCast.isEmpty
        val imageLoader = if (stills.isEmpty()) null else rememberBackgroundImageLoader()
        var stillOnScreen by remember(stills) { mutableStateOf(stills.firstOrNull()) }
        var bounds by remember { mutableStateOf(Rect.Zero) }
        // The cards' glass shows the scene behind them, blurred once and not for every step of its drift.
        val glass = if (showSceneCast && imageLoader != null) {
            rememberStillGlass(stillOnScreen, bounds, SCENE_MEAN_ZOOM, PauseSceneCastBlur, imageLoader)
        } else {
            null
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { bounds = Rect(it.positionInRoot(), it.size.toSize()) }
        ) {
            if (imageLoader == null) {
                // Nothing to show: dim the paused frame so the details still read.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.55f))
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                ) {
                    SceneReel(stills = stills, imageLoader = imageLoader, onScene = { stillOnScreen = it })
                }
            }
            PauseScenesScrims()
            // The end side is left to the resume hint, or to who is in the scene.
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .then(
                        if (showSceneCast) {
                            Modifier.fillMaxWidth().padding(end = 56.dp + PauseSceneCastWidth + 28.dp)
                        } else {
                            Modifier.fillMaxWidth(0.66f)
                        }
                    )
                    .padding(start = 56.dp, top = 80.dp, bottom = 48.dp)
            ) {
                details()
            }
            PauseSceneCast(
                state = sceneCast,
                selection = sceneCastSelection,
                glass = glass,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 56.dp, bottom = 48.dp)
            )
            PausedLabel(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 56.dp, top = 40.dp)
            )
            ResumeHint(
                modifier = Modifier
                    .align(if (showSceneCast) Alignment.TopEnd else Alignment.BottomEnd)
                    .padding(end = 56.dp, top = 40.dp, bottom = 48.dp)
            )
        }
    }
}

/**
 * Plays [stills] one after another. The next still is fetched before it fades in, so a slow
 * network never fades a scene into black. [onScene] is told of each scene halfway through its fade.
 */
@Composable
private fun SceneReel(stills: List<String>, imageLoader: ImageLoader, onScene: (String) -> Unit) {
    val context = LocalContext.current
    val currentOnScene by rememberUpdatedState(onScene)
    var index by remember(stills) { mutableIntStateOf(0) }
    // The scene on screen and the one fading out over it, each keyed by its place in the reel.
    var front by remember(stills) { mutableIntStateOf(0) }
    var back by remember(stills) { mutableStateOf<Int?>(null) }
    val frontAlpha = remember(stills) { Animatable(1f) }

    LaunchedEffect(stills) {
        if (stills.size < 2) return@LaunchedEffect
        while (true) {
            delay(SCENE_HOLD_MS.toLong())
            val next = index + 1
            val url = stills[next % stills.size]
            val loaded = runCatching {
                imageLoader.execute(ImageRequest.Builder(context).data(url).build()) is SuccessResult
            }.getOrDefault(false)
            if (!loaded) {
                // Skip a still that will not load; the current scene keeps drifting.
                index = next
                continue
            }
            back = front
            front = next
            index = next
            frontAlpha.snapTo(0f)
            frontAlpha.animateTo(1f, tween(SCENE_FADE_MS, easing = LinearEasing))
            back = null
        }
    }

    LaunchedEffect(stills, front) {
        if (front > 0) {
            delay(SCENE_FADE_MS / 2L)
            currentOnScene(stills[front % stills.size])
        }
    }

    back?.let { place ->
        key(place) {
            DriftingScene(url = stills[place % stills.size], place = place, alpha = 1f, imageLoader = imageLoader)
        }
    }
    key(front) {
        DriftingScene(
            url = stills[front % stills.size],
            place = front,
            alpha = frontAlpha.value,
            imageLoader = imageLoader,
            // A single still has nothing to cut to: it keeps drifting to and fro.
            loop = stills.size == 1
        )
    }
}

/**
 * One still, slowly pushing in and panning across its whole time on screen. Even and odd
 * scenes drift in opposite directions so the cut between them reads as a new shot.
 */
@Composable
private fun DriftingScene(
    url: String,
    place: Int,
    alpha: Float,
    imageLoader: ImageLoader,
    loop: Boolean = false
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(loop) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = if (loop) {
                infiniteRepeatable(tween(SCENE_HOLD_MS * 3, easing = LinearEasing), RepeatMode.Reverse)
            } else {
                tween(SCENE_HOLD_MS + SCENE_FADE_MS * 2, easing = LinearEasing)
            }
        )
    }
    val leftward = place % 2 == 0
    AsyncImage(
        model = ImageRequest.Builder(LocalContext.current).data(url).build(),
        imageLoader = imageLoader,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = progress.value
                val scale = lerp(SCENE_START_ZOOM, SCENE_END_ZOOM, p)
                scaleX = scale
                scaleY = scale
                val travel = size.width * 0.03f
                translationX = if (leftward) lerp(travel, -travel, p) else lerp(-travel, travel, p)
                translationY = lerp(size.height * 0.01f, -size.height * 0.01f, p)
                this.alpha = alpha
            }
    )
}

/** Shade the top for the label, and the start side and bottom for the details. */
@Composable
private fun PauseScenesScrims() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.55f),
                    0.3f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.7f)
                )
            )
    )
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .fillMaxWidth(0.75f)
            .background(
                Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 0.6f),
                    1f to Color.Transparent
                )
            )
    )
}

@Composable
private fun PausedLabel(modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Icon(
            imageVector = Icons.Filled.Pause,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.8f),
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.pause_scenes_paused),
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
            color = Color.White.copy(alpha = 0.8f)
        )
    }
}

/** A pill that says how to resume, shown as the scenes begin and then faded away. */
@Composable
private fun ResumeHint(modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(600)
        shown = true
        delay(RESUME_HINT_MS)
        shown = false
    }
    AnimatedVisibility(
        visible = shown,
        enter = fadeIn(tween(500)),
        exit = fadeOut(tween(700)),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(start = 10.dp, end = 18.dp, top = 8.dp, bottom = 8.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White)
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.Black,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.pause_scenes_resume_hint),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Color.White
            )
        }
    }
}
