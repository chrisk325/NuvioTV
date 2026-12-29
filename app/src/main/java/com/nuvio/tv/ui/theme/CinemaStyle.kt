package com.nuvio.tv.ui.theme

import android.app.ActivityManager
import android.content.Context
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import kotlin.math.sqrt
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.components.NuvioScrollDefaults
import com.nuvio.tv.ui.components.focusFollowSpring
import com.nuvio.tv.ui.components.glideSpring
import com.nuvio.tv.ui.components.rowFollowSpring

/** True when the Cinema home layout is selected; shared components switch their look on it. */
val LocalCinemaStyle = staticCompositionLocalOf { false }

/**
 * Sizes, colours and timings of the Cinema look. Every animation that uses these runs on
 * graphics-layer or draw properties only, so nothing is measured or laid out while it plays.
 */
object CinemaTokens {
    /** The page behind rows, Search, Library and Settings. */
    val Page = Color(0xFF2A2B2C)
    val Background = Color(0xFF060608)
    /** Settings and its rows. */
    val PanelBackground = Page
    val RowFill = Color(0xFF3E4042)
    val RowFocused = Color(0xFFE8EAEB)
    val Glyph = Color(0xFF55585B)
    val TextPrimary = Color.White
    val TextSecondary = Color.White.copy(alpha = 0.60f)
    val TextOnLight = Color(0xFF111113)

    val SideMargin = 40.dp
    val CardGap = 20.dp
    val CardRadius = 12.dp
    val PillRadius = 26.dp
    val PanelRadius = 28.dp
    val CaptionHeight = 28.dp
    val ContinueWatchingWidth = 160.dp
    val ContinueWatchingHeight = 114.dp

    /** Buttons over artwork: dark glass that takes half the light. Rows inside panels use [GlassFill]. */
    val GlassControl = Color.Black.copy(alpha = 0.5f)
    val GlassFill = Color.White.copy(alpha = 0.12f)
    val GlassFillStrong = Color.White.copy(alpha = 0.28f)
    val OverVideoPanel = Color(0xD1101114)
    val GlassEdge = Color.White.copy(alpha = 0.15f)
    /** The Play pill while another button has focus. */
    val PlayResting = GlassControl
    val GlassFocused = Color(0xFFE8EAEB)
    /** Panel colour when there is no blurred picture behind it. */
    val GlassPanelFallback = Color(0xFF1B1D21)

    const val FOCUS_SCALE = 1.10f
    const val BUTTON_FOCUS_SCALE = 1.06f
    const val PRESSED_SCALE = 0.95f

    val focusSpring = spring<Float>(dampingRatio = 1f, stiffness = 480f)

    // The engine specifies a damping coefficient. Compose expects c / (2 * sqrt(k * mass)).
    private fun travel(damping: Float, stiffness: Float, threshold: Float = 0.001f) =
        spring<Float>(
            dampingRatio = damping / (2f * sqrt(stiffness)),
            stiffness = stiffness,
            visibilityThreshold = threshold
        )

    val easeIn = CubicBezierEasing(0.42f, 0f, 1f, 1f)
    val easeOut = CubicBezierEasing(0f, 0f, 0.58f, 1f)
    val cardLift = tween<Float>(85, easing = easeIn)
    val cardLower = tween<Float>(230, easing = easeOut)
    fun cardFocus(focused: Boolean) = if (focused) cardLift else cardLower
    fun buttonFocus(focused: Boolean) = if (focused) tween<Float>(100, easing = easeIn)
        else tween<Float>(200, easing = easeOut)
    fun cardPress(pressed: Boolean) = tween<Float>(80, easing = if (pressed) easeOut else easeIn)

    fun menuFocus(focused: Boolean) = if (focused) tween<Float>(75, easing = easeIn)
        else tween<Float>(150, easing = easeOut)
    val heroDot = tween<Float>(280, easing = easeOut)
    val choicePress = travel(50f, 300f)
    val choiceRelease = travel(20f, 150f)
    fun choiceCheckAlpha(progress: Float) = ((progress - 0.7f) / 0.3f).coerceIn(0f, 1f)
    val menuOpen = tween<Float>(220, easing = easeOut)
    val menuClose = tween<Float>(200, easing = easeIn)

    val sidebar = travel(25f, 185f)
    // Visible travel of the panel, measured separately from the spring on the place label.
    private val sidebarCurve = CubicBezierEasing(0.24f, 0.02f, 0.22f, 1f)
    val sidebarIn = tween<Float>(180, easing = sidebarCurve)
    val sidebarOut = tween<Float>(250, easing = sidebarCurve)
    val profileClose: androidx.compose.animation.core.FiniteAnimationSpec<Float> = menuClose
    val stage = travel(30f, 150f)
    val cardOpen = travel(30f, 150f, 0.002f)
    val cardClose = travel(21f, 150f, 0.002f)
    val searchKeyboard = travel(22f, 150f)
    // Eases in from rest, keeps its velocity when the next press moves the target, and slides out.
    // For how soft it is, see NuvioScrollDefaults.
    val homeScroll = glideSpring(stiffness = NuvioScrollDefaults.SCROLL_STIFFNESS)
    val productScroll = travel(30f, 150f, 0.5f)
    // The same curves for lists that follow focus, where the spring is stepped frame by frame.
    val homeFollow: AnimationSpec<Float> = focusFollowSpring(stiffness = NuvioScrollDefaults.SCROLL_STIFFNESS)
    /** Rows keep the pace of the page, and an even one while a key is held. */
    val rowFollow: AnimationSpec<Float> = rowFollowSpring(stiffness = NuvioScrollDefaults.SCROLL_STIFFNESS)
    /** Lists in menus move as one with the highlight in them. */
    val menuFollow: AnimationSpec<Float> =
        focusFollowSpring(stiffness = com.nuvio.tv.ui.components.GLIDE_STIFFNESS, easesIn = false)
    val productFollow: AnimationSpec<Float> = homeFollow
    val playerFade = tween<Float>(300, easing = LinearEasing)
    val skipFade = tween<Float>(400, easing = LinearEasing)
    val libraryFade = tween<Float>(150, easing = LinearEasing)

    /** A row stays still while the focused card is on screen, and moves just enough when it is not. */
    fun rowScrollDistance(offset: Float, size: Float, containerSize: Float, margin: Float): Float = when {
        offset < margin -> offset - margin
        offset + size > containerSize - margin -> offset + size - (containerSize - margin)
        else -> 0f
    }

    fun <T> standard(durationMillis: Int, delayMillis: Int = 0): AnimationSpec<T> =
        tween(durationMillis, delayMillis, FastOutSlowInEasing)
}

/** Devices where continuous full-screen motion and blurred panels cost more than they are worth. */
object CinemaDevice {
    // A TV can report more than 2 GiB total and still have a small per-app heap.
    internal fun usesLightweightRendering(lowRam: Boolean, heapMb: Int, totalMb: Long): Boolean =
        lowRam || heapMb <= 128 || totalMb < 1800 || (heapMb <= 192 && totalMb <= 3072)

    @Volatile private var lowEnd: Boolean? = null

    fun isLowEnd(context: Context): Boolean = lowEnd ?: run {
        val manager = context.applicationContext
            .getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        // totalMem excludes memory reserved by the kernel, so a 2 GB device reports about 1.9 GB.
        val totalMb = info.totalMem / (1024 * 1024)
        usesLightweightRendering(manager.isLowRamDevice, manager.memoryClass, totalMb).also { lowEnd = it }
    }
}
