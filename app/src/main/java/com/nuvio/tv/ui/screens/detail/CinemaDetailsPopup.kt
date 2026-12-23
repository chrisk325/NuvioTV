package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.ui.theme.CinemaTokens

import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.components.NuvioDialogWindow
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.ui.components.glassPanel
import com.nuvio.tv.ui.components.rememberGlassSnapshot
import com.nuvio.tv.ui.screens.ambient.AmbientDialogEffect
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.util.localizedGenreLabel
import kotlinx.coroutines.launch

private val PopupShape = RoundedCornerShape(30.dp)
private val PopupTitle = cinemaText(18f, 23f, FontWeight.Bold)
private val PopupHeading = cinemaText(15f, 19f, FontWeight.Bold)
private val PopupText = cinemaText(14.5f, 19f)
private val PopupLine = cinemaText(12f, 15f)
private val PopupLabel = cinemaText(11.5f, 15f)
private val Quiet = Color.White.copy(alpha = 0.55f)

/**
 * The full description of a title and the facts about it, on a tall sheet of glass in the middle of
 * the dimmed page. Up and Down scroll it; Back or Select closes it.
 */
@Composable
internal fun CinemaDetailsPopup(meta: Meta, runtime: String?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val genres = remember(meta.genres, context) {
        meta.genres.take(3).joinToString(" · ") { localizedGenreLabel(context, it) }
    }
    val released = remember(meta) { meta.released?.let(::cinemaDate) ?: meta.releaseInfo }
    val facts = listOf(
        stringResource(R.string.cinema_detail_status) to
            metaStatusLabel(meta.status, isSeries = meta.type != ContentType.MOVIE),
        stringResource(R.string.cinema_detail_released) to released,
        stringResource(R.string.cinema_detail_run_time) to runtime,
        stringResource(R.string.cinema_detail_rated) to meta.ageRating,
        stringResource(R.string.cinema_detail_region) to meta.country,
        stringResource(R.string.cinema_detail_budget) to usdAmount(meta.budget),
        stringResource(R.string.cinema_detail_revenue) to usdAmount(meta.revenue),
        stringResource(R.string.cast_role_director) to meta.director.take(4).joinToString(", "),
        stringResource(R.string.cast_role_writer) to meta.writer.take(4).joinToString(", "),
        stringResource(R.string.cinema_detail_starring) to
            meta.castMembers.map { it.name }.ifEmpty { meta.cast }.take(8).joinToString(", "),
        stringResource(R.string.cinema_detail_studio) to
            (meta.networks + meta.productionCompanies).take(4).joinToString(", ") { it.name }
    ).filter { !it.second.isNullOrBlank() }

    CinemaTextPopup(title = meta.name, onDismiss = onDismiss) {
        Text(meta.name, style = PopupTitle, color = Color.White)
        if (genres.isNotEmpty()) Text(genres, style = PopupLine, color = Quiet, modifier = Modifier.padding(top = 1.dp))
        meta.description?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = PopupText, color = Color.White, modifier = Modifier.padding(top = 17.dp))
        }
        val line = listOfNotNull(meta.releaseInfo, runtime).filter { it.isNotBlank() }.joinToString(" · ")
        if (line.isNotEmpty()) Text(line, style = PopupLine, color = Quiet, modifier = Modifier.padding(top = 8.dp))
        if (facts.isNotEmpty()) {
            Text(
                stringResource(R.string.cinema_detail_information),
                style = PopupHeading,
                color = Color.White,
                modifier = Modifier.padding(top = 19.dp, bottom = 4.dp)
            )
        }
        facts.forEach { (label, value) ->
            Text(label, style = PopupLabel, color = Color.White, modifier = Modifier.padding(top = 10.dp))
            Text(value.orEmpty(), style = PopupLine, color = Quiet, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun CinemaTextPopup(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val glass = rememberGlassSnapshot(active = true)
    NuvioDialogWindow(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(0)
        }
        AmbientDialogEffect(onDismiss)
        val density = LocalDensity.current
        val scope = rememberCoroutineScope()
        val scroll = rememberScrollState()
        val focus = remember { FocusRequester() }
        val shown = remember { Animatable(0f) }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        LaunchedEffect(Unit) { shown.animateTo(1f, tween(500, easing = CinemaTokens.easeOut)) }
        // The Select that opened this is still on its way up.
        val pressed = remember { booleanArrayOf(false) }

        fun close() {
            scope.launch {
                shown.animateTo(0f, tween(500, easing = CinemaTokens.easeOut))
                onDismiss()
            }
        }
        BackHandler { close() }

        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black, alpha = 0.35f * shown.value) },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .width(450.dp)
                    .height(460.dp)
                    .graphicsLayer {
                        alpha = shown.value
                        val scale = 0.9f + 0.1f * shown.value
                        scaleX = scale
                        scaleY = scale
                    }
                    .glassPanel(glass, PopupShape)
                    .onPreviewKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        val down = native.action == KeyEvent.ACTION_DOWN
                        when (native.keyCode) {
                            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP -> {
                                val by = if (native.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 150.dp else (-150).dp
                                if (down) scope.launch {
                                    scroll.animateScrollBy(with(density) { by.toPx() }, CinemaTokens.productScroll)
                                }
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                if (down && native.repeatCount == 0) pressed[0] = true
                                else if (!down && pressed[0]) close()
                                true
                            }
                            else -> false
                        }
                    }
                    .semantics { contentDescription = title }
                    .focusRequester(focus)
                    .focusable()
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            // Text runs out softly at whichever end has more of it.
                            val fade = 36.dp.toPx()
                            if (scroll.value < scroll.maxValue) drawRect(
                                Brush.verticalGradient(
                                    listOf(Color.Black, Color.Transparent), startY = size.height - fade, endY = size.height
                                ),
                                blendMode = BlendMode.DstIn
                            )
                            if (scroll.value > 0) drawRect(
                                Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = fade),
                                blendMode = BlendMode.DstIn
                            )
                        }
                        .verticalScroll(scroll, enabled = false)
                        .fillMaxWidth()
                        .padding(40.dp)
                ) { content() }
            }
        }
    }
}
