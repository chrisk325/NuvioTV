package com.nuvio.tv.ui.components.tv

import android.view.View
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ButtonBorder
import androidx.tv.material3.ButtonColors
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ButtonGlow
import androidx.tv.material3.ButtonScale
import androidx.tv.material3.ButtonShape
import androidx.tv.material3.CardBorder
import androidx.tv.material3.CardColors
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.CardGlow
import androidx.tv.material3.CardScale
import androidx.tv.material3.CardShape
import androidx.tv.material3.ClickableSurfaceBorder
import androidx.tv.material3.ClickableSurfaceColors
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ClickableSurfaceGlow
import androidx.tv.material3.ClickableSurfaceScale
import androidx.tv.material3.ClickableSurfaceShape
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.SelectableChipBorder
import androidx.tv.material3.SelectableChipColors
import androidx.tv.material3.SelectableChipGlow
import androidx.tv.material3.SelectableChipScale
import androidx.tv.material3.SelectableChipShape
import androidx.tv.material3.SelectableSurfaceBorder
import androidx.tv.material3.SelectableSurfaceColors
import androidx.tv.material3.SelectableSurfaceDefaults
import androidx.tv.material3.SelectableSurfaceGlow
import androidx.tv.material3.SelectableSurfaceScale
import androidx.tv.material3.SelectableSurfaceShape
import androidx.tv.material3.SurfaceColors
import androidx.tv.material3.SurfaceDefaults
import com.nuvio.tv.ui.components.FocusOutlineGeometry
import com.nuvio.tv.ui.components.FocusOutlineSource
import com.nuvio.tv.ui.components.FocusOutlineSources
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import java.lang.reflect.Field
import androidx.tv.material3.Button as TvButton
import androidx.tv.material3.Card as TvCard
import androidx.tv.material3.FilterChip as TvFilterChip
import androidx.tv.material3.IconButton as TvIconButton
import androidx.tv.material3.Surface as TvSurface

/*
 * The tv-material focusables the app uses, with the library's own names and parameters. Outside the
 * Cinema layout they only forward. In it they also tell the Cinema focus outline exactly what is
 * focused: the shape the surface is drawn with right now, and where it is drawn with its focus scale.
 */

@Composable
fun Card(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    shape: CardShape = CardDefaults.shape(),
    colors: CardColors = CardDefaults.colors(),
    scale: CardScale = CardDefaults.scale(),
    border: CardBorder = CardDefaults.border(),
    glow: CardGlow = CardDefaults.glow(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val outline = rememberSurfaceOutline(interactionSource)
    if (outline == null) {
        TvCard(onClick, modifier, onLongClick, shape, colors, scale, border, glow, interactionSource, content)
        return
    }
    outline.update(
        when {
            outline.pressed -> TvShapes.read(shape, "pressedShape")
            else -> TvShapes.read(shape, "focusedShape")
        }
    )
    TvCard(
        onClick, modifier.then(outline.surfaceModifier), onLongClick, shape, colors, scale, border, glow,
        outline.interactionSource
    ) {
        Spacer(outline.anchorModifier)
        content()
    }
}

@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    scale: ButtonScale = ButtonDefaults.scale(),
    glow: ButtonGlow = ButtonDefaults.glow(),
    shape: ButtonShape = ButtonDefaults.shape(),
    colors: ButtonColors = ButtonDefaults.colors(),
    tonalElevation: Dp = 0.dp,
    border: ButtonBorder = ButtonDefaults.border(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val outline = rememberSurfaceOutline(interactionSource)
    if (outline == null) {
        TvButton(
            onClick, modifier, onLongClick, enabled, scale, glow, shape, colors, tonalElevation, border,
            contentPadding, interactionSource, content
        )
        return
    }
    outline.update(TvShapes.clickable(shape, enabled, outline.pressed))
    TvButton(
        onClick, modifier.then(outline.surfaceModifier), onLongClick, enabled, scale, glow, shape, colors,
        tonalElevation, border, contentPadding, outline.interactionSource
    ) {
        Spacer(outline.anchorModifier)
        content()
    }
}

@Composable
fun IconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    scale: ButtonScale = IconButtonDefaults.scale(),
    glow: ButtonGlow = IconButtonDefaults.glow(),
    shape: ButtonShape = IconButtonDefaults.shape(),
    colors: ButtonColors = IconButtonDefaults.colors(),
    border: ButtonBorder = IconButtonDefaults.border(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val outline = rememberSurfaceOutline(interactionSource)
    if (outline == null) {
        TvIconButton(onClick, modifier, onLongClick, enabled, scale, glow, shape, colors, border, interactionSource, content)
        return
    }
    outline.update(TvShapes.clickable(shape, enabled, outline.pressed))
    TvIconButton(
        onClick, modifier.then(outline.surfaceModifier), onLongClick, enabled, scale, glow, shape, colors,
        border, outline.interactionSource
    ) {
        Spacer(outline.anchorModifier)
        content()
    }
}

/** The non-interactive surface cannot take focus, so it only forwards. */
@Composable
fun Surface(
    modifier: Modifier = Modifier,
    tonalElevation: Dp = 0.dp,
    shape: Shape = SurfaceDefaults.shape,
    colors: SurfaceColors = SurfaceDefaults.colors(),
    border: Border = SurfaceDefaults.border,
    glow: Glow = SurfaceDefaults.glow,
    content: @Composable (BoxScope.() -> Unit),
) {
    TvSurface(modifier, tonalElevation, shape, colors, border, glow, content)
}

@Composable
fun Surface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    tonalElevation: Dp = 0.dp,
    shape: ClickableSurfaceShape = ClickableSurfaceDefaults.shape(),
    colors: ClickableSurfaceColors = ClickableSurfaceDefaults.colors(),
    scale: ClickableSurfaceScale = ClickableSurfaceDefaults.scale(),
    border: ClickableSurfaceBorder = ClickableSurfaceDefaults.border(),
    glow: ClickableSurfaceGlow = ClickableSurfaceDefaults.glow(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable (BoxScope.() -> Unit),
) {
    val outline = rememberSurfaceOutline(interactionSource)
    if (outline == null) {
        TvSurface(
            onClick, modifier, onLongClick, enabled, tonalElevation, shape, colors, scale, border, glow,
            interactionSource, content
        )
        return
    }
    outline.update(TvShapes.clickable(shape, enabled, outline.pressed))
    TvSurface(
        onClick, modifier.then(outline.surfaceModifier), onLongClick, enabled, tonalElevation, shape, colors,
        scale, border, glow, outline.interactionSource
    ) {
        Spacer(outline.anchorModifier)
        content()
    }
}

@Composable
fun Surface(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    tonalElevation: Dp = 0.dp,
    shape: SelectableSurfaceShape = SelectableSurfaceDefaults.shape(),
    colors: SelectableSurfaceColors = SelectableSurfaceDefaults.colors(),
    scale: SelectableSurfaceScale = SelectableSurfaceDefaults.scale(),
    border: SelectableSurfaceBorder = SelectableSurfaceDefaults.border(),
    glow: SelectableSurfaceGlow = SelectableSurfaceDefaults.glow(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable (BoxScope.() -> Unit),
) {
    val outline = rememberSurfaceOutline(interactionSource)
    if (outline == null) {
        TvSurface(
            selected, onClick, modifier, enabled, onLongClick, tonalElevation, shape, colors, scale, border,
            glow, interactionSource, content
        )
        return
    }
    outline.update(TvShapes.selectable(shape, enabled, outline.pressed, selected))
    TvSurface(
        selected, onClick, modifier.then(outline.surfaceModifier), enabled, onLongClick, tonalElevation, shape,
        colors, scale, border, glow, outline.interactionSource
    ) {
        Spacer(outline.anchorModifier)
        content()
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: SelectableChipShape = FilterChipDefaults.shape(),
    colors: SelectableChipColors = FilterChipDefaults.colors(),
    scale: SelectableChipScale = FilterChipDefaults.scale(),
    border: SelectableChipBorder = FilterChipDefaults.border(),
    glow: SelectableChipGlow = FilterChipDefaults.glow(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    val outline = rememberSurfaceOutline(interactionSource)
    if (outline == null) {
        TvFilterChip(
            selected, onClick, modifier, enabled, onLongClick, leadingIcon, trailingIcon, shape, colors, scale,
            border, glow, interactionSource, content
        )
        return
    }
    outline.update(TvShapes.selectable(shape, enabled, outline.pressed, selected))
    TvFilterChip(
        selected, onClick, modifier.then(outline.surfaceModifier), enabled, onLongClick, leadingIcon,
        trailingIcon, shape, colors, scale, border, glow, outline.interactionSource
    ) {
        Spacer(outline.anchorModifier)
        content()
    }
}

/**
 * Reports a tv-material surface to the Cinema focus outline while it has focus.
 *
 * [surfaceModifier] goes at the end of the caller's modifier: it sees the surface's laid-out box.
 * [anchorModifier] goes on an empty child of the surface's content: from there the surface's own
 * box is found inside the surface's focus scale layer, so the outline is where the surface is drawn.
 */
internal class SurfaceOutline(
    val interactionSource: MutableInteractionSource,
    override val ownerView: View
) : FocusOutlineSource {
    var pressed = false
    private var shape: Shape = RectangleShape
    var layoutDirection: LayoutDirection = LayoutDirection.Ltr
    var density: Density = Density(1f)
    private var surface: LayoutCoordinates? = null
    private var anchor: LayoutCoordinates? = null

    val surfaceModifier: Modifier = Modifier.onPlaced { surface = it }
    val anchorModifier: Modifier = Modifier.onPlaced { anchor = it }

    fun update(shape: Shape?) {
        this.shape = shape ?: RectangleShape
    }

    override fun geometry(out: FocusOutlineGeometry): Boolean {
        val box = surface?.takeIf { it.isAttached } ?: return false
        var c: LayoutCoordinates? = anchor?.takeIf { it.isAttached }
        var steps = 0
        while (c != null && c.size != box.size && steps < 8) {
            c = c.parentLayoutCoordinates
            steps++
        }
        out.setFrom(if (c != null && c.size == box.size) c else box)
        out.shape = shape
        out.layoutDirection = layoutDirection
        out.density = density
        return true
    }
}

@Composable
private fun rememberSurfaceOutline(interactionSource: MutableInteractionSource?): SurfaceOutline? {
    if (!LocalCinemaStyle.current) return null
    val view = LocalView.current
    val own = remember { MutableInteractionSource() }
    val source = interactionSource ?: own
    val outline = remember(source, view) { SurfaceOutline(source, view) }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    outline.pressed = pressed
    outline.layoutDirection = LocalLayoutDirection.current
    outline.density = LocalDensity.current
    DisposableEffect(outline, focused) {
        if (focused) FocusOutlineSources.add(outline)
        onDispose { FocusOutlineSources.remove(outline) }
    }
    return outline
}

/**
 * The shapes of tv-material's shape classes are internal to the library; they are read here by name.
 * proguard-rules.pro keeps these fields. The state rules are the library's own (currentShape).
 */
internal object TvShapes {
    private val fields = HashMap<String, Field?>()

    fun read(holder: Any, name: String): Shape? {
        val key = holder.javaClass.name + "#" + name
        val field = fields.getOrPut(key) {
            runCatching { holder.javaClass.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
        }
        return field?.get(holder) as? Shape
    }

    /** ButtonShape and ClickableSurfaceShape, while focused. */
    fun clickable(holder: Any, enabled: Boolean, pressed: Boolean): Shape? = when {
        pressed && enabled -> read(holder, "pressedShape")
        enabled -> read(holder, "focusedShape")
        else -> read(holder, "focusedDisabledShape")
    }

    /** SelectableSurfaceShape and SelectableChipShape, while focused. */
    fun selectable(holder: Any, enabled: Boolean, pressed: Boolean, selected: Boolean): Shape? = when {
        enabled && selected && pressed -> read(holder, "pressedSelectedShape")
        enabled && selected -> read(holder, "focusedSelectedShape")
        enabled && pressed -> read(holder, "pressedShape")
        enabled -> read(holder, "focusedShape")
        selected -> read(holder, "focusedSelectedDisabledShape")
        else -> read(holder, "focusedDisabledShape")
    }
}
