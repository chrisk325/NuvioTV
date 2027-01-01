package com.nuvio.tv.ui.navigation

import androidx.compose.runtime.remember
import com.nuvio.tv.ui.theme.NuvioMotion
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.components.PlaybackAvailabilityProvider
import com.nuvio.tv.ui.components.LocalPlaybackAvailability
import com.nuvio.tv.ui.components.canStream
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.R
import com.nuvio.tv.LocalRootContentInset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import com.nuvio.tv.core.player.LocalBackgroundTrailerController
import com.nuvio.tv.ui.components.BackgroundTrailerLayer
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder

import androidx.compose.animation.core.tween
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.party.PartyMedia
import com.nuvio.tv.domain.model.ExperienceMode
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.ui.screens.CatalogSeeAllScreen
import com.nuvio.tv.ui.screens.ExperienceModeSelectionScreen
import com.nuvio.tv.ui.screens.LayoutSelectionScreen
import com.nuvio.tv.ui.screens.detail.MetaDetailsScreen
import com.nuvio.tv.ui.screens.home.HomeScreen
import com.nuvio.tv.ui.screens.addon.AddonManagerScreen
import com.nuvio.tv.ui.screens.addon.CatalogOrderScreen
import com.nuvio.tv.ui.screens.library.LibraryScreen
import com.nuvio.tv.ui.screens.player.PlayerExitReason
import com.nuvio.tv.ui.screens.player.PlayerScreen
import com.nuvio.tv.ui.screens.player.PostPlayRecommendation
import com.nuvio.tv.ui.screens.player.playerBackOpensCurrentEpisodeStreams
import com.nuvio.tv.ui.screens.party.PartyScreen
import com.nuvio.tv.ui.screens.plugin.PluginScreen
import com.nuvio.tv.ui.screens.search.DiscoverScreen
import com.nuvio.tv.ui.screens.search.SearchScreen
import com.nuvio.tv.ui.screens.settings.AboutScreen
import com.nuvio.tv.ui.screens.settings.LayoutSettingsScreen
import com.nuvio.tv.ui.screens.settings.LicensesAttributionsScreen
import com.nuvio.tv.ui.screens.settings.PlaybackSettingsScreen
import com.nuvio.tv.ui.screens.settings.SettingsScreen
import com.nuvio.tv.ui.screens.settings.SupportersContributorsScreen
import com.nuvio.tv.ui.screens.settings.ThemeSettingsScreen
import com.nuvio.tv.ui.screens.settings.TrackingSettingsScreen
import com.nuvio.tv.ui.screens.settings.TmdbSettingsScreen
import com.nuvio.tv.ui.screens.stream.StreamScreen
import com.nuvio.tv.ui.screens.home.ContinueWatchingItem
import com.nuvio.tv.ui.screens.account.AuthQrSignInScreen
import com.nuvio.tv.ui.screens.cast.CastDetailScreen
import com.nuvio.tv.ui.screens.profile.ProfileSelectionMode
import com.nuvio.tv.ui.screens.profile.ProfileSelectionScreen
import com.nuvio.tv.ui.screens.tmdb.TmdbEntityBrowseScreen
import com.nuvio.tv.ui.screens.home.HeroBackdropState

@Composable
fun NuvioNavHost(
    navController: NavHostController,
    startDestination: String = Screen.Home.route,
    hideBuiltInHeaders: Boolean = false,
    discoverIsRoot: Boolean = false
) {
    PlaybackAvailabilityProvider {
        // The NavController keeps its back stack ViewModels in the store of the owner it is
        // composed under, so use the session store when MainActivity provides one.
        val navViewModelStoreOwner = LocalNavViewModelStoreOwner.current
            ?: checkNotNull(LocalViewModelStoreOwner.current)
        val playPoster = remember(navController) {
            { item: com.nuvio.tv.domain.model.MetaPreview, addonBaseUrl: String ->
                navController.navigate(
                    Screen.Detail.createRoute(
                        itemId = item.id,
                        itemType = item.apiType,
                        addonBaseUrl = addonBaseUrl.ifBlank { item.sourceAddonBaseUrl },
                        playOnLoad = true
                    )
                )
            }
        }
        CompositionLocalProvider(
            LocalViewModelStoreOwner provides navViewModelStoreOwner,
            com.nuvio.tv.ui.components.LocalPlayPoster provides playPoster
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                LocalBackgroundTrailerController.current?.let { controller ->
                    BackgroundTrailerLayer(controller = controller)
                }
                PlaybackNavHost(navController, startDestination, hideBuiltInHeaders, discoverIsRoot)
            }
        }
    }
}

// Root destinations carry the legacy sidebar inset themselves so the NavHost container
// keeps a constant width while navigating between root and non-root routes.
private fun NavGraphBuilder.rootComposable(
    route: String,
    cardExpand: CardExpand,
    withInset: Boolean = true,
    content: @Composable (NavBackStackEntry) -> Unit
) {
    composable(route) { backStackEntry ->
        val inset = if (withInset) LocalRootContentInset.current else 0.dp
        // Outside the inset, which some pages paint under.
        Box(
            modifier = Modifier
                // Under a card that grows into its page, [underCard] does this by the card's own clock.
                .paintedOnceIn(transition) { cardExpand.path?.source != backStackEntry.id }
                .underCard(cardExpand, backStackEntry.id)
                .padding(start = inset)
        ) {
            content(backStackEntry)
        }
    }
}

// Fade-through between screens. The old 350 ms cross-fade kept both full screens composited
// as translucent layers for its whole length, and the incoming screen's first (heaviest)
// frames landed inside that blend, so they showed up as stutter. Here the outgoing screen
// leaves quickly, the incoming one is composed and laid out behind it, and only then fades
// and settles in on a decelerating curve, with a barely visible scale for depth.
private const val SCREEN_EXIT_MS = 110
private const val SCREEN_ENTER_MS = 240
private const val SCREEN_ENTER_DELAY_MS = 70
private const val SCREEN_ENTER_SCALE = 0.985f

// The player draws video on its own surface, which a layer scale would not move with the
// controls on top, so screens hosting it only fade.
private fun screenEnterTransition(targetRoute: String): EnterTransition =
    if (targetRoute.startsWith("player/")) PlayerScreenEnter else ScreenEnter

// All page transitions are made once and used for every page.
private val PlayerScreenEnter: EnterTransition = fadeIn(
    animationSpec = tween(
        durationMillis = SCREEN_ENTER_MS,
        delayMillis = SCREEN_ENTER_DELAY_MS,
        easing = com.nuvio.tv.ui.theme.NuvioGlideEasing
    )
)

private val ScreenEnter: EnterTransition = PlayerScreenEnter + scaleIn(
    initialScale = SCREEN_ENTER_SCALE,
    animationSpec = tween(
        durationMillis = SCREEN_ENTER_MS,
        delayMillis = SCREEN_ENTER_DELAY_MS,
        easing = com.nuvio.tv.ui.theme.NuvioGlideEasing
    )
)

private val ScreenExit: ExitTransition =
    fadeOut(
        animationSpec = tween(
            durationMillis = SCREEN_EXIT_MS,
            easing = NuvioMotion.tokens.easings.accelerate
        )
    )

@Composable
private fun PlaybackNavHost(
    navController: NavHostController,
    startDestination: String,
    hideBuiltInHeaders: Boolean,
    discoverIsRoot: Boolean
) {
    val playbackAvailability = LocalPlaybackAvailability.current
    val context = LocalContext.current
    fun isStreamToPlayer(from: String, to: String): Boolean {
        return from.startsWith("stream/") && to.startsWith("player/")
    }

    fun isPlayerToStream(from: String, to: String): Boolean {
        return from.startsWith("player/") && to.startsWith("stream/")
    }

    fun openPartyMedia(media: PartyMedia) {
        if (navController.currentDestination?.route?.startsWith("player/") == true) navController.popBackStack()
        navController.navigate(
            Screen.Stream.createRoute(
                videoId = media.videoId ?: media.metaId,
                contentType = media.type,
                title = media.title,
                poster = media.poster,
                backdrop = media.background,
                logo = media.logo,
                season = media.season,
                episode = media.episode,
                episodeName = media.episodeTitle,
                contentId = media.metaId,
                contentName = media.title,
                manualSelection = true
            )
        )
    }

    val cinema = com.nuvio.tv.ui.theme.LocalCinemaStyle.current
    val libraryPages = remember {
        setOf(Screen.Library.route, com.nuvio.tv.ui.screens.calendar.RELEASE_CALENDAR_ROUTE, Screen.Discover.route)
    }
    fun sidebarSwap(from: String, to: String): Boolean {
        fun root(route: String) = route in libraryPages || route == Screen.Home.route ||
            route == com.nuvio.tv.reshaped.livetv.LIVE_TV_ROUTE ||
            route == Screen.Search.route || route == Screen.Settings.route
        return cinema && root(from) && root(to) && (from in libraryPages || to in libraryPages)
    }
    val cardExpand = rememberCardExpand(navController, cinema)
    // A title opened from a browsing page with nothing to grow out of blends over the page and
    // back off it, instead of both fading through the page colour.
    fun titleBlend(page: String, title: String): Boolean =
        title == Screen.Detail.route && !com.nuvio.tv.ui.screens.detail.CinemaShelf.paging &&
            (page in libraryPages || page == Screen.Home.route || page == Screen.Search.route)
    // Play and Resume: the page goes out of focus into its own blurred artwork, and back into focus.
    fun streamBlend(page: String, stream: String): Boolean =
        cinema && stream == Screen.Stream.route && (page == Screen.Detail.route || page == Screen.Home.route)
    // A neighbour's card has already slid into place when its page takes over, so nothing may move.
    fun pagesOver(from: String, to: String): Boolean =
        from == Screen.Detail.route && to == from && com.nuvio.tv.ui.screens.detail.CinemaShelf.paging
    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = {
            val from = initialState.destination.route.orEmpty()
            val to = targetState.destination.route.orEmpty()
            val isAutoPlayNav = targetState.arguments
                ?.getString("autoPlayNav")
                ?.toBooleanStrictOrNull() == true
            if (isStreamToPlayer(from, to) && isAutoPlayNav || pagesOver(from, to)) {
                EnterTransition.None
            } else if (cardExpand.path?.connects(initialState, targetState) == true) {
                EnterTransition.None
            } else if (titleBlend(from, to)) {
                TitleBlendIn
            } else if (streamBlend(from, to)) {
                StreamBlendIn
            } else if (sidebarSwap(from, to)) {
                LibraryFadeIn
            } else if (cinema && (from.startsWith("player/") || to.startsWith("player/"))) {
                PlayerFadeIn
            } else {
                if (cinema) pageEnter(true) else screenEnterTransition(to)
            }
        },
        exitTransition = {
            val from = initialState.destination.route.orEmpty()
            val to = targetState.destination.route.orEmpty()
            val isAutoPlayNav = targetState.arguments
                ?.getString("autoPlayNav")
                ?.toBooleanStrictOrNull() == true
            if (isStreamToPlayer(from, to) && isAutoPlayNav || pagesOver(from, to)) {
                ExitTransition.None
            } else if (cardExpand.path?.connects(initialState, targetState) == true) {
                // The shelf stays until the page colour behind the card is solid, then is not painted.
                CardShelfExit
            } else if (titleBlend(from, to)) {
                // Held as it is until the title has come up over it.
                TitleBlendHold
            } else if (streamBlend(from, to)) {
                StreamBlendHold
            } else if (sidebarSwap(from, to)) {
                LibraryFadeOut
            } else if (cinema && (from.startsWith("player/") || to.startsWith("player/"))) {
                PlayerFadeOut
            } else {
                if (cinema) pageExit(true) else ScreenExit
            }
        },
        popEnterTransition = {
            val from = initialState.destination.route.orEmpty()
            val to = targetState.destination.route.orEmpty()
            val isAutoPlayNav = initialState.arguments
                ?.getString("autoPlayNav")
                ?.toBooleanStrictOrNull() == true
            if (isPlayerToStream(from, to) && isAutoPlayNav) {
                EnterTransition.None
            } else if (cardExpand.path?.connects(initialState, targetState) == true) {
                EnterTransition.None
            } else if (titleBlend(to, from)) {
                TitleBlendReturn
            } else if (streamBlend(to, from)) {
                // Built in place under the streams, which then clear off it.
                EnterTransition.None
            } else if (sidebarSwap(from, to)) {
                LibraryFadeIn
            } else if (cinema && (from.startsWith("player/") || to.startsWith("player/"))) {
                PlayerFadeIn
            } else {
                if (cinema) pageEnter(true) else screenEnterTransition(to)
            }
        },
        popExitTransition = {
            val from = initialState.destination.route.orEmpty()
            val to = targetState.destination.route.orEmpty()
            val isAutoPlayNav = initialState.arguments
                ?.getString("autoPlayNav")
                ?.toBooleanStrictOrNull() == true
            if (isPlayerToStream(from, to) && isAutoPlayNav) {
                ExitTransition.None
            } else {
                when {
                    cardExpand.path?.connects(initialState, targetState) == true -> CardPageHold
                    titleBlend(to, from) -> TitleBlendOut
                    streamBlend(to, from) -> StreamBlendOut
                    cinema && (from.startsWith("player/") || to.startsWith("player/")) -> PlayerFadeOut
                    sidebarSwap(from, to) -> LibraryFadeOut
                    cinema -> pageExit(true)
                    else -> ScreenExit
                }
            }
        }
    ) {
        composable(Screen.ExperienceModeSelection.route) {
            ExperienceModeSelectionScreen(
                onContinue = { mode ->
                    val destination = if (mode == ExperienceMode.ESSENTIAL) {
                        Screen.Home.route
                    } else {
                        Screen.LayoutSelection.route
                    }
                    navController.navigate(destination) {
                        popUpTo(Screen.ExperienceModeSelection.route) { inclusive = true }
                    }
                }
            )
        }

        composable(Screen.LayoutSelection.route) {
            LayoutSelectionScreen(
                onContinue = {
                    navController.navigate(Screen.Home.route) {
                        popUpTo(Screen.LayoutSelection.route) { inclusive = true }
                    }
                }
            )
        }

        rootComposable(Screen.Home.route, cardExpand) {
            fun createContinueWatchingRoute(
                item: ContinueWatchingItem,
                manualSelection: Boolean = false,
                startFromBeginning: Boolean = false
            ): String {
                return when (item) {
                    is ContinueWatchingItem.InProgress -> Screen.Stream.createRoute(
                        videoId = item.progress.videoId,
                        contentType = item.progress.contentType,
                        title = item.progress.name,
                        poster = item.progress.poster,
                        backdrop = item.progress.backdrop,
                        logo = item.progress.logo,
                        season = item.progress.season,
                        episode = item.progress.episode,
                        episodeName = item.progress.episodeTitle,
                        genres = null,
                        year = null,
                        contentId = item.progress.contentId,
                        contentName = item.progress.name,
                        runtime = null,
                        manualSelection = manualSelection,
                        returnToDetailOnBack = item.progress.contentType.equals("series", ignoreCase = true),
                        returnToHomeOnBack = true,
                        startFromBeginning = startFromBeginning,
                        contentLanguage = item.contentLanguage
                    )
                    is ContinueWatchingItem.NextUp -> Screen.Stream.createRoute(
                        videoId = item.info.videoId,
                        contentType = item.info.contentType,
                        title = item.info.name,
                        poster = item.info.poster,
                        backdrop = item.info.backdrop,
                        logo = item.info.logo,
                        season = item.info.seasonOrNull,
                        episode = item.info.episodeOrNull,
                        episodeName = item.info.episodeTitle,
                        genres = null,
                        year = null,
                        contentId = item.info.contentId,
                        contentName = item.info.name,
                        runtime = null,
                        manualSelection = manualSelection,
                        returnToDetailOnBack = item.info.contentType.equals("series", ignoreCase = true),
                        returnToHomeOnBack = true,
                        startFromBeginning = startFromBeginning,
                        contentLanguage = item.info.contentLanguage
                    )
                }
            }

            // Posters on this screen use the poster cache (when it is enabled).
            androidx.compose.runtime.CompositionLocalProvider(com.nuvio.tv.core.cache.LocalUsePosterCache provides true) {
                HomeScreen(
                    onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                        val heroBackdrop = HeroBackdropState.consumeAndClear()
                        navController.navigate(
                            Screen.Detail.createRoute(
                                itemId = itemId,
                                itemType = itemType,
                                addonBaseUrl = addonBaseUrl,
                                heroBackdropUrl = heroBackdrop
                            )
                        )
                    },
                    onContinueWatchingClick = onContinueWatchingClick@{ item ->
                        if (!playbackAvailability.canStream(item)) {
                            Toast.makeText(context, R.string.playback_unavailable_message, Toast.LENGTH_SHORT).show()
                            return@onContinueWatchingClick
                        }
                        navController.navigate(createContinueWatchingRoute(item))
                    },
                    onContinueWatchingStartFromBeginning = onContinueWatchingStartFromBeginning@{ item ->
                        if (!playbackAvailability.canStream(item)) {
                            Toast.makeText(context, R.string.playback_unavailable_message, Toast.LENGTH_SHORT).show()
                            return@onContinueWatchingStartFromBeginning
                        }
                        navController.navigate(
                            createContinueWatchingRoute(item, startFromBeginning = true)
                        )
                    },
                    onContinueWatchingPlayManually = onContinueWatchingPlayManually@{ item ->
                        if (!playbackAvailability.canStream(item)) {
                            Toast.makeText(context, R.string.playback_unavailable_message, Toast.LENGTH_SHORT).show()
                            return@onContinueWatchingPlayManually
                        }
                        navController.navigate(
                            createContinueWatchingRoute(item, manualSelection = true)
                        )
                    },
                    onNavigateToCatalogSeeAll = { catalogId, addonId, type ->
                        navController.navigate(Screen.CatalogSeeAll.createRoute(catalogId, addonId, type))
                    },
                    onNavigateToFolderDetail = { collectionId, folderId ->
                        navController.navigate(Screen.FolderDetail.createRoute(collectionId, folderId))
                    },
                    // The detail page resolves the right movie or next episode and starts it.
                    onPlayItem = { item ->
                        navController.navigate(
                            Screen.Detail.createRoute(
                                itemId = item.id,
                                itemType = item.apiType,
                                addonBaseUrl = item.sourceAddonBaseUrl,
                                playOnLoad = true
                            )
                        )
                    },
                    onOpenGenre = { genre, name, colour ->
                        navController.navigate(Screen.CinemaShelves.genre(genre, name, colour))
                    },
                    onOpenAddon = { addonBaseUrl, name ->
                        navController.navigate(Screen.CinemaShelves.addon(addonBaseUrl, name))
                    },
                    onOpenAddons = { navController.navigate(Screen.AddonManager.route) },
                    onOpenCollection = { id, addon, type, colour ->
                        navController.navigate(Screen.CatalogSeeAll.collection(id, addon, type, colour))
                    },
                    onOpenMovies = {
                        navController.navigate(Screen.CinemaShelves.movies(context.getString(com.nuvio.tv.R.string.type_movies)))
                    }
                )
            }
        }

        composable(
            route = Screen.CinemaShelves.route,
            arguments = listOf(
                navArgument("kind") { type = NavType.StringType },
                navArgument("value") { type = NavType.StringType },
                navArgument("title") { type = NavType.StringType },
                navArgument("colour") { type = NavType.IntType }
            )
        ) { backStackEntry ->
            Box(Modifier.underCard(cardExpand, backStackEntry.id)) {
                com.nuvio.tv.ui.screens.home.cinema.CinemaShelvesScreen(
                    posterCardStyle = com.nuvio.tv.ui.screens.home.cinema.CinemaShelfPosters,
                    onNavigateToDetail = { id, type, addonBaseUrl ->
                        navController.navigate(Screen.Detail.createRoute(id, type, addonBaseUrl))
                    },
                    onNavigateToCatalogSeeAll = { catalogId, addonId, type ->
                        navController.navigate(Screen.CatalogSeeAll.createRoute(catalogId, addonId, type))
                    },
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(
            route = Screen.Detail.route,
            arguments = listOf(
                navArgument("itemId") { type = NavType.StringType },
                navArgument("itemType") { type = NavType.StringType },
                navArgument("addonBaseUrl") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("returnFocusSeason") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("returnFocusEpisode") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("returnToHomeOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("heroBackdropUrl") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("playOnLoad") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("manualSelection") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                }
            )
        ) { backStackEntry ->
            val detailArgs = backStackEntry.arguments
            if (ServerCatalog.isCollection(detailArgs?.getString("itemId"), detailArgs?.getString("itemType"))) {
                ServerCatalogDestination(navController, backStackEntry)
                return@composable
            }
            val savedState = backStackEntry.savedStateHandle
            val returnToHomeOnBack = detailArgs
                ?.getString("returnToHomeOnBack")
                ?.toBooleanStrictOrNull() == true
            val returnFocusSeason by savedState.getStateFlow(
                "returnFocusSeason", detailArgs?.getString("returnFocusSeason")?.toIntOrNull()
            ).collectAsState()
            val returnFocusEpisode by savedState.getStateFlow(
                "returnFocusEpisode", detailArgs?.getString("returnFocusEpisode")?.toIntOrNull()
            ).collectAsState()
            val heroRestoreToken by savedState.getStateFlow(
                "heroRestoreToken", 0
            ).collectAsState()
            val heroBackdropUrl = detailArgs?.getString("heroBackdropUrl")?.takeIf { it.isNotBlank() }
            val playOnLoad = detailArgs?.getString("playOnLoad")?.toBooleanStrictOrNull() == true
            val manualSelection = detailArgs?.getString("manualSelection")?.toBooleanStrictOrNull() == true
            val cardPath = cardExpand.path?.takeIf { it.detail == backStackEntry.id }
            // Under the blend to or from the streams the page stands still: it is painted once, into a
            // layer, and not as a stack of full-screen pictures for every frame. The same goes for a page
            // that blends in and out as a whole; one that grows out of its card changes all the time.
            val onScreen = navController.visibleEntries.collectAsState()
            Box(Modifier.fillMaxSize().paintedOnceIn(transition) {
                cardPath == null || onScreen.value.any { it.destination.route == Screen.Stream.route }
            }) {
            CardTransition(
                    cardExpand, cardPath, cardExpand.tint, cardExpand.art.takeIf { cardExpand.artFor == cardPath?.detail },
                    cardExpand.poster?.takeIf { it.first == cardPath?.source }?.second,
                    known = cardPath != null && cardExpand.known && cardExpand.artFor == cardPath.detail
                ) {
            val neighbours = com.nuvio.tv.ui.screens.detail.rememberCinemaNeighbours(
                backStackEntry.id, detailArgs?.getString("itemId")
            )
            DetailChildHost(parentNavController = navController) { childNav ->
            com.nuvio.tv.ui.screens.detail.CinemaDetailLook {
            MetaDetailsScreen(
                returnFocusSeason = returnFocusSeason,
                returnFocusEpisode = returnFocusEpisode,
                heroRestoreToken = heroRestoreToken,
                heroBackdropUrl = heroBackdropUrl,
                playOnLoad = playOnLoad,
                playOnLoadManually = manualSelection,
                neighbours = neighbours,
                onPage = { title ->
                    val source = com.nuvio.tv.ui.screens.detail.CinemaShelf.turnTo(backStackEntry.id, title)
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = title.id,
                            itemType = title.apiType,
                            addonBaseUrl = source,
                            returnToHomeOnBack = returnToHomeOnBack,
                            heroBackdropUrl = title.backdropUrl
                        )
                    ) { popUpTo(Screen.Detail.route) { inclusive = true } }
                },
                onReturnFocusConsumed = {
                    savedState["returnFocusSeason"] = null
                    savedState["returnFocusEpisode"] = null
                },
                onBackPress = {
                    if (returnToHomeOnBack) {
                        val popped = navController.popBackStack(Screen.Home.route, inclusive = false)
                        if (!popped) {
                            navController.navigate(Screen.Home.route) {
                                launchSingleTop = true
                            }
                        }
                    } else {
                        navController.popBackStack()
                    }
                },
                onNavigateToCastDetail = { personId, personName, preferCrew ->
                    childNav.navigate(Screen.CastDetail.createRoute(personId, personName, preferCrew))
                },
                onNavigateToTmdbEntityBrowse = { entityKind, entityId, entityName, sourceType ->
                    childNav.navigate(
                        Screen.TmdbEntityBrowse.createRoute(
                            entityKind = entityKind,
                            entityId = entityId,
                            entityName = entityName,
                            sourceType = sourceType
                        )
                    )
                },
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    childNav.navigateNestedDetail(itemId, itemType, addonBaseUrl)
                },
                onPlayClick = { videoId, contentType, contentId, title, poster, backdrop, logo, season, episode, episodeName, genres, year, runtime, contentLanguage ->
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = videoId,
                            contentType = contentType,
                            title = title,
                            poster = poster,
                            backdrop = backdrop,
                            logo = logo,
                            season = season,
                            episode = episode,
                            episodeName = episodeName,
                            genres = genres,
                            year = year,
                            contentId = contentId,
                            contentName = title,
                            runtime = runtime,
                            returnToDetailOnBack = contentType.equals("series", ignoreCase = true),
                            contentLanguage = contentLanguage
                        )
                    )
                },
                onPlayManuallyClick = { videoId, contentType, contentId, title, poster, backdrop, logo, season, episode, episodeName, genres, year, runtime, contentLanguage ->
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = videoId,
                            contentType = contentType,
                            title = title,
                            poster = poster,
                            backdrop = backdrop,
                            logo = logo,
                            season = season,
                            episode = episode,
                            episodeName = episodeName,
                            genres = genres,
                            year = year,
                            contentId = contentId,
                            contentName = title,
                            runtime = runtime,
                            manualSelection = true,
                            returnToDetailOnBack = contentType.equals("series", ignoreCase = true),
                            contentLanguage = contentLanguage
                        )
                    )
                },
                onPlayStartFromBeginningClick = { videoId, contentType, contentId, title, poster, backdrop, logo, season, episode, episodeName, genres, year, runtime, contentLanguage ->
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = videoId,
                            contentType = contentType,
                            title = title,
                            poster = poster,
                            backdrop = backdrop,
                            logo = logo,
                            season = season,
                            episode = episode,
                            episodeName = episodeName,
                            genres = genres,
                            year = year,
                            contentId = contentId,
                            contentName = title,
                            runtime = runtime,
                            startFromBeginning = true,
                            returnToDetailOnBack = contentType.equals("series", ignoreCase = true),
                            contentLanguage = contentLanguage
                        )
                    )
                }
            )
            }
            }
            }
            }
        }

        composable(
            route = Screen.Stream.route,
            arguments = listOf(
                navArgument("videoId") { type = NavType.StringType },
                navArgument("contentType") { type = NavType.StringType },
                navArgument("title") {
                    type = NavType.StringType
                    nullable = true
                },
                navArgument("poster") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("backdrop") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("logo") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("season") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("episode") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("episodeName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("genres") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("year") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("runtime") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("manualSelection") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("returnToDetailOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("returnToHomeOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("startFromBeginning") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("contentLanguage") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("profileId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val streamArgs = backStackEntry.arguments
            val streamSavedState = backStackEntry.savedStateHandle
            val restoreSourceSelection by streamSavedState.getStateFlow(
                SOURCE_SELECTION_RESTORE_STATE_KEY, false
            ).collectAsState()
            val returnToDetailOnBack = streamArgs
                ?.getString("returnToDetailOnBack")
                ?.toBooleanStrictOrNull() == true
            val returnToHomeOnBack = streamArgs
                ?.getString("returnToHomeOnBack")
                ?.toBooleanStrictOrNull() == true
            val startFromBeginning = streamArgs
                ?.getString("startFromBeginning")
                ?.toBooleanStrictOrNull() == true
            Box(Modifier.fillMaxSize().graphicsLayer {
                // Leaving, the whole page fades as one picture.
                if (transition.targetState == EnterExitState.PostExit) compositingStrategy = CompositingStrategy.Offscreen
            }) {
            StreamScreen(
                settled = { transition.currentState == EnterExitState.Visible },
                startFromBeginning = startFromBeginning,
                restoreSourceSelection = restoreSourceSelection,
                onSourceSelectionRestoreHandled = {
                    streamSavedState[SOURCE_SELECTION_RESTORE_STATE_KEY] = false
                },
                onBackPress = {
                    val streamContentType = streamArgs?.getString("contentType").orEmpty()
                    val streamContentId = streamArgs?.getString("contentId").orEmpty()
                    val season = streamArgs?.getString("season")?.toIntOrNull()
                    val episode = streamArgs?.getString("episode")?.toIntOrNull()
                    if (streamContentType.equals("series", ignoreCase = true) && streamContentId.isNotBlank()) {
                        val detailEntry = runCatching { navController.getBackStackEntry(Screen.Detail.route) }.getOrNull()
                        if (detailEntry != null) {
                            detailEntry.savedStateHandle["returnFocusSeason"] = season
                            detailEntry.savedStateHandle["returnFocusEpisode"] = episode
                            navController.popBackStack(Screen.Detail.route, inclusive = false)
                        } else {
                            navController.navigate(
                                Screen.Detail.createRoute(
                                    itemId = streamContentId,
                                    itemType = streamContentType,
                                    addonBaseUrl = null,
                                    returnFocusSeason = season,
                                    returnFocusEpisode = episode,
                                    returnToHomeOnBack = returnToHomeOnBack,
                                    heroBackdropUrl = streamArgs?.getString("backdrop")
                                )
                            ) {
                                popUpTo(Screen.Stream.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    } else {
                        navController.popBackStack()
                    }
                },
                onStreamSelected = { playbackInfo ->
                    val streamUrl = playbackInfo.url
                        ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else null
                    streamUrl?.let { url ->
                        navController.navigate(
                            Screen.Player.createRoute(
                                streamUrl = url,
                                title = playbackInfo.title,
                                streamName = playbackInfo.streamName,
                                year = playbackInfo.year,
                                headers = playbackInfo.headers,
                                contentId = playbackInfo.contentId,
                                contentType = playbackInfo.contentType,
                                contentName = playbackInfo.contentName,
                                poster = playbackInfo.poster,
                                backdrop = playbackInfo.backdrop,
                                logo = playbackInfo.logo,
                                videoId = playbackInfo.videoId,
                                season = playbackInfo.season,
                                episode = playbackInfo.episode,
                                episodeTitle = playbackInfo.episodeTitle,
                                bingeGroup = playbackInfo.bingeGroup,
                                autoPlayNav = false,
                                returnToDetailOnBack = returnToDetailOnBack,
                                returnToHomeOnBack = returnToHomeOnBack,
                                filename = playbackInfo.filename,
                                videoHash = playbackInfo.videoHash,
                                videoSize = playbackInfo.videoSize,
                                startFromBeginning = startFromBeginning,
                                addonName = playbackInfo.addonName,
                                addonLogo = playbackInfo.addonLogo,
                                streamDescription = playbackInfo.streamDescription,
                                infoHash = playbackInfo.infoHash,
                                fileIdx = playbackInfo.fileIdx,
                                sources = playbackInfo.sources,
                                contentLanguage = playbackInfo.contentLanguage,
                                profileId = playbackInfo.profileId,
                                audioDelayMs = playbackInfo.audioDelayMs,
                                audioDelayLanguage = playbackInfo.audioDelayLanguage,
                                clearKeys = playbackInfo.clearKeys
                            )
                        )
                    }
                },
                onAutoPlayResolved = { playbackInfo ->
                    val autoPlayUrl = playbackInfo.url
                        ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else null
                    autoPlayUrl?.let { url ->
                        navController.navigate(
                            Screen.Player.createRoute(
                                streamUrl = url,
                                title = playbackInfo.title,
                                streamName = playbackInfo.streamName,
                                year = playbackInfo.year,
                                headers = playbackInfo.headers,
                                contentId = playbackInfo.contentId,
                                contentType = playbackInfo.contentType,
                                contentName = playbackInfo.contentName,
                                poster = playbackInfo.poster,
                                backdrop = playbackInfo.backdrop,
                                logo = playbackInfo.logo,
                                videoId = playbackInfo.videoId,
                                season = playbackInfo.season,
                                episode = playbackInfo.episode,
                                episodeTitle = playbackInfo.episodeTitle,
                                bingeGroup = playbackInfo.bingeGroup,
                                autoPlayNav = true,
                                returnToDetailOnBack = returnToDetailOnBack,
                                returnToHomeOnBack = returnToHomeOnBack,
                                filename = playbackInfo.filename,
                                videoHash = playbackInfo.videoHash,
                                videoSize = playbackInfo.videoSize,
                                startFromBeginning = startFromBeginning,
                                addonName = playbackInfo.addonName,
                                addonLogo = playbackInfo.addonLogo,
                                streamDescription = playbackInfo.streamDescription,
                                infoHash = playbackInfo.infoHash,
                                fileIdx = playbackInfo.fileIdx,
                                sources = playbackInfo.sources,
                                contentLanguage = playbackInfo.contentLanguage,
                                profileId = playbackInfo.profileId,
                                audioDelayMs = playbackInfo.audioDelayMs,
                                audioDelayLanguage = playbackInfo.audioDelayLanguage,
                                clearKeys = playbackInfo.clearKeys,
                                fromLinkCache = playbackInfo.fromLinkCache
                            )
                        ) {
                            popUpTo(Screen.Stream.route) { inclusive = true }
                        }
                    }
                }
            )
            }
        }

        composable(
            route = Screen.Player.route,
            arguments = listOf(
                navArgument("streamUrl") { type = NavType.StringType },
                navArgument("title") {
                    type = NavType.StringType
                    nullable = true
                },
                navArgument("streamName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("year") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("headers") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentType") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("poster") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("backdrop") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("logo") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("videoId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("season") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("episode") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("episodeTitle") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("bingeGroup") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("autoPlayNav") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("fromLinkCache") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("returnToDetailOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("returnToHomeOnBack") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("filename") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("videoHash") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("videoSize") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("startFromBeginning") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "false"
                },
                navArgument("addonName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("addonLogo") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("streamDescription") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contentLanguage") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("cloudSessionToken") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("launchStartedAtMs") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("profileId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("audioDelayMs") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("audioDelayLanguage") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("clearKeys") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            fun popBackToStream(): Boolean {
                val autoPlayNavigation = backStackEntry.arguments
                    ?.getString("autoPlayNav")
                    ?.toBooleanStrictOrNull() == true
                val restoreEntry = navController.previousBackStackEntry?.takeIf { previousEntry ->
                    shouldArmSourceSelectionRestore(
                        autoPlayNavigation = autoPlayNavigation,
                        previousRoute = previousEntry.destination.route
                    )
                }
                val returnedToStream = navController.popBackStack(Screen.Stream.route, inclusive = false)
                if (returnedToStream && restoreEntry != null) {
                    restoreEntry.savedStateHandle[SOURCE_SELECTION_RESTORE_STATE_KEY] = true
                }
                return returnedToStream
            }

            fun navigateFromPostPlay(
                recommendation: PostPlayRecommendation,
                playOnLoad: Boolean,
                manualSelection: Boolean = false
            ) {
                val returnToHomeOnBack = backStackEntry.arguments
                    ?.getString("returnToHomeOnBack")
                    ?.toBooleanStrictOrNull() == true
                val playbackRootRoute = postPlayRecommendationPopUpRoute(
                    navController.previousBackStackEntry?.destination?.route
                )
                navController.navigate(
                    Screen.Detail.createRoute(
                        itemId = recommendation.id,
                        itemType = recommendation.contentType,
                        addonBaseUrl = recommendation.sourceAddonBaseUrl,
                        returnToHomeOnBack = returnToHomeOnBack,
                        heroBackdropUrl = recommendation.backdrop,
                        playOnLoad = playOnLoad,
                        manualSelection = manualSelection
                    )
                ) {
                    popUpTo(playbackRootRoute) { inclusive = true }
                }
            }

            // Player glass stays static over decoded video (no live blur of the page).
            androidx.compose.runtime.CompositionLocalProvider(
                com.nuvio.tv.ui.v2.appearance.LocalV2PlaybackActive provides true
            ) {
            PlayerScreen(
                onBackPress = { currentVideoId, currentSeason, currentEpisode, autoPlayEnabled, playbackCompleted ->
                    val args = backStackEntry.arguments
                    val initialSeason = args?.getString("season")?.toIntOrNull()
                    val initialEpisode = args?.getString("episode")?.toIntOrNull()
                    val episodeChangedInPlace = (currentSeason != null || currentEpisode != null) &&
                        (currentSeason != initialSeason || currentEpisode != initialEpisode)
                    val returnToDetailOnBack = args?.getString("returnToDetailOnBack")
                        ?.toBooleanStrictOrNull() == true
                    val returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                        ?.toBooleanStrictOrNull() == true
                    val contentType = args?.getString("contentType").orEmpty()
                    val contentId = args?.getString("contentId").orEmpty()
                    val focusSeason = currentSeason ?: initialSeason
                    val focusEpisode = currentEpisode ?: initialEpisode
                    fun returnToDetail() {
                        val detailEntry = navController.currentBackStack.value
                            .lastOrNull {
                                val itemId = it.arguments?.getString("itemId").orEmpty()
                                val itemType = it.arguments?.getString("itemType").orEmpty()
                                it.destination.route?.startsWith("detail/") == true &&
                                    itemId == contentId &&
                                    (itemType.isBlank() || contentType.isBlank() || itemType.equals(contentType, ignoreCase = true))
                            }
                        if (detailEntry != null) {
                            detailEntry.savedStateHandle["returnFocusSeason"] = focusSeason
                            detailEntry.savedStateHandle["returnFocusEpisode"] = focusEpisode
                            navController.popBackStack(Screen.Detail.route, inclusive = false)
                        } else {
                            navController.navigate(
                                Screen.Detail.createRoute(
                                    itemId = contentId,
                                    itemType = contentType,
                                    addonBaseUrl = null,
                                    returnFocusSeason = focusSeason,
                                    returnFocusEpisode = focusEpisode,
                                    returnToHomeOnBack = returnToHomeOnBack,
                                    heroBackdropUrl = args?.getString("backdrop")
                                )
                            ) {
                                popUpTo(Screen.Player.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }

                    when {
                        playbackCompleted && contentId.isNotBlank() -> {
                            returnToDetail()
                        }
                        episodeChangedInPlace && autoPlayEnabled -> {
                            // autoplay moved to next episode — skip Stream, go to detail
                            if (returnToDetailOnBack && contentType.equals("series", ignoreCase = true) && contentId.isNotBlank()) {
                                returnToDetail()
                            } else if (
                                navController.previousBackStackEntry?.destination?.route
                                    ?.startsWith("stream/") == true
                            ) {
                                // Binge group reuse keeps the first episode's manual Stream screen
                                // below the player; drop it like the autoplay path does
                                navController.popBackStack(Screen.Stream.route, inclusive = true)
                                navController.currentBackStackEntry
                                    ?.takeIf { it.destination.route?.startsWith("detail/") == true }
                                    ?.savedStateHandle
                                    ?.let { state ->
                                        state["returnFocusSeason"] = focusSeason
                                        state["returnFocusEpisode"] = focusEpisode
                                    }
                            } else {
                                navController.popBackStack()
                            }
                        }
                        playerBackOpensCurrentEpisodeStreams(episodeChangedInPlace, autoPlayEnabled) -> {
                            // manual stream switch to next episode — go to Stream of current episode
                            val videoId = currentVideoId ?: args?.getString("videoId").orEmpty()
                            if (videoId.isNotBlank() && contentType.isNotBlank()) {
                                navController.navigate(
                                    Screen.Stream.createRoute(
                                        videoId = videoId,
                                        contentType = contentType,
                                        title = args?.getString("title").orEmpty(),
                                        poster = args?.getString("poster"),
                                        backdrop = args?.getString("backdrop"),
                                        logo = args?.getString("logo"),
                                        season = focusSeason,
                                        episode = focusEpisode,
                                        year = args?.getString("year"),
                                        contentId = contentId.takeIf { it.isNotBlank() },
                                        contentName = args?.getString("contentName"),
                                        manualSelection = true,
                                        returnToDetailOnBack = returnToDetailOnBack,
                                        returnToHomeOnBack = returnToHomeOnBack,
                                        profileId = args?.getString("profileId")?.toIntOrNull()
                                    )
                                ) {
                                    popUpTo(Screen.Stream.route) { inclusive = true }
                                    launchSingleTop = true
                                }
                            } else {
                                navController.popBackStack()
                            }
                        }
                        else -> {
                            val returnedToStream = popBackToStream()
                            if (!returnedToStream) {
                                if (returnToDetailOnBack && contentType.equals("series", ignoreCase = true) && contentId.isNotBlank()) {
                                    returnToDetail()
                                } else {
                                    navController.popBackStack()
                                }
                            }
                        }
                    }
                },
                onPlaybackEnded = { nextVideoId, nextSeason, nextEpisode, exitReason ->
                    val args = backStackEntry.arguments
                    val contentType = args?.getString("contentType").orEmpty()
                    val contentId = args?.getString("contentId").orEmpty()
                    val returnToDetailOnBack = args?.getString("returnToDetailOnBack")
                        ?.toBooleanStrictOrNull() == true
                    val returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                        ?.toBooleanStrictOrNull() == true
                    if (nextVideoId != null && nextSeason != null && nextEpisode != null) {
                        val route = Screen.Stream.createRoute(
                            videoId = nextVideoId,
                            contentType = contentType,
                            title = args?.getString("title").orEmpty(),
                            poster = args?.getString("poster"),
                            backdrop = args?.getString("backdrop"),
                            logo = args?.getString("logo"),
                            season = nextSeason,
                            episode = nextEpisode,
                            episodeName = null,
                            genres = null,
                            year = args?.getString("year"),
                            contentId = contentId.takeIf { it.isNotBlank() },
                            contentName = args?.getString("contentName"),
                            runtime = null,
                            returnToDetailOnBack = returnToDetailOnBack,
                            returnToHomeOnBack = returnToHomeOnBack,
                            profileId = args?.getString("profileId")?.toIntOrNull()
                        )
                        navController.navigate(route) {
                            popUpTo(Screen.Player.route) { inclusive = true }
                        }
                    } else {
                        if (exitReason == PlayerExitReason.StillWatchingPrompt) {
                            val detailEntry = navController.currentBackStack.value
                                .lastOrNull { it.destination.route?.startsWith("detail/") == true }
                            if (detailEntry != null) {
                                detailEntry.savedStateHandle["returnFocusSeason"] = null
                                detailEntry.savedStateHandle["returnFocusEpisode"] = null
                                val token = (detailEntry.savedStateHandle.get<Int>("heroRestoreToken") ?: 0) + 1
                                detailEntry.savedStateHandle["heroRestoreToken"] = token
                                navController.popBackStack(Screen.Detail.route, inclusive = false)
                            } else {
                                val contentId = args?.getString("contentId").orEmpty()
                                val contentType = args?.getString("contentType").orEmpty()
                                val returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                                    ?.toBooleanStrictOrNull() == true
                                if (contentId.isNotBlank()) {
                                    navController.navigate(
                                        Screen.Detail.createRoute(
                                            itemId = contentId,
                                            itemType = contentType,
                                            addonBaseUrl = null,
                                            returnToHomeOnBack = returnToHomeOnBack,
                                            heroBackdropUrl = args?.getString("backdrop")
                                        )
                                    ) {
                                        popUpTo(Screen.Player.route) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                } else {
                                    val poppedToStream = navController.popBackStack(Screen.Stream.route, inclusive = true)
                                    if (!poppedToStream) {
                                        navController.popBackStack()
                                    }
                                }
                            }
                        } else {
                            val contentId = args?.getString("contentId").orEmpty()
                            val contentType = args?.getString("contentType").orEmpty()
                            val returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                                ?.toBooleanStrictOrNull() == true
                            val focusSeason = args?.getString("season")?.toIntOrNull()
                            val focusEpisode = args?.getString("episode")?.toIntOrNull()
                            if (contentId.isNotBlank()) {
                                val detailEntry = navController.currentBackStack.value
                                    .lastOrNull {
                                        val itemId = it.arguments?.getString("itemId").orEmpty()
                                        val itemType = it.arguments?.getString("itemType").orEmpty()
                                        it.destination.route?.startsWith("detail/") == true &&
                                            itemId == contentId &&
                                            (itemType.isBlank() || contentType.isBlank() || itemType.equals(contentType, ignoreCase = true))
                                    }
                                if (detailEntry != null) {
                                    detailEntry.savedStateHandle["returnFocusSeason"] = focusSeason
                                    detailEntry.savedStateHandle["returnFocusEpisode"] = focusEpisode
                                    navController.popBackStack(Screen.Detail.route, inclusive = false)
                                } else {
                                    navController.navigate(
                                        Screen.Detail.createRoute(
                                            itemId = contentId,
                                            itemType = contentType,
                                            addonBaseUrl = null,
                                            returnFocusSeason = focusSeason,
                                            returnFocusEpisode = focusEpisode,
                                            returnToHomeOnBack = returnToHomeOnBack,
                                            heroBackdropUrl = args?.getString("backdrop")
                                        )
                                    ) {
                                        popUpTo(Screen.Player.route) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            } else {
                                val poppedToStream = navController.popBackStack(Screen.Stream.route, inclusive = true)
                                if (!poppedToStream) {
                                    navController.popBackStack()
                                }
                            }
                        }
                    }
                },
                onPlayRecommendation = { recommendation, manualSelection ->
                    navigateFromPostPlay(
                        recommendation = recommendation,
                        playOnLoad = true,
                        manualSelection = manualSelection
                    )
                },
                onOpenRecommendationDetails = { recommendation ->
                    navigateFromPostPlay(
                        recommendation = recommendation,
                        playOnLoad = false
                    )
                },
                onResumeTitle = { progress ->
                    val root = postPlayRecommendationPopUpRoute(navController.previousBackStackEntry?.destination?.route)
                    navController.navigate(
                        Screen.Stream.createRoute(
                            videoId = progress.videoId, contentType = progress.contentType,
                            title = progress.name, poster = progress.poster, backdrop = progress.backdrop,
                            logo = progress.logo, season = progress.season, episode = progress.episode,
                            episodeName = progress.episodeTitle, contentId = progress.contentId,
                            contentName = progress.name, returnToHomeOnBack = true,
                            returnToDetailOnBack = progress.contentType.equals("series", true)
                        )
                    ) { popUpTo(root) { inclusive = true } }
                },
                onOpenPartyMedia = ::openPartyMedia,
                onPlaybackErrorBack = {
                    val returnedToStream = popBackToStream()
                    if (!returnedToStream) {
                        val args = backStackEntry.arguments
                        val videoId = args?.getString("videoId").orEmpty()
                        val contentType = args?.getString("contentType").orEmpty()
                        val title = args?.getString("title").orEmpty()

                        if (videoId.isBlank() || contentType.isBlank() || title.isBlank()) {
                            navController.popBackStack()
                        } else {
                            val route = Screen.Stream.createRoute(
                                videoId = videoId,
                                contentType = contentType,
                                title = title,
                                poster = args?.getString("poster"),
                                backdrop = args?.getString("backdrop"),
                                logo = args?.getString("logo"),
                                season = args?.getString("season")?.toIntOrNull(),
                                episode = args?.getString("episode")?.toIntOrNull(),
                                episodeName = args?.getString("episodeTitle"),
                                genres = null,
                                year = args?.getString("year"),
                                contentId = args?.getString("contentId"),
                                contentName = args?.getString("contentName"),
                                runtime = null,
                                manualSelection = true,
                                returnToDetailOnBack = args?.getString("returnToDetailOnBack")
                                    ?.toBooleanStrictOrNull() == true,
                                returnToHomeOnBack = args?.getString("returnToHomeOnBack")
                                    ?.toBooleanStrictOrNull() == true,
                                profileId = args?.getString("profileId")?.toIntOrNull()
                            )

                            navController.navigate(route) {
                                popUpTo(Screen.Player.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                }
            )
            }
        }

        rootComposable(Screen.Search.route, cardExpand) { backStackEntry ->
            val searchViewModel: com.nuvio.tv.ui.screens.search.SearchViewModel =
                androidx.hilt.navigation.compose.hiltViewModel(backStackEntry)
            // Posters on this screen use the poster cache (when it is enabled).
            androidx.compose.runtime.CompositionLocalProvider(com.nuvio.tv.core.cache.LocalUsePosterCache provides true) {
                SearchScreen(
                    viewModel = searchViewModel,
                    onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                        val heroBackdrop = HeroBackdropState.consumeAndClear()
                        navController.navigate(
                            Screen.Detail.createRoute(
                                itemId = itemId,
                                itemType = itemType,
                                addonBaseUrl = addonBaseUrl,
                                heroBackdropUrl = heroBackdrop
                            )
                        )
                    },
                    onNavigateToSeeAll = { catalogId, addonId, type ->
                        navController.navigate(
                            Screen.CatalogSeeAll.createRoute(catalogId, addonId, type, fromSearch = true)
                        )
                    },
                    onOpenDiscover = { navController.navigate(Screen.Discover.route) }
                )
            }
        }

        rootComposable(Screen.Discover.route, cardExpand, withInset = discoverIsRoot) {
            // Posters on this screen use the poster cache (when it is enabled).
            androidx.compose.runtime.CompositionLocalProvider(com.nuvio.tv.core.cache.LocalUsePosterCache provides true) {
                DiscoverScreen(
                    showBuiltInHeader = !hideBuiltInHeaders && !(cinema && discoverIsRoot),
                    startInset = if (discoverIsRoot) LocalRootContentInset.current else 0.dp,
                    onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                        val heroBackdrop = HeroBackdropState.consumeAndClear()
                        navController.navigate(
                            Screen.Detail.createRoute(
                                itemId = itemId,
                                itemType = itemType,
                                addonBaseUrl = addonBaseUrl,
                                heroBackdropUrl = heroBackdrop
                            )
                        )
                    }
                )
            }
        }

        rootComposable(Screen.Library.route, cardExpand) {
            LibraryScreen(
                showBuiltInHeader = !hideBuiltInHeaders,
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl))
                },
                onNavigateToCatalogSeeAll = { catalogId, addonId, type ->
                    navController.navigate(Screen.CatalogSeeAll.createRoute(catalogId, addonId, type))
                },
                onCloudPlaybackResolved = { info ->
                    val filename = info.filename ?: info.file.name
                    navController.navigate(
                        Screen.Player.createRoute(
                            streamUrl = info.url,
                            title = filename,
                            streamName = filename,
                            contentType = "cloud",
                            contentName = info.item.name,
                            videoId = "${info.item.stableKey}:${info.file.stableKey}",
                            season = 1,
                            episode = info.sequenceIndex + 1,
                            episodeTitle = filename,
                            filename = filename,
                            videoSize = info.videoSizeBytes,
                            addonName = info.item.providerName,
                            streamDescription = info.item.name,
                            cloudSessionToken = info.sessionToken
                        )
                    )
                }
            )
        }

        rootComposable(com.nuvio.tv.ui.screens.calendar.RELEASE_CALENDAR_ROUTE, cardExpand) {
            com.nuvio.tv.ui.screens.calendar.ReleaseCalendarScreen(
                showBuiltInHeader = !hideBuiltInHeaders,
                onNavigateToDetail = { itemId, itemType, addonBaseUrl, season, episode ->
                    navController.navigate(
                        Screen.Detail.createRoute(
                            itemId = itemId,
                            itemType = itemType,
                            addonBaseUrl = addonBaseUrl,
                            returnFocusSeason = season,
                            returnFocusEpisode = episode
                        )
                    )
                }
            )
        }

        rootComposable(com.nuvio.tv.reshaped.livetv.LIVE_TV_ROUTE, cardExpand) {
            com.nuvio.tv.ui.reshaped.livetv.LiveTvScreen(onPlay = { navController.navigate(it) }, showBuiltInHeader = !hideBuiltInHeaders)
        }

        rootComposable(Screen.Settings.route, cardExpand) {
            SettingsLook {
                com.nuvio.tv.ui.screens.settings.SettingsBackdrop {
                    SettingsScreen(
                        showBuiltInHeader = !hideBuiltInHeaders,
                        onNavigateToAddons = { navController.navigate(Screen.AddonManager.route) },
                        onNavigateToPlugins = { navController.navigate(Screen.Plugins.route) },
                        onNavigateToAuthQrSignIn = { navController.navigate(Screen.AuthQrSignIn.route) },
                        onNavigateToManageProfiles = { navController.navigate(Screen.ManageProfiles.route) },
                        onNavigateToSupportersContributors = {
                            navController.navigate(Screen.SupportersContributors.route)
                        },
                        onNavigateToLicensesAttributions = {
                            navController.navigate(Screen.LicensesAttributions.route)
                        },
                        onNavigateToWatchParty = { navController.navigate(Screen.WatchParty.createRoute()) }
                    )
                }
            }
        }

        composable(
            route = Screen.WatchParty.route,
            arguments = listOf(
                navArgument("code") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) { backStackEntry ->
            PartyScreen(
                initialCode = backStackEntry.arguments?.getString("code").orEmpty(),
                onBackPress = { navController.popBackStack() },
                onWatch = ::openPartyMedia
            )
        }

        composable(Screen.ManageProfiles.route) {
            ProfileSelectionScreen(
                onProfileSelected = {},
                screenMode = ProfileSelectionMode.Management,
                onBackPress = { navController.popBackStack() }
            )
        }

        composable(Screen.Tracking.route) {
            SettingsLook {
                TrackingSettingsScreen(
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.TmdbSettings.route) {
            SettingsLook {
                TmdbSettingsScreen(
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.ThemeSettings.route) {
            SettingsLook {
                ThemeSettingsScreen(
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.PlaybackSettings.route) {
            SettingsLook {
                PlaybackSettingsScreen(
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.About.route) {
            AboutScreen(
                onBackPress = { navController.popBackStack() },
                onNavigateToSupportersContributors = {
                    navController.navigate(Screen.SupportersContributors.route)
                },
                onNavigateToLicensesAttributions = {
                    navController.navigate(Screen.LicensesAttributions.route)
                }
            )
        }

        if (AppFeaturePolicy.supportNuvioEnabled) {
            composable(Screen.SupportersContributors.route) {
                SupportersContributorsScreen(
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.LicensesAttributions.route) {
            LicensesAttributionsScreen(
                onBackPress = { navController.popBackStack() }
            )
        }

        composable(Screen.AddonManager.route) {
            AddonManagerScreen(
                showBuiltInHeader = !hideBuiltInHeaders,
                onBackPress = { navController.popBackStack() },
                onNavigateToCatalogOrder = { navController.navigate(Screen.CatalogOrder.route) },
                onNavigateToCollections = { navController.navigate(Screen.Collections.route) }
            )
        }

        composable(Screen.CatalogOrder.route) {
            CatalogOrderScreen(
                onBackPress = { navController.popBackStack() }
            )
        }

        composable(Screen.Collections.route) {
            com.nuvio.tv.ui.screens.collection.CollectionManagementScreen(
                onNavigateToEditor = { collectionId ->
                    navController.navigate(Screen.CollectionEditor.createRoute(collectionId))
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Screen.CollectionEditor.route,
            arguments = listOf(
                navArgument("collectionId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) {
            com.nuvio.tv.ui.screens.collection.CollectionEditorScreen(
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Screen.FolderDetail.route,
            arguments = listOf(
                navArgument("collectionId") { type = NavType.StringType },
                navArgument("folderId") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            Box(Modifier.underCard(cardExpand, backStackEntry.id)) {
                com.nuvio.tv.ui.screens.collection.FolderDetailScreen(
                    onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                        val heroBackdrop = HeroBackdropState.consumeAndClear()
                        navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl, heroBackdropUrl = heroBackdrop))
                    },
                    onBack = { navController.popBackStack() }
                )
            }
        }

        if (AppFeaturePolicy.pluginsEnabled) {
            composable(Screen.Plugins.route) {
                PluginScreen(
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(Screen.Account.route) {
            AuthQrSignInScreen(
                onBackPress = { navController.popBackStack() }
            )
        }

        composable(Screen.AuthSignIn.route) {
            AuthQrSignInScreen(
                onBackPress = { navController.popBackStack() }
            )
        }

        composable(Screen.AuthQrSignIn.route) {
            AuthQrSignInScreen(
                onBackPress = { navController.popBackStack() }
            )
        }

        composable(Screen.LayoutSettings.route) {
            SettingsLook {
                LayoutSettingsScreen(
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(
            route = Screen.CatalogSeeAll.route,
            arguments = listOf(
                navArgument("catalogId") { type = NavType.StringType },
                navArgument("addonId") { type = NavType.StringType },
                navArgument("type") { type = NavType.StringType },
                navArgument("collectionColour") { type = NavType.IntType; defaultValue = -1 },
                navArgument("fromSearch") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { backStackEntry ->
            val catalogId = backStackEntry.arguments?.getString("catalogId") ?: ""
            val addonId = backStackEntry.arguments?.getString("addonId") ?: ""
            val type = backStackEntry.arguments?.getString("type") ?: ""
            val fromSearch = backStackEntry.arguments?.getBoolean("fromSearch") ?: false
            if (ServerCatalog.isServerAddonId(addonId) && !fromSearch) {
                ServerCatalogDestination(navController, backStackEntry)
                return@composable
            }

            // When coming from search, get the SearchViewModel from the Search back stack entry
            // so we share the same data (existing results + pagination)
            val searchBackStackEntry = androidx.compose.runtime.remember(fromSearch) {
                if (fromSearch) {
                    try { navController.getBackStackEntry(Screen.Search.route) } catch (_: Exception) { null }
                } else null
            }
            val searchViewModel: com.nuvio.tv.ui.screens.search.SearchViewModel? =
                if (searchBackStackEntry != null) {
                    androidx.hilt.navigation.compose.hiltViewModel<com.nuvio.tv.ui.screens.search.SearchViewModel>(searchBackStackEntry)
                } else null
            val homeBackStackEntry = androidx.compose.runtime.remember {
                try { navController.getBackStackEntry(Screen.Home.route) } catch (_: Exception) { null }
            }
            val homeViewModel: com.nuvio.tv.ui.screens.home.HomeViewModel =
                if (homeBackStackEntry != null) {
                    androidx.hilt.navigation.compose.hiltViewModel(homeBackStackEntry)
                } else {
                    androidx.hilt.navigation.compose.hiltViewModel(backStackEntry)
                }

            Box(Modifier.underCard(cardExpand, backStackEntry.id)) {
                CatalogSeeAllScreen(
                    collectionColour = backStackEntry.arguments?.getInt("collectionColour", -1) ?: -1,
                    catalogId = catalogId,
                    addonId = addonId,
                    type = type,
                    searchViewModel = searchViewModel,
                    viewModel = homeViewModel,
                    onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                        navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl))
                    },
                    onBackPress = { navController.popBackStack() }
                )
            }
        }

        composable(
            route = Screen.CastDetail.route,
            arguments = listOf(
                navArgument("personId") { type = NavType.StringType },
                navArgument("personName") { type = NavType.StringType },
                navArgument("preferCrew") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) {
            CastDetailScreen(
                onBackPress = { navController.popBackStack() },
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl))
                }
            )
        }

        composable(
            route = Screen.TmdbEntityBrowse.route,
            arguments = listOf(
                navArgument("entityKind") { type = NavType.StringType },
                navArgument("entityId") { type = NavType.IntType },
                navArgument("entityName") { type = NavType.StringType },
                navArgument("sourceType") {
                    type = NavType.StringType
                    defaultValue = "tv"
                }
            )
        ) {
            TmdbEntityBrowseScreen(
                onBackPress = { navController.popBackStack() },
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    navController.navigate(Screen.Detail.createRoute(itemId, itemType, addonBaseUrl))
                }
            )
        }
    }
}

// Cinema: a title over the page it was opened from. The page underneath stays whole, so the
// screen never dips to the page colour in between; the title rises in from a little smaller
// and, going back, sinks away again while the page settles back from a little larger.
private const val TITLE_BLEND_IN_MS = 340
private const val TITLE_BLEND_DELAY_MS = 40
private const val TITLE_BLEND_OUT_MS = 300
private const val TITLE_RETURN_MS = 420

// Cinema: the streams over the page Play was pressed on. That page stays whole and still while its
// blurred artwork comes up over it; the results follow once the picture has settled.
private const val STREAM_BLEND_IN_MS = 300
private const val STREAM_BLEND_DELAY_MS = 30
private const val STREAM_BLEND_OUT_MS = 280

private val StreamBlendIn: EnterTransition = fadeIn(tween(STREAM_BLEND_IN_MS, STREAM_BLEND_DELAY_MS))
private val StreamBlendHold: ExitTransition =
    fadeOut(tween(STREAM_BLEND_IN_MS + STREAM_BLEND_DELAY_MS), targetAlpha = 1f)
private val StreamBlendOut: ExitTransition = fadeOut(tween(STREAM_BLEND_OUT_MS, STREAM_BLEND_DELAY_MS))

private val CardShelfExit: ExitTransition = fadeOut(tween(durationMillis = 1, delayMillis = 360))
private val CardPageHold: ExitTransition = fadeOut(tween(450), targetAlpha = 1f)

private val LibraryFadeIn: EnterTransition = fadeIn(CinemaTokens.libraryFade)
private val LibraryFadeOut: ExitTransition = fadeOut(CinemaTokens.libraryFade)
private val PlayerFadeIn: EnterTransition = fadeIn(CinemaTokens.playerFade)
private val PlayerFadeOut: ExitTransition = fadeOut(CinemaTokens.playerFade)

private val TitleBlendHold: ExitTransition =
    fadeOut(tween(TITLE_BLEND_IN_MS + TITLE_BLEND_DELAY_MS), targetAlpha = 1f)

private val TitleBlendIn: EnterTransition =
    fadeIn(tween(TITLE_BLEND_IN_MS, TITLE_BLEND_DELAY_MS, CinemaTokens.easeOut)) +
        scaleIn(tween(TITLE_BLEND_IN_MS + 80, TITLE_BLEND_DELAY_MS, com.nuvio.tv.ui.screens.detail.CinemaPageEasing), initialScale = 0.96f)

private val TitleBlendOut: ExitTransition =
    fadeOut(tween(TITLE_BLEND_OUT_MS, easing = CinemaTokens.easeOut)) +
        androidx.compose.animation.scaleOut(tween(TITLE_BLEND_OUT_MS, easing = CinemaTokens.easeOut), targetScale = 0.96f)

/** The page is built under the title, already in place, and only settles back while it is uncovered. */
private val TitleBlendReturn: EnterTransition =
    scaleIn(tween(TITLE_RETURN_MS, easing = com.nuvio.tv.ui.screens.detail.CinemaPageEasing), initialScale = 1.03f)

/** Cinema pages fade through: the old one leaves quickly, the new one settles in from 98%. */
private fun pageEnter(cinema: Boolean): EnterTransition = if (cinema && com.nuvio.tv.ui.screens.detail.CinemaShelf.paging) {
    EnterTransition.None
} else if (cinema) {
    CinemaPageEnter
} else {
    PageFadeIn
}

private fun pageExit(cinema: Boolean): ExitTransition =
    if (cinema && com.nuvio.tv.ui.screens.detail.CinemaShelf.paging) ExitTransition.None
    else if (cinema) CinemaPageExit
    else PageFadeOut

private val CinemaPageEnter: EnterTransition =
    fadeIn(tween(300, delayMillis = 60)) +
        androidx.compose.animation.scaleIn(tween(300, delayMillis = 60), initialScale = 0.98f)
private val CinemaPageExit: ExitTransition = fadeOut(animationSpec = tween(150))
private val PageFadeIn: EnterTransition = fadeIn(animationSpec = tween(NuvioMotion.tokens.durations.medium))
private val PageFadeOut: ExitTransition = fadeOut(animationSpec = tween(NuvioMotion.tokens.durations.medium))

/** Settings keep the Modern layout's page even while the Cinema home layout is selected. */
@Composable
private fun SettingsLook(content: @Composable () -> Unit) {
    CompositionLocalProvider(com.nuvio.tv.ui.theme.LocalCinemaStyle provides false, content = content)
}
