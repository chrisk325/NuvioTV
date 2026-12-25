package com.nuvio.tv.ui.components

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.nuvio.tv.ui.theme.CinemaDevice

/**
 * The picture a [liquidGlass] panel bends and blurs. Mark what lies behind the panel, in the same
 * window, with `Modifier.layerBackdrop`. Null below Android 12, which cannot blur what it draws, and
 * on weak devices; panels keep their plain look there.
 */
@Composable
internal fun rememberLiquidGlassBackdrop(): LayerBackdrop? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !CinemaDevice.isLowEnd(LocalContext.current)) {
        rememberLayerBackdrop()
    } else {
        null
    }

/** Kyant liquid glass: blurred, richer in colour and, from Android 13, bent at the edges. */
internal fun Modifier.liquidGlass(
    backdrop: LayerBackdrop,
    shape: Shape,
    tint: Color,
    blurRadius: Dp = 16.dp,
    refractionHeight: Dp = 24.dp,
    refractionAmount: Dp = 56.dp
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        vibrancy()
        blur(blurRadius.toPx())
        lens(
            refractionHeight = refractionHeight.toPx().coerceAtMost(size.minDimension / 2f),
            refractionAmount = refractionAmount.toPx()
        )
    },
    highlight = { Highlight.Default },
    shadow = null,
    onDrawSurface = { drawRect(tint) }
)
