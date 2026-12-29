@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.ui.theme.CinemaGlyphs

import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.components.tv.Card
import androidx.tv.material3.CardBorder
import androidx.tv.material3.CardColors
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.CardScale
import androidx.tv.material3.CardShape
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.ui.text.TextStyle
import com.nuvio.tv.ui.theme.CinemaIcons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import com.nuvio.tv.ui.theme.LocalNuvioColors
import com.nuvio.tv.ui.theme.LocalThemePalette
import com.nuvio.tv.ui.theme.NuvioColorScheme
import com.nuvio.tv.ui.theme.NuvioTheme

/** True while a page sits under the shell's own large title, so it leaves its header out. */
internal val LocalSettingsTitleShown = staticCompositionLocalOf { false }

/**
 * The description of the focused row. Rows hand it over instead of showing it, and the shell prints
 * it under the picture. Null where there is no picture beside the rows, as in dialogs.
 */
internal val LocalSettingsHelp = staticCompositionLocalOf<MutableState<String?>?> { null }

/** Half the height of a one-line row, so short rows are pills and tall ones keep the same corner. */
internal val CinemaRowShape = RoundedCornerShape(17.dp)
internal val CinemaRowHeight = 34.dp
private val PageEase = com.nuvio.tv.ui.theme.NuvioGlideEasing
private val ListTop = 95.dp

/**
 * Settings in the Cinema layout: a large grey picture on the left that follows the focused row, with
 * that row's description under it, and one list on the right. Opening a row slides its page in from
 * the right and names it in the middle of the top edge; the picture stays where it is.
 */
@Composable
internal fun CinemaSettingsShell(
    sections: List<SettingsSectionSpec>,
    openCategory: SettingsCategory?,
    focusedCategory: SettingsCategory,
    listState: LazyListState,
    rowFocusRequesters: Map<SettingsCategory, FocusRequester>,
    listModifier: Modifier,
    detailModifier: Modifier,
    onRowFocused: (SettingsCategory) -> Unit,
    onOpen: (SettingsSectionSpec) -> Unit,
    detail: @Composable (SettingsCategory) -> Unit
) {
    val help = remember { mutableStateOf<String?>(null) }
    LaunchedEffect(openCategory) { help.value = null }
    val place = com.nuvio.tv.ui.screens.home.cinema.LocalCinemaPlace.current
    androidx.compose.runtime.DisposableEffect(place, openCategory != null) {
        place.hidden = openCategory != null
        onDispose { place.hidden = false }
    }
    Box(Modifier.fillMaxSize()) {
        CinemaSettingsPicture(
            section = sections.firstOrNull { it.category == (openCategory ?: focusedCategory) },
            help = if (openCategory == null) categoryHelp(focusedCategory) else help.value,
            modifier = Modifier.padding(start = 40.dp).width(450.dp).fillMaxHeight()
        )
        AnimatedContent(
            targetState = openCategory,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                androidx.compose.animation.EnterTransition.None.togetherWith(androidx.compose.animation.ExitTransition.None)
            },
            label = "cinemaSettingsPage"
        ) { category ->
            // The two lists pass each other sideways while the heading only fades.
            val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
            val side = if (category == null) -1 else 1
            val slide = Modifier.animateEnterExit(
                enter = fadeIn(tween(400, easing = PageEase)) +
                    slideInHorizontally(tween(400, easing = PageEase)) { side * direction * it / 5 },
                exit = fadeOut(tween(400, easing = PageEase)) +
                    slideOutHorizontally(tween(400, easing = PageEase)) { side * direction * it / 5 }
            )
            Box(Modifier.fillMaxSize()) {
                if (category == null) {
                    com.nuvio.tv.ui.components.MenuGlideScope {
                        LazyColumn(
                            state = listState,
                            modifier = listModifier
                                .align(Alignment.TopEnd)
                                .then(slide)
                                .padding(end = 32.dp)
                                .width(396.dp)
                                .fillMaxHeight(),
                            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = ListTop, bottom = 40.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(sections, key = { it.category }) { section ->
                                val group = when (section.category) {
                                    SettingsCategory.APPEARANCE -> R.string.cinema_settings_watching
                                    SettingsCategory.INTEGRATION -> R.string.cinema_settings_general
                                    else -> null
                                }
                                if (group != null) {
                                    Text(
                                        text = stringResource(group).uppercase(),
                                        modifier = Modifier.padding(start = 12.dp, top = 18.dp, bottom = 4.dp),
                                        color = CinemaTokens.TextSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                CinemaSettingsRow(
                                    section = section,
                                    modifier = rowFocusRequesters[section.category]
                                        ?.let { Modifier.focusRequester(it) } ?: Modifier,
                                    onFocused = { onRowFocused(section.category) },
                                    onClick = { onOpen(section) }
                                )
                            }
                        }
                    }
                } else {
                    Box(
                        modifier = detailModifier
                            .align(Alignment.TopEnd)
                            .then(slide)
                            .padding(top = ListTop - 8.dp, end = 24.dp)
                            .width(436.dp)
                            .fillMaxHeight()
                    ) {
                        CompositionLocalProvider(LocalSettingsHelp provides help) {
                            com.nuvio.tv.ui.components.MenuGlideScope { detail(category) }
                        }
                    }
                    Text(
                        text = sections.firstOrNull { it.category == category }?.title.orEmpty(),
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontSize = 28.sp,
                            lineHeight = 34.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = Color.White.copy(alpha = 0.5f),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth().padding(top = 35.dp).animateEnterExit(
                            enter = fadeIn(tween(250, easing = PageEase)),
                            exit = fadeOut(tween(250, easing = PageEase))
                        )
                    )
                }
            }
        }
    }
}

/** Names the page in the corner the sidebar opens from. */
@Composable
internal fun cinemaRowTextStyle(): TextStyle = MaterialTheme.typography.bodyLarge.copy(
    fontSize = 14.sp,
    lineHeight = 18.sp,
    letterSpacing = 0.sp,
    fontWeight = FontWeight.SemiBold
)

@Composable
private fun CinemaSettingsRow(
    section: SettingsSectionSpec,
    modifier: Modifier,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    SettingsRowCard(
        focused = focused,
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                }
            }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(CinemaRowHeight).padding(start = 15.dp, end = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = section.title,
                style = cinemaRowTextStyle(),
                color = NuvioTheme.colors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            val value = when (section.category) {
                SettingsCategory.LAYOUT -> stringResource(R.string.layout_cinema)
                SettingsCategory.ABOUT -> com.nuvio.tv.BuildConfig.VERSION_NAME
                else -> null
            }
            if (value != null) {
                Text(
                    text = value,
                    color = NuvioTheme.colors.TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(0.42f),
                    textAlign = TextAlign.End
                )
            }
            Icon(
                imageVector = CinemaGlyphs.ChevronRight,
                contentDescription = null,
                tint = NuvioTheme.colors.TextSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun categoryHelp(category: SettingsCategory): String = stringResource(
    when (category) {
        SettingsCategory.ACCOUNT -> R.string.settings_account_section_subtitle
        SettingsCategory.PROFILES -> R.string.cinema_settings_profiles_help
        SettingsCategory.WATCH_PARTY -> R.string.cinema_settings_party_help
        SettingsCategory.APPEARANCE -> R.string.appearance_subtitle
        SettingsCategory.LAYOUT -> R.string.layout_subtitle
        SettingsCategory.CONTENT_DISCOVERY -> R.string.settings_content_discovery_subtitle
        SettingsCategory.PLAYBACK -> R.string.playback_subtitle
        SettingsCategory.LIVE_TV -> R.string.settings_live_tv_description
        SettingsCategory.INTEGRATION -> R.string.settings_integrations_section_subtitle
        SettingsCategory.TRACKING -> R.string.settings_tracking_description
        SettingsCategory.ADVANCED -> R.string.settings_advanced_subtitle
        SettingsCategory.ABOUT -> R.string.about_subtitle
        SettingsCategory.DEBUG -> R.string.settings_debug
        SettingsCategory.EXPERIENCE -> R.string.experience_mode_choose_subtitle
    }
)

@Composable
private fun CinemaSettingsPicture(
    section: SettingsSectionSpec?,
    help: String?,
    modifier: Modifier
) {
    Box(modifier) {
        Crossfade(
            targetState = section,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 123.dp).size(270.dp),
            animationSpec = tween(220),
            label = "settingsPicture"
        ) { shown ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val icon = shown?.icon
                if (shown?.category == SettingsCategory.ABOUT) {
                    Image(painterResource(R.drawable.cinema_logo_large), null, Modifier.size(200.dp))
                } else if (icon != null) {
                    Icon(icon, null, tint = CinemaTokens.Glyph, modifier = Modifier.size(250.dp))
                }
            }
        }
        // The last text stays while it fades, so it does not blink out on the way to the next row.
        Crossfade(
            targetState = help,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 418.dp).fillMaxWidth(),
            animationSpec = tween(180),
            label = "settingsHelp"
        ) { text ->
            Text(
                text = text.orEmpty(),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = Color.White.copy(alpha = 0.5f),
                textAlign = TextAlign.Center,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** On or Off, written out at the end of the row. */
@Composable
internal fun CinemaSwitchValue(checked: Boolean, alpha: Float) {
    Text(
        text = stringResource(if (checked) R.string.subtitle_on else R.string.subtitle_off),
        style = cinemaRowTextStyle(),
        color = NuvioTheme.colors.TextSecondary.copy(alpha = alpha),
        maxLines = 1
    )
}

internal fun Modifier.cinemaSettingsBackground(): Modifier = background(CinemaTokens.PanelBackground)

/**
 * One settings row. In the Cinema layout the focused row turns white and everything inside it
 * switches to dark text; elsewhere it is the plain card it always was.
 */
@Composable
internal fun SettingsRowCard(
    focused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusedScale: Float = 1.012f,
    /** Shown under the picture while the row has focus. */
    help: String? = null,
    colors: CardColors = settingsRowColors(),
    border: CardBorder = settingsRowBorder(),
    shape: CardShape = CardDefaults.shape(settingsRowShape()),
    scale: CardScale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
    content: @Composable ColumnScope.() -> Unit
) {
    if (!LocalCinemaStyle.current) {
        Card(onClick = onClick, modifier = modifier, colors = colors, border = border, shape = shape, scale = scale, content = content)
        return
    }
    val shownHelp = LocalSettingsHelp.current
    if (shownHelp != null) {
        LaunchedEffect(focused, help) {
            if (focused) shownHelp.value = help?.takeIf { it.isNotBlank() }
        }
    }
    val palette = LocalThemePalette.current
    val resting = LocalNuvioColors.current
    val ink = remember(palette) { NuvioColorScheme(palette, onLight = true) }
    Card(
        onClick = onClick,
        modifier = modifier,
        colors = CardDefaults.colors(
            containerColor = CinemaTokens.RowFill,
            focusedContainerColor = CinemaTokens.RowFocused,
            pressedContainerColor = CinemaTokens.RowFocused
        ),
        border = CardDefaults.border(border = Border.None, focusedBorder = Border.None),
        shape = CardDefaults.shape(CinemaRowShape),
        scale = CardDefaults.scale(focusedScale = focusedScale, pressedScale = 1f)
    ) {
        CompositionLocalProvider(LocalNuvioColors provides if (com.nuvio.tv.ui.components.tv.menuRowLit(focused)) ink else resting) { content() }
    }
}
