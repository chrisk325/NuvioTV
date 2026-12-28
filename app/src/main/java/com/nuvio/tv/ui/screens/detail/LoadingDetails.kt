package com.nuvio.tv.ui.screens.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.components.MDBListRatingsRow
import com.nuvio.tv.ui.components.cinemaEnter
import com.nuvio.tv.ui.screens.home.ModernHeroHandoffEntry
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.contentTextDirection

/** The room the credits at the lower right take while they are not known: a line of cast over two, and the director. */
private val UnknownCreditsHeight = 60.dp

/**
 * What is known about a title before its details have loaded, as a [Meta] for the page to show.
 * What was on screen where it was opened ([hero], [listed]) comes first, so that no text changes
 * while the page loads; [early] is what an addon has answered so far and fills in the rest.
 */
internal fun knownDetails(
    itemId: String,
    itemType: String,
    hero: ModernHeroHandoffEntry?,
    listed: MetaPreview?,
    early: Meta?
): Meta? {
    val preview = hero?.preview
    val facts = hero?.takeIf { it.describesTitle }?.preview
    fun first(vararg texts: String?): String? = texts.firstOrNull { !it.isNullOrBlank() }
    val name = first(preview?.title, listed?.name, early?.name) ?: return null
    val base = early ?: Meta(
        id = itemId,
        type = ContentType.fromString(itemType),
        rawType = itemType,
        name = name,
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        runtime = null,
        director = emptyList(),
        cast = emptyList(),
        videos = emptyList(),
        country = null,
        awards = null,
        language = null,
        links = emptyList()
    )
    return base.copy(
        name = name,
        logo = first(preview?.logo, listed?.logo, base.logo),
        description = first(facts?.description, listed?.description, base.description),
        releaseInfo = first(listed?.releaseInfo, base.releaseInfo, preview?.yearText),
        released = first(listed?.released, base.released),
        status = first(facts?.statusText, listed?.status, base.status),
        imdbRating = listed?.imdbRating ?: base.imdbRating
            ?: facts?.imdbText?.trim()?.replace(',', '.')?.toFloatOrNull(),
        genres = preview?.genres?.list?.takeIf { it.isNotEmpty() }
            ?: listed?.genres?.takeIf { it.isNotEmpty() }
            ?: base.genres,
        runtime = first(facts?.runtimeText, listed?.runtime, base.runtime),
        ageRating = first(facts?.ageRatingText, listed?.ageRating, base.ageRating),
        language = first(facts?.languageText, listed?.language, base.language)
    )
}

/**
 * The words of a title page while its details load, each where [HeroContentSection] has it, so that
 * the loaded page takes over without anything moving. The buttons are left out: nothing works yet.
 */
@Composable
internal fun CinemaLoadingWords(
    meta: Meta,
    ratings: MDBListRatings?,
    ratingOrder: List<String>,
    showRatings: Boolean,
    showFullReleaseDate: Boolean
) {
    val context = LocalContext.current
    val page = LocalCinemaPage.current
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(screenHeight - CinemaDetailSize.HeroShort)
            .then(
                if (page == null) Modifier else Modifier.graphicsLayer {
                    translationX = 40.dp.toPx() * (1f - page.wide.value) - page.paging.value * framePitch(size.width)
                    alpha = (1f - page.low.value) * (1f - 2f * kotlin.math.abs(page.paging.value)).coerceAtLeast(0f)
                }
            )
            .padding(
                start = CinemaTokens.SideMargin,
                end = CinemaTokens.SideMargin,
                bottom = CinemaDetailSize.ButtonsBottom
            ),
        verticalArrangement = Arrangement.Bottom
    ) {
        var logoFailed by remember(meta.logo) { mutableStateOf(false) }
        if (!meta.logo.isNullOrBlank() && !logoFailed) {
            AsyncImage(
                model = remember(context, meta.logo) {
                    ImageRequest.Builder(context).data(meta.logo).crossfade(true).build()
                },
                contentDescription = meta.name,
                onError = { logoFailed = true },
                modifier = Modifier
                    .cinemaEnter(0)
                    .padding(bottom = 14.dp)
                    .height(110.dp)
                    .width(420.dp),
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart
            )
        } else {
            Text(
                text = meta.name,
                style = cinemaText(54f, 60f, FontWeight.Bold),
                color = NuvioTheme.colors.TextPrimary,
                modifier = Modifier.cinemaEnter(0).padding(bottom = 14.dp)
            )
        }
        CinemaKindLine(
            meta = meta,
            imdb = meta.imdbRating.takeIf { showRatings },
            tmdb = null,
            modifier = Modifier.cinemaEnter(1)
        )
        Spacer(modifier = Modifier.height(10.dp))
        val roomy = ratings?.isEmpty() != false
        if (ratings != null && !roomy) {
            MDBListRatingsRow(
                ratings = ratings,
                order = ratingOrder,
                iconSize = 36.dp,
                textStyle = cinemaText(15f, 19f, FontWeight.SemiBold),
                textColor = Color.White
            )
            Spacer(modifier = Modifier.height(14.dp))
        }
        meta.tagline?.trim()?.takeIf { it.isNotEmpty() }?.let { tagline ->
            Text(
                text = tagline,
                style = cinemaText(21f, 27f, FontWeight.Bold).copy(
                    fontStyle = FontStyle.Italic,
                    textDirection = tagline.contentTextDirection(),
                    shadow = Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 2f), 6f)
                ),
                color = Color.White,
                maxLines = if (roomy) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.cinemaEnter(2, "tagline").width(620.dp).padding(bottom = 8.dp)
            )
        }
        meta.description?.takeIf { it.isNotBlank() }?.let { description ->
            Text(
                text = description,
                style = cinemaText(17.5f, 24f, FontWeight.Medium)
                    .copy(textDirection = description.contentTextDirection()),
                color = Color.White.copy(alpha = 0.92f),
                maxLines = if (roomy) 3 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.cinemaEnter(2, "synopsis").width(620.dp)
            )
        }
        val returning = stringResource(R.string.series_status_continuing)
        val dates = remember(meta, showFullReleaseDate, returning) {
            listOfNotNull(
                meta.released?.takeIf { showFullReleaseDate && meta.type == ContentType.MOVIE }
                    ?.let(::cinemaDate) ?: formatYearRange(meta.releaseInfo),
                meta.runtime?.let { formatRuntime(it) },
                returning.takeIf { meta.status?.trim()?.lowercase() in setOf("continuing", "returning series") }
            )
        }
        val badges = listOfNotNull(
            meta.ageRating?.trim()?.takeIf { it.isNotBlank() },
            meta.language?.trim()?.takeIf { it.length in 2..3 }?.uppercase()
        )
        if (dates.isEmpty() && badges.isEmpty()) {
            // The line's own room, so that the words above it stay put when it comes.
            Spacer(modifier = Modifier.height(28.dp))
        } else {
            CinemaDateLine(dates, badges, Modifier.cinemaEnter(2, "date").padding(top = 9.dp))
        }
        DetailNextEpisodePill(
            meta = meta,
            textStyle = cinemaText(15f, 19f, FontWeight.SemiBold),
            iconSize = 20.dp,
            modifier = Modifier.cinemaEnter(2, "next").padding(top = 12.dp)
        )
        Spacer(modifier = Modifier.height(16.5.dp))
        // The room of the buttons, and of the credits beside them, which can be taller.
        val creditsKnown = meta.cast.isNotEmpty() || meta.castMembers.isNotEmpty() || meta.director.isNotEmpty()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (creditsKnown) CinemaDetailSize.Button else UnknownCreditsHeight)
                .alpha(0f)
                .clearAndSetSemantics { }
        ) {
            if (creditsKnown) CinemaStarring(meta)
        }
    }
}
