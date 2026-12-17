package com.nuvio.tv.ui.screens.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.localizedGenreLabel

/**
 * What a details page shows in its hero while the details load, when the title was opened from a
 * card: the card's logo, or its title when it has none, and its genres. The rest of the page
 * keeps its loading placeholders until the details arrive.
 */
@Composable
internal fun DetailsLoadingHeroTitle(preview: MetaPreview) {
    val context = LocalContext.current
    var logoFailed by remember(preview.logo) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        val logo = preview.logo?.takeIf { it.isNotBlank() && !logoFailed }
        if (logo != null) {
            val request = remember(logo) {
                ImageRequest.Builder(context)
                    .data(logo)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = preview.name,
                modifier = Modifier
                    .height(100.dp)
                    .widthIn(max = 420.dp),
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                onError = { logoFailed = true }
            )
        } else {
            Text(
                text = preview.name,
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = NuvioTheme.colors.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        val genres = remember(preview.genres) {
            preview.genres.take(3).joinToString(" • ") { localizedGenreLabel(context, it) }
        }
        if (genres.isNotBlank()) {
            Text(
                text = genres,
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
}
