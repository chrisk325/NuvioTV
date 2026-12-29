package com.nuvio.tv

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.StrictMode
import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.nuvio.tv.core.image.CustomPosterFallbackInterceptor
import com.nuvio.tv.core.image.HardwareBitmapSettingInterceptor
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.gif.GifDecoder
import coil3.gif.AnimatedImageDecoder
import coil3.svg.SvgDecoder
import coil3.request.crossfade
import coil3.request.allowHardware
import coil3.request.allowRgb565
import coil3.bitmapFactoryMaxParallelism

import okio.Path.Companion.toOkioPath
import com.nuvio.tv.core.cache.AppImageLoaderComponents
import com.nuvio.tv.core.cache.CacheSettingsRepository
import com.nuvio.tv.core.cache.ContentCacheStrategy
import com.nuvio.tv.core.diagnostics.SentryInitializer
import com.nuvio.tv.core.image.StaleWhileRevalidateCacheStrategy
import com.nuvio.tv.core.runtime.PluginRuntimeHooks
import com.nuvio.tv.core.sync.StartupSyncService
import com.nuvio.tv.core.sync.androidtv.AndroidTvChannelSyncService
import com.nuvio.tv.core.network.NoDelaySocketFactory
import com.nuvio.tv.core.network.imageConnections
import com.nuvio.tv.core.network.imageNetworkFetcherFactory
import com.nuvio.tv.data.local.ImagePerformancePreferences
import com.nuvio.tv.data.local.SentrySettingsDataStore
import com.nuvio.tv.data.mediaserver.ServerUserStateProjection
import com.nuvio.tv.data.mediaserver.plex.PlexArtworkInterceptor
import com.nuvio.tv.data.mediaserver.plex.PlexArtworkSigner
import com.nuvio.tv.data.mediaserver.silo.SiloArtworkInterceptor
import com.nuvio.tv.data.mediaserver.silo.SiloArtworkRefresher
import com.nuvio.tv.data.simkl.SimklAnimeIdPreferenceHolder
import com.nuvio.tv.ui.screens.settings.MemoryBudget
import dagger.hilt.android.HiltAndroidApp
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class NuvioApplication : Application(), SingletonImageLoader.Factory {

    @Inject lateinit var startupSyncService: StartupSyncService
    @Inject lateinit var androidTvChannelSyncService: AndroidTvChannelSyncService
    @Inject lateinit var sentrySettingsDataStore: SentrySettingsDataStore
    @Inject lateinit var imagePerformancePreferences: ImagePerformancePreferences
    @Inject lateinit var simklAnimeIdPreferenceHolder: SimklAnimeIdPreferenceHolder
    @Inject lateinit var serverUserStateProjection: ServerUserStateProjection
    @Inject lateinit var libraryStatusAutomation: com.nuvio.tv.data.repository.LibraryStatusAutomation
    @Inject lateinit var detailsPrefetcher: com.nuvio.tv.ui.screens.detail.DetailsPrefetcher
    @Inject lateinit var plexArtworkSigner: PlexArtworkSigner
    @Inject lateinit var siloArtworkRefresher: SiloArtworkRefresher
    @Inject lateinit var aioMetadataBootstrap: com.nuvio.tv.core.aiometadata.AioMetadataBootstrap
    // Injected so the user's own TMDB key is loaded at startup, before any TMDB request.
    @Inject lateinit var tmdbSettingsDataStore: com.nuvio.tv.data.local.TmdbSettingsDataStore

    companion object {
        /**
         * Shared cookie jar for CloudStream extension HTTP requests.
         * Accessible so the player's OkHttpClient can share cookies
         * obtained during scraping (e.g., session tokens needed for playback).
         */
        val extensionCookieJar: CookieJar = object : CookieJar {
            private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val hostCookies = store[url.host] ?: return emptyList()
                synchronized(hostCookies) {
                    return hostCookies.filter { cookie ->
                        cookie.expiresAt > System.currentTimeMillis()
                    }
                }
            }

            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                val hostCookies = store.getOrPut(url.host) { mutableListOf() }
                synchronized(hostCookies) {
                    cookies.forEach { newCookie ->
                        hostCookies.removeAll { it.name == newCookie.name }
                        hostCookies.add(newCookie)
                    }
                }
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        // Before super.onCreate(): Hilt creates injected services there, and the budget is read once.
        MemoryBudget.init(this)
        // First, while no other thread reads the environment: libass keeps its font cache under
        // $TMPDIR, which older Android leaves unset (then every playback rescans system fonts).
        com.nuvio.tv.core.player.libass.LibassCaches.ensureTempDir(this)
        // Device-wide content cache settings are read synchronously by the image and network
        // pipelines, so load them before anything can make a request.
        CacheSettingsRepository.initialize(this)
        com.nuvio.tv.core.network.AppUserAgentRepository.initialize(this)
        super.onCreate()
        // Most catalogs and posters come from these, so the first Home row does not wait for DNS.
        com.nuvio.tv.core.network.FastDns.shared.prefetch(listOf("api.themoviedb.org", "image.tmdb.org"))
        // The built-in AIOMetadata addon's settings and HTTP, before any screen asks for addons.
        aioMetadataBootstrap.start()
        // AIOStreams on this device (Full builds), started again if it was left on.
        com.nuvio.tv.core.aiostreams.local.LocalAioStreams.initialize(this)
        com.nuvio.tv.ui.screens.player.seekpreview.SeekPreviewAndroid.initialize(this)
        registerActivityLifecycleCallbacks(com.nuvio.tv.core.usenet.UsenetAppLifecycle())
        SentryInitializer.start(this, sentrySettingsDataStore)
        PluginRuntimeHooks.onApplicationCreate(this)
        androidTvChannelSyncService.start()
        serverUserStateProjection.start()
        libraryStatusAutomation.start()
        com.nuvio.tv.ui.screens.detail.DetailsPrefetch.install(detailsPrefetcher)
        // Builds libass's font cache in the background if there's none yet, so the first ASS
        // playback doesn't scan every system font before its first subtitle.
        com.nuvio.tv.core.player.libass.LibassCaches.warmUpInBackground(this)
        // Load locale synchronously so it's available before Activity.attachBaseContext.
        // SharedPreferences reads are fast (cached in memory after first access).
        val tag = getSharedPreferences("app_locale", Context.MODE_PRIVATE)
            .getString("locale_tag", null)
        LocaleCache.localeTag = tag ?: ""
    }

    // Idle parallel-download chunk buffers are native memory nothing is using; free them when the
    // system asks. Chunks a playback still holds are untouched, so this never interrupts playback.
    @Suppress("DEPRECATION")
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            com.nuvio.tv.ui.screens.player.ParallelRangeDataSource.trimIdleBuffers()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun newImageLoader(context: android.content.Context): ImageLoader {
        val imageOkHttpClient by lazy {
            OkHttpClient.Builder()
                .imageConnections()
                .socketFactory(NoDelaySocketFactory)
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                // A connection that stalls is given up on above. One that is only slow gets the time to
                // finish: large artwork cut off half way starts from nothing the next time.
                .callTimeout(30, TimeUnit.SECONDS)
                .addInterceptor(PlexArtworkInterceptor { if (::plexArtworkSigner.isInitialized) plexArtworkSigner else null })
                .addNetworkInterceptor(PlexArtworkInterceptor.Token { if (::plexArtworkSigner.isInitialized) plexArtworkSigner else null })
                .addInterceptor(SiloArtworkInterceptor({ if (::siloArtworkRefresher.isInitialized) siloArtworkRefresher else null }))
                .addInterceptor(com.nuvio.tv.core.network.AppUserAgentInterceptor())
                .addInterceptor { chain ->
                    try {
                        chain.proceed(chain.request())
                    } catch (e: java.net.SocketTimeoutException) {
                        chain.withConnectTimeout(3, TimeUnit.SECONDS)
                            .withReadTimeout(4, TimeUnit.SECONDS)
                            .proceed(chain.request())
                    }
                }
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        val imageLoaderRef: () -> ImageLoader = { SingletonImageLoader.get(this) }

        // One network fetcher (and HTTP client) shared by the app loader and the content cache
        // loaders. Requests made through a content cache loader keep their own refresh interval;
        // every other request keeps the stale-while-revalidate behaviour.
        val networkFetcherFactory = imageNetworkFetcherFactory(
            callFactory = { imageOkHttpClient },
            cacheStrategy = {
                ContentCacheStrategy(
                    StaleWhileRevalidateCacheStrategy(
                        revalidationClient = { imageOkHttpClient },
                        imageLoaderProvider = imageLoaderRef,
                    )
                )
            },
        )
        val addAppImageComponents: ComponentRegistry.Builder.() -> Unit = {
            add(HardwareBitmapSettingInterceptor { imagePerformancePreferences.hardwareBitmapsEnabled })
            add(CustomPosterFallbackInterceptor())
            if (Build.VERSION.SDK_INT >= 28) {
                add(AnimatedImageDecoder.Factory())
            } else {
                add(GifDecoder.Factory())
            }
            add(SvgDecoder.Factory())
            add(networkFetcherFactory)
        }
        AppImageLoaderComponents.register(addAppImageComponents)

        return ImageLoader.Builder(this)
            .components(addAppImageComponents)
            .memoryCache {
                val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val memoryInfo = ActivityManager.MemoryInfo()
                activityManager.getMemoryInfo(memoryInfo)
                val totalRamMb = memoryInfo.totalMem / (1024 * 1024)
                // Low-RAM devices (≤2GB): use 0.15 — larger cache reduces GC pressure
                // from rapid bitmap eviction during scrolling.
                // Mid-range devices (≤3GB): use 0.20 for decent image caching.
                // Normal devices (>3GB): use 0.25 for snappy image loading.
                val cachePercent = when {
                    totalRamMb <= 2048 -> 0.15
                    totalRamMb <= 3072 -> 0.20
                    else -> 0.25
                }
                // maxSizePercent takes the share of largeMemoryClass under largeHeap (512 MB on
                // 1 GB TVs, ~77 MB of bitmaps), so when MemoryBudget sizes from a smaller heap on
                // such a TV the cache takes its share from that heap too.
                val budgetHeapBytes = MemoryBudget.heapMb * 1024L * 1024L
                val builder = MemoryCache.Builder()
                if (budgetHeapBytes < Runtime.getRuntime().maxMemory()) {
                    builder.maxSizeBytes((budgetHeapBytes * cachePercent).toLong())
                } else {
                    builder.maxSizePercent(context, cachePercent)
                }
                builder.build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(200L * 1024 * 1024)
                    .build()
            }
            .crossfade(false)
            .precision(coil3.size.Precision.INEXACT)
            .allowHardware(false)
            .allowRgb565(imagePerformancePreferences.rgb565Enabled)
            // Most TVs have four cores, and drawing a scroll needs two of them.
            .bitmapFactoryMaxParallelism(2)
            .build()
    }
}
