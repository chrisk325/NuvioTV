package com.nuvio.tv.ui.components

import androidx.compose.ui.graphics.Color
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.contentTextDirection

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.ui.components.tv.FilterChip
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

enum class SourceChipStatus {
    LOADING,
    SUCCESS,
    ERROR
}

data class SourceChipItem(
    val name: String,
    val status: SourceChipStatus
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SourceStatusFilterChip(
    name: String,
    isSelected: Boolean,
    status: SourceChipStatus = SourceChipStatus.SUCCESS,
    isSelectable: Boolean = true,
    onClick: () -> Unit,
    onFocusSelect: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    val cinema = LocalCinemaStyle.current
    val isError = status == SourceChipStatus.ERROR
    val isLoading = status == SourceChipStatus.LOADING
    val shouldUseNormalColors = !isError
    val shakeOffsetPx = remember { Animatable(0f) }
    val alphaPulse = remember { Animatable(1f) }

    LaunchedEffect(isError) {
        shakeOffsetPx.snapTo(0f)
        alphaPulse.snapTo(1f)
        if (!isError) return@LaunchedEffect

        alphaPulse.animateTo(
            targetValue = 0.9f,
            animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing)
        )
        alphaPulse.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing)
        )

        // Two gentle shakes (less abrupt than the previous infinite shake/blink loop).
        shakeOffsetPx.animateTo(3f, tween(80, easing = FastOutSlowInEasing))
        shakeOffsetPx.animateTo(-3f, tween(110, easing = FastOutSlowInEasing))
        shakeOffsetPx.animateTo(2f, tween(90, easing = FastOutSlowInEasing))
        shakeOffsetPx.animateTo(-2f, tween(90, easing = FastOutSlowInEasing))
        shakeOffsetPx.animateTo(0f, tween(140, easing = FastOutSlowInEasing))
    }

    val textColor = when {
        isError -> NuvioTheme.colors.Error
        cinema && isFocused -> CinemaTokens.TextOnLight
        cinema && isSelected -> Color.White
        isFocused || isSelected -> NuvioTheme.colors.OnSecondary
        else -> NuvioTheme.colors.TextSecondary
    }

    if (com.nuvio.tv.ui.v2.appearance.LocalV2Appearance.current != null) {
        // Nuvio V2: glass filter pill; selection is the accent tint, focus the bloom.
        com.nuvio.tv.ui.v2.components.NuvioFilterPill(
            onClick = { if (isSelectable) onClick() },
            selected = isSelected,
            modifier = modifier
                .graphicsLayer {
                    alpha = alphaPulse.value
                    translationX = shakeOffsetPx.value
                }
                .onFocusChanged {
                    isFocused = it.isFocused
                    if (it.isFocused && !isSelected && isSelectable) onFocusSelect?.invoke()
                }
        ) {
            Text(
                text = name,
                modifier = Modifier.shimmer(isLoading),
                style = MaterialTheme.typography.labelLarge.copy(
                    textDirection = name.contentTextDirection()
                ),
                color = if (isError) NuvioTheme.colors.Error else NuvioTheme.colors.TextPrimary
            )
        }
        return
    }

    FilterChip(
        selected = isSelected,
        onClick = { if (isSelectable) onClick() },
        modifier = modifier
            .graphicsLayer {
                alpha = alphaPulse.value
                translationX = shakeOffsetPx.value
            }
            .onFocusChanged {
                val nowFocused = it.isFocused
                isFocused = nowFocused
                if (nowFocused && !isSelected && isSelectable) {
                    onFocusSelect?.invoke()
                }
            },
        colors = FilterChipDefaults.colors(
            containerColor = if (shouldUseNormalColors) (if (cinema) CinemaTokens.GlassFill else NuvioTheme.colors.BackgroundCard) else NuvioTheme.colors.Error.copy(alpha = 0.05f),
            focusedContainerColor = if (shouldUseNormalColors) (if (cinema) CinemaTokens.GlassFocused else NuvioTheme.colors.Secondary) else NuvioTheme.colors.Error.copy(alpha = 0.08f),
            selectedContainerColor = if (shouldUseNormalColors) (if (cinema) CinemaTokens.GlassFillStrong else NuvioTheme.colors.Secondary) else NuvioTheme.colors.Error.copy(alpha = 0.07f),
            focusedSelectedContainerColor = if (shouldUseNormalColors) (if (cinema) CinemaTokens.GlassFocused else NuvioTheme.colors.Secondary) else NuvioTheme.colors.Error.copy(alpha = 0.09f),
            contentColor = textColor,
            focusedContentColor = textColor,
            selectedContentColor = textColor,
            focusedSelectedContentColor = textColor
        ),
        border = FilterChipDefaults.border(
            border = Border(
                border = if (cinema && !isError) cinemaGlassBorder(RoundedCornerShape(20.dp)).border else BorderStroke(NuvioTheme.spacing.hairline, if (isError) NuvioTheme.colors.Error.copy(alpha = 0.7f) else NuvioTheme.colors.Border),
                shape = RoundedCornerShape(20.dp)
            ),
            focusedBorder = Border(
                border = if (isError) {
                    BorderStroke(NuvioTheme.spacing.xxs, NuvioTheme.colors.Error.copy(alpha = 0.8f))
                } else if (cinema) {
                    BorderStroke(0.dp, Color.Transparent)
                } else {
                    NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs)
                },
                shape = RoundedCornerShape(20.dp)
            ),
            selectedBorder = Border(
                border = BorderStroke(NuvioTheme.spacing.hairline, if (isError) NuvioTheme.colors.Error.copy(alpha = 0.75f) else if (cinema) Color.Transparent else NuvioTheme.colors.Primary),
                shape = RoundedCornerShape(20.dp)
            ),
            focusedSelectedBorder = Border(
                border = if (isError) {
                    BorderStroke(NuvioTheme.spacing.xxs, NuvioTheme.colors.Error.copy(alpha = 0.8f))
                } else if (cinema) {
                    BorderStroke(0.dp, Color.Transparent)
                } else {
                    NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs)
                },
                shape = RoundedCornerShape(20.dp)
            )
        ),
        scale = FilterChipDefaults.scale(focusedScale = if (cinema) CinemaTokens.BUTTON_FOCUS_SCALE else 1.1f),
        shape = FilterChipDefaults.shape(shape = RoundedCornerShape(20.dp))
    ) {
        Text(
            text = name,
            modifier = Modifier.shimmer(isLoading),
            style = MaterialTheme.typography.labelLarge.copy(
                textDirection = name.contentTextDirection()
            ),
            color = textColor
        )
    }
}
