package com.nuvio.tv.ui.screens.stream

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.components.tv.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.ui.components.tv.FilterChip
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.settings.SettingsToggleRow
import com.nuvio.tv.ui.theme.NuvioTheme
import androidx.compose.runtime.withFrameNanos

internal val StreamSortMode.titleRes: Int
    get() = when (this) {
        StreamSortMode.HIGHEST_QUALITY -> R.string.stream_sort_highest_quality
        StreamSortMode.SMALLEST_FILE -> R.string.stream_sort_smallest_file
        StreamSortMode.LARGEST_FILE -> R.string.stream_sort_largest_file
        StreamSortMode.ADDON_ORDER -> R.string.stream_sort_addon_order
    }

private val StreamSortMode.descriptionRes: Int
    get() = when (this) {
        StreamSortMode.HIGHEST_QUALITY -> R.string.stream_sort_highest_quality_description
        StreamSortMode.SMALLEST_FILE -> R.string.stream_sort_smallest_file_description
        StreamSortMode.LARGEST_FILE -> R.string.stream_sort_largest_file_description
        StreamSortMode.ADDON_ORDER -> R.string.stream_sort_addon_order_description
    }

/** The pill at the top of the stream list that names the current sort and opens [StreamSortDialog]. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun StreamSortButton(sortMode: StreamSortMode, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    FilterChip(
        selected = false,
        onClick = onClick,
        modifier = modifier,
        colors = FilterChipDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.Secondary,
            contentColor = NuvioTheme.colors.TextSecondary,
            focusedContentColor = NuvioTheme.colors.OnSecondary
        ),
        border = FilterChipDefaults.border(
            border = Border(BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border), shape = shape),
            focusedBorder = Border(BorderStroke(NuvioTheme.spacing.xxs, NuvioTheme.colors.FocusRing), shape = shape)
        ),
        shape = FilterChipDefaults.shape(shape = shape),
        leadingIcon = {
            Icon(imageVector = Icons.AutoMirrored.Rounded.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    ) {
        Text(
            text = stringResource(R.string.stream_sort_button, stringResource(sortMode.titleRes)),
            style = MaterialTheme.typography.labelLarge
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun StreamSortDialog(
    sortMode: StreamSortMode,
    rememberSort: Boolean,
    onSortModeSelected: (StreamSortMode) -> Unit,
    onRememberSortChanged: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val selectedFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { selectedFocus.requestFocus() }
    }
    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.stream_sort_title),
        width = 480.dp,
        suppressFirstKeyUp = false
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            StreamSortMode.entries.forEach { mode ->
                val isSelected = mode == sortMode
                Card(
                    onClick = { onSortModeSelected(mode) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isSelected) Modifier.focusRequester(selectedFocus) else Modifier)
                        .semantics {
                            role = Role.RadioButton
                            selected = isSelected
                        },
                    colors = CardDefaults.colors(
                        containerColor = if (isSelected) NuvioTheme.colors.FocusBackground else NuvioTheme.colors.BackgroundCard,
                        focusedContainerColor = NuvioTheme.colors.FocusBackground
                    ),
                    shape = CardDefaults.shape(RoundedCornerShape(10.dp)),
                    scale = CardDefaults.scale(focusedScale = 1f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(NuvioTheme.spacing.lg),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(mode.titleRes),
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = NuvioTheme.colors.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                            Text(
                                text = stringResource(mode.descriptionRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = NuvioTheme.colors.TextSecondary
                            )
                        }
                        Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
                        RadioIndicator(selected = isSelected)
                    }
                }
            }
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
            SettingsToggleRow(
                title = stringResource(R.string.stream_sort_remember),
                subtitle = stringResource(R.string.stream_sort_remember_description),
                checked = rememberSort,
                onToggle = { onRememberSortChanged(!rememberSort) }
            )
        }
    }
}

@Composable
private fun RadioIndicator(selected: Boolean) {
    val color = if (selected) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary.copy(alpha = 0.5f)
    Box(
        modifier = Modifier.size(24.dp).border(2.dp, color, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (selected) Box(modifier = Modifier.size(12.dp).background(color, CircleShape))
    }
}
