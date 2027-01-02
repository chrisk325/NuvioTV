package com.nuvio.tv.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.ui.glass.GlassBlur
import com.nuvio.tv.ui.glass.GlassColors
import com.nuvio.tv.ui.glass.GlassSource
import com.nuvio.tv.ui.glass.LocalPageGlass
import com.nuvio.tv.ui.glass.PageGlassBlur
import com.nuvio.tv.ui.glass.StillGlass
import com.nuvio.tv.ui.glass.glassSource
import com.nuvio.tv.ui.glass.rememberLiquidGlassSource
import com.nuvio.tv.ui.screens.search.bleed
import com.nuvio.tv.ui.theme.CinemaDevice
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import com.nuvio.tv.ui.theme.LocalNuvioColors
import com.nuvio.tv.ui.theme.NuvioColorScheme
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

/** What the glass controls of an [ArtworkPage] are made from; no source where glass is not available. */
@Immutable
internal class ArtworkPageGlass(
    val source: GlassSource?,
    /** The same glass, blurred once for all of it, for as long as the page's background is a still picture. */
    val still: StillGlass? = null
)

/** The blur that all the glass on a page has in common. */
private val PageGlass = GlassBlur(PageGlassBlur, GlassColors.Vibrant)

/** Set inside an [ArtworkPage], where [glass] is liquid glass over the page's artwork. */
internal val LocalArtworkPage = compositionLocalOf<ArtworkPageGlass?> { null }

/** The most titles whose artwork a page moves through. */
internal const val ARTWORK_PAGE_TITLES = 12
private const val ARTWORK_CYCLE_MS = 12_000L
private const val ARTWORK_CYCLE_FADE_MS = 1_600

/** The theme's colours for text over artwork: the usual greys are made for a near-black page. */
@Composable
internal fun rememberArtworkColors(): NuvioColorScheme {
    val outer = NuvioTheme.colors
    val palette = NuvioTheme.palette
    return remember(outer, palette) {
        NuvioColorScheme(
            palette = palette,
            amoledMode = outer.Background == Color.Black,
            amoledSurfacesMode = outer.Surface == Color.Black,
            glassPresentation = true
        )
    }
}

/**
 * A page over blurred artwork. Its [background], and nothing in front of it, is what the glass of
 * its controls bends and blurs. It runs on beneath the sidebar, which takes [startInset].
 */
@Composable
internal fun ArtworkPage(
    background: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier,
    startInset: Dp = 0.dp,
    /** Whether the background has something moving on it, for the glass to show that too. */
    livingBackground: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    // Sharing one blur of all the page pays off while that stays as it is. With something moving on it, that would be
    // all of the page blurred in every frame for a few pills, so each blurs just what lies behind it.
    val source = rememberLiquidGlassSource(shared = PageGlass.takeUnless { livingBackground })
    val still = remember(source, livingBackground) {
        if (source == null || livingBackground) null else StillGlass()
    }
    val glass = remember(source, still) { ArtworkPageGlass(source, still) }
    val colors = rememberArtworkColors()
    val base = if (LocalCinemaStyle.current) CinemaTokens.Page else NuvioTheme.colors.Background
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .bleed(start = startInset)
                .fillMaxSize()
                .then(if (source != null) Modifier.glassSource(source) else Modifier)
                .then(
                    if (still != null) {
                        Modifier.onGloballyPositioned {
                            still.origin = it.positionInRoot()
                            still.pageSize = it.size
                        }
                    } else {
                        Modifier
                    }
                )
                .background(base)
        ) {
            CompositionLocalProvider(LocalPageGlass provides still) { background() }
        }
        CompositionLocalProvider(LocalArtworkPage provides glass, LocalNuvioColors provides colors) {
            content()
        }
    }
}

/** A backdrop for pages without a focused title: it moves slowly through [urls]. Weak devices keep the first. */
@Composable
internal fun CyclingArtworkBackdrop(urls: List<String>) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val still = CinemaDevice.isLowEnd(LocalContext.current)
    var index by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(urls, still, lifecycleOwner) {
        if (still || urls.size < 2) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(ARTWORK_CYCLE_MS)
                index = (index + 1) % urls.size
            }
        }
    }
    CinemaFocusBackdrop(
        url = if (urls.isEmpty()) null else urls[index % urls.size],
        fadeMillis = ARTWORK_CYCLE_FADE_MS
    )
}

private val PillShape = RoundedCornerShape(50)

/** A compact glass button: brighter glass when [selected], white when focused. */
@Composable
internal fun GlassPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    iconDescription: String? = null,
    trailingIcon: ImageVector? = null
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val light = animateFloatAsState(if (focused) 1f else 0f, CinemaTokens.buttonFocus(focused), label = "pillFocus")
    val scale = animateFloatAsState(
        if (pressed) 0.96f else if (focused) 1.05f else 1f,
        if (pressed) CinemaTokens.choicePress else CinemaTokens.choiceRelease,
        label = "pillPress"
    )
    val ink = remember(light) { { lerp(Color.White, CinemaTokens.TextOnLight, light.value) } }
    Row(
        modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                alpha = if (enabled) 1f else 0.5f
            }
            .glass(PillShape, if (selected) CinemaTokens.GlassFillStrong else CinemaTokens.GlassFill) { light.value }
            .onFocusChanged { focused = it.isFocused }
            .semantics { if (selected) this.selected = true }
            .cinemaFocusShape(PillShape)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minWidth = 38.dp, minHeight = 38.dp)
            .padding(horizontal = if (text.isEmpty()) 10.dp else 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) PillIcon(icon, ink, Modifier.size(18.dp), iconDescription)
        if (text.isNotEmpty()) {
            PillText(
                text = text,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                ink = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (trailingIcon != null) PillIcon(trailingIcon, ink, Modifier.size(14.dp))
    }
}
