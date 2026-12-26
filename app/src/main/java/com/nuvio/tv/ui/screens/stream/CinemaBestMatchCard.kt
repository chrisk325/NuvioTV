package com.nuvio.tv.ui.screens.stream

import android.view.KeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.LightweightBoxCard
import com.nuvio.tv.ui.screens.detail.softBackdropRequest
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.theme.CinemaIcons

private object BestText {
    val Chip = cinemaText(10f, 13f, FontWeight.Bold)
    val Addon = cinemaText(12f, 16f, FontWeight.Medium)
    val Title = cinemaText(17f, 22f, FontWeight.Bold)
    val Quality = cinemaText(13f, 17f, FontWeight.Medium)
    val Play = cinemaText(14f, 18f, FontWeight.SemiBold)
}

private val CardShape = RoundedCornerShape(18.dp)
private val PlayShape = RoundedCornerShape(50)
private val Shade = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.30f),
    1f to Color.Black.copy(alpha = 0.82f),
)

/**
 * The stream that suits this TV best, shown large above the results: the title's backdrop behind it,
 * the release's name, a one-line quality summary and a Play button. OK plays it; holding OK downloads,
 * as on any result. Left and Right go to the previous or next add-on, like the rows under it.
 */
@Composable
internal fun BestMatchSourceCard(
    source: CinemaSource,
    artwork: String?,
    onFocus: (CinemaSource) -> Unit,
    onClick: () -> Unit,
    onSide: (Int) -> Unit,
    onVertical: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    // Read only while drawing, so the fade does not recompose the card on every frame.
    val glow = animateFloatAsState(if (focused) 1f else 0f, tween(160), label = "bestMatchFocus")
    val info = source.info
    val qualityLine = remember(info) { bestMatchQualityLine(info) }
    val addon = source.stream.pluginSourceName?.takeIf { it.isNotBlank() } ?: source.stream.addonName
    val title = source.fileName.ifEmpty { source.name }.ifEmpty { stringResource(R.string.stream_unknown) }

    LightweightBoxCard(
        onClick = onClick,
        shape = CardShape,
        containerColor = Color.Transparent,
        cinemaScale = 1.018f,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 128.dp)
            .onFocusChanged {
                focused = it.hasFocus
                if (it.hasFocus) onFocus(source)
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val side = when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> null
                }
                val vertical = when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> -1
                    KeyEvent.KEYCODE_DPAD_DOWN -> 1
                    else -> null
                }
                val select = native.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || native.keyCode == KeyEvent.KEYCODE_ENTER ||
                    native.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (onLongPress != null && select) {
                    if (native.action == KeyEvent.ACTION_DOWN) {
                        if (native.repeatCount == 0) held = false
                        else if (native.repeatCount == 1 && !held) { held = true; onLongPress() }
                    } else if (native.action == KeyEvent.ACTION_UP) {
                        if (!held) onClick()
                        held = false
                    }
                    return@onPreviewKeyEvent true
                }
                if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                when {
                    side != null -> {
                        if (native.repeatCount == 0) onSide(side)
                        true
                    }
                    vertical != null -> {
                        onVertical(vertical, native.repeatCount > 0)
                        true
                    }
                    else -> false
                }
            }
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 128.dp)
                .clip(CardShape)
                .background(Color(0xFF15181C))
                .drawWithContent {
                    drawContent()
                    val width = (if (focused) 2.dp else 1.dp).toPx()
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.28f + 0.62f * glow.value),
                        topLeft = Offset(width / 2f, width / 2f),
                        size = Size(size.width - width, size.height - width),
                        cornerRadius = CornerRadius(18.dp.toPx() - width / 2f),
                        style = Stroke(width)
                    )
                }
        ) {
            if (!artwork.isNullOrBlank()) {
                AsyncImage(
                    model = remember(artwork) { softBackdropRequest(context, artwork) },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
            }
            Box(Modifier.matchParentSize().background(Shade))
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.cinema_sources_best_match).uppercase(),
                        style = BestText.Chip,
                        color = Color.Black,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(PlayShape)
                            .background(Color.White)
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = addon,
                        style = BestText.Addon,
                        color = Color.White.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 12.dp)
                    )
                }
                Text(
                    text = title,
                    style = BestText.Title,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = qualityLine.ifEmpty { addon },
                        style = BestText.Quality,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Row(
                        modifier = Modifier
                            .height(36.dp)
                            .clip(PlayShape)
                            .background(if (focused) Color.White else Color.White.copy(alpha = 0.22f))
                            .padding(start = 14.dp, end = 18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val ink = if (focused) Color.Black else Color.White
                        Icon(CinemaIcons.Play, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.cinema_sources_play), style = BestText.Play, color = ink, maxLines = 1)
                    }
                }
            }
        }
    }
}
