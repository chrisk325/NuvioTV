package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.data.local.GlassPreferenceStore
import com.nuvio.tv.ui.components.glass
import com.nuvio.tv.ui.glass.GlassQuality
import com.nuvio.tv.ui.glass.GlassTuning
import com.nuvio.tv.ui.glass.glassCanBend
import com.nuvio.tv.ui.glass.glassCanBlur
import com.nuvio.tv.ui.glass.glassSource
import com.nuvio.tv.ui.glass.isGlassAllowed
import com.nuvio.tv.ui.glass.liquidGlass
import com.nuvio.tv.ui.glass.rememberGlassSource
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlin.math.roundToInt

private const val StepPercent = 10
private const val MostPercent = (GlassTuning.MostFactor * 100).toInt()

/** Everything there is to set about the glass and the blur of the whole app. */
@Composable
internal fun GlassSettingsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val tuning = GlassTuning.current
    val set: (GlassTuning) -> Unit = { GlassPreferenceStore.set(context, it) }
    var choosingQuality by remember { mutableStateOf(false) }

    SettingsGroupCard(
        modifier = modifier.fillMaxWidth(),
        title = stringResource(R.string.glass_title),
        subtitle = stringResource(R.string.glass_subtitle)
    ) {
        if (!glassCanBlur) {
            SettingsNote(stringResource(R.string.glass_unsupported))
            return@SettingsGroupCard
        }
        GlassPreview()
        SettingsToggleRow(
            title = stringResource(R.string.glass_enabled),
            subtitle = stringResource(R.string.glass_enabled_sub),
            checked = tuning.enabled,
            onToggle = { set(tuning.copy(enabled = !tuning.enabled)) }
        )
        if (!tuning.enabled) return@SettingsGroupCard
        SettingsActionRow(
            title = stringResource(R.string.glass_quality),
            subtitle = stringResource(R.string.glass_quality_sub),
            value = tuning.quality.label(),
            onClick = { choosingQuality = true }
        )
        FactorRow(R.string.glass_blur, R.string.glass_blur_sub, tuning.blur) { set(tuning.copy(blur = it)) }
        if (glassCanBend) {
            FactorRow(R.string.glass_bend, R.string.glass_bend_sub, tuning.bend) { set(tuning.copy(bend = it)) }
            FactorRow(R.string.glass_edge, R.string.glass_edge_sub, tuning.edge) { set(tuning.copy(edge = it)) }
            FactorRow(R.string.glass_rainbow, R.string.glass_rainbow_sub, tuning.rainbow, most = 100) {
                set(tuning.copy(rainbow = it))
            }
        }
        FactorRow(R.string.glass_colour, R.string.glass_colour_sub, tuning.colour) { set(tuning.copy(colour = it)) }
        FactorRow(R.string.glass_tint, R.string.glass_tint_sub, tuning.tint) { set(tuning.copy(tint = it)) }
        FactorRow(R.string.glass_light, R.string.glass_light_sub, tuning.light) { set(tuning.copy(light = it)) }
        FactorRow(R.string.glass_grain, R.string.glass_grain_sub, tuning.grain) { set(tuning.copy(grain = it)) }
        if (tuning != GlassTuning.Default) {
            SettingsResetButton(
                text = stringResource(R.string.glass_reset),
                onClick = { set(GlassTuning.Default) }
            )
        }
    }

    if (choosingQuality) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.glass_quality),
            options = GlassQuality.entries.map { SettingsPickerOption(it, it.label(), it.description()) },
            selectedValue = tuning.quality,
            onOptionSelected = {
                set(tuning.copy(quality = it))
                choosingQuality = false
            },
            onDismiss = { choosingQuality = false }
        )
    }
}

@Composable
private fun FactorRow(title: Int, subtitle: Int, factor: Float, most: Int = MostPercent, onChange: (Float) -> Unit) {
    val percent = (factor * 100f).roundToInt()
    SliderSettingsItem(
        title = stringResource(title),
        subtitle = stringResource(subtitle),
        value = percent,
        valueText = "$percent%",
        minValue = 0,
        maxValue = most,
        step = StepPercent,
        onValueChange = { onChange(it / 100f) }
    )
}

@Composable
private fun GlassQuality.label(): String = stringResource(
    when (this) {
        GlassQuality.AUTO -> R.string.glass_quality_auto
        GlassQuality.LIGHT -> R.string.glass_quality_light
        GlassQuality.BALANCED -> R.string.glass_quality_balanced
        GlassQuality.FINE -> R.string.glass_quality_fine
    }
)

@Composable
private fun GlassQuality.description(): String = stringResource(
    when (this) {
        GlassQuality.AUTO -> R.string.glass_quality_auto_sub
        GlassQuality.LIGHT -> R.string.glass_quality_light_sub
        GlassQuality.BALANCED -> R.string.glass_quality_balanced_sub
        GlassQuality.FINE -> R.string.glass_quality_fine_sub
    }
)

private val PreviewPanel = RoundedCornerShape(20.dp)
private val PreviewPill = RoundedCornerShape(50)

/** A panel and a button of the app's glass over something to look at through it. */
@Composable
private fun GlassPreview() {
    val source = rememberGlassSource()
    val allowed = isGlassAllowed(LocalContext.current)
    val title = stringResource(R.string.glass_preview)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsRowContentInset, vertical = 8.dp)
            .height(132.dp)
            .clip(RoundedCornerShape(18.dp))
            .clearAndSetSemantics { }
    ) {
        Box(Modifier.fillMaxSize().glassSource(source).drawBehind { drawPreviewScene() })
        Row(
            Modifier.fillMaxSize().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val panelTint = Color.Black.copy(alpha = 0.20f)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (allowed) Modifier.liquidGlass(source, PreviewPanel, panelTint)
                        else Modifier.background(CinemaTokens.GlassPanelFallback, PreviewPanel)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
            }
            Box(
                Modifier
                    .then(
                        if (allowed) {
                            Modifier.liquidGlass(
                                source, PreviewPill, Color.Transparent,
                                blurRadius = 8.dp, refractionHeight = 12.dp, refractionAmount = 26.dp
                            )
                        } else {
                            Modifier
                        }
                    )
                    .glass(PreviewPill, CinemaTokens.GlassFill)
                    .padding(horizontal = 26.dp, vertical = 12.dp)
            ) {
                Text(
                    stringResource(R.string.glass_preview_button),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White
                )
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPreviewScene() {
    drawRect(
        Brush.linearGradient(listOf(Color(0xFF14213D), Color(0xFF7B2D5B), Color(0xFFE07A3F), Color(0xFF1B6B72)))
    )
    val unit = size.height / 10f
    val dots = listOf(
        Triple(0.08f, 0.25f, Color(0xFFFFC857)), Triple(0.24f, 0.80f, Color(0xFF3DDC97)),
        Triple(0.40f, 0.20f, Color(0xFF59A5FF)), Triple(0.55f, 0.78f, Color(0xFFFF6B6B)),
        Triple(0.72f, 0.28f, Color(0xFFB388FF)), Triple(0.90f, 0.70f, Color(0xFFFFE0B2))
    )
    for ((x, y, color) in dots) drawCircle(color, unit * 2.1f, Offset(size.width * x, size.height * y))
    for (line in 0..18) {
        val x = size.width * line / 18f
        drawLine(Color.White.copy(alpha = 0.35f), Offset(x, 0f), Offset(x - unit * 2f, size.height), unit * 0.18f)
    }
}
