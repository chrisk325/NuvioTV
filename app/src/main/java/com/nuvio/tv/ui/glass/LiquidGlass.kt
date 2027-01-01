package com.nuvio.tv.ui.glass

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.theme.CinemaDevice

/** How much the glass on an artwork page blurs the page. */
internal val PageGlassBlur = 8.dp

/** Whether there is glass at all: not below Android 12, and on weak devices only for those who ask for it. */
internal fun isGlassAllowed(context: Context): Boolean {
    val tuning = GlassTuning.current
    return glassCanBlur && tuning.enabled && (tuning.quality != GlassQuality.AUTO || !CinemaDevice.isLowEnd(context))
}

/**
 * What a [liquidGlass] panel bends and blurs. Mark what lies behind the panel with [glassSource]. Null where there is
 * no glass; panels keep their plain look there.
 */
@Composable
internal fun rememberLiquidGlassSource(shared: GlassBlur? = null): GlassSource? =
    if (isGlassAllowed(LocalContext.current)) rememberGlassSource(shared) else null

/** Liquid glass: blurred, richer in colour, lit at the rim and, from Android 13, bent there. */
internal fun Modifier.liquidGlass(
    source: GlassSource,
    shape: Shape,
    tint: Color,
    blurRadius: Dp = 16.dp,
    refractionHeight: Dp = 24.dp,
    refractionAmount: Dp = 56.dp
): Modifier = glassPane(
    source,
    GlassLook(
        shape = shape,
        blur = GlassBlur(blurRadius, GlassColors.Vibrant),
        tint = tint,
        bendDepth = refractionHeight,
        bend = refractionAmount,
        light = GlassLight
    )
)
