package com.nuvio.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.ui.theme.NuvioPrimitives

@Composable
fun ProfileAvatarCircle(
    name: String,
    colorHex: String,
    modifier: Modifier = Modifier,
    size: Dp = 80.dp,
    /** The size while it is being animated, read while laying out. [size] is then only its start. */
    liveSize: (() -> Dp)? = null,
    isSelected: Boolean = false,
    avatarImageUrl: String? = null,
    imageCrossfade: Boolean = true
) {
    // The Cinema look keeps initials on one flat grey.
    val avatarColor = if (com.nuvio.tv.ui.theme.LocalCinemaStyle.current) {
        Color(0xFF6A6C6B)
    } else {
        runCatching { Color(android.graphics.Color.parseColor(colorHex)) }.getOrDefault(NuvioPrimitives.blue500)
    }
    val initial = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    val sizeModifier = if (liveSize != null) Modifier.animatedSize(liveSize) else Modifier.size(size)
    val context = LocalContext.current
    val imageRequest = remember(context, avatarImageUrl, imageCrossfade) {
        avatarImageUrl?.let {
            ImageRequest.Builder(context)
                .data(it)
                .crossfade(imageCrossfade)
                .build()
        }
    }

    Box(
        modifier = modifier
            .then(sizeModifier)
            .clip(CircleShape)
            .background(avatarColor, CircleShape)
            .then(
                if (isSelected) {
                    Modifier.border(3.dp, Color.White, CircleShape)
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = name,
                modifier = sizeModifier
                    .clip(CircleShape),
                contentScale = ContentScale.Crop
            )
        } else {
            AvatarInitial(initial, liveSize ?: { size })
        }
    }
}

@Composable
private fun AvatarInitial(initial: String, size: () -> Dp) {
    Text(
        text = initial,
        color = Color.White,
        fontSize = (size().value * 0.4f).sp,
        fontWeight = FontWeight.Bold
    )
}
