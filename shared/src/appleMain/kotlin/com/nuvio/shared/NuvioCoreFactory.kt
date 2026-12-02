package com.nuvio.shared

import com.nuvio.shared.storage.UserDefaultsStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import kotlinx.coroutines.Dispatchers
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData

internal actual fun platformHttpClient(): HttpClient = HttpClient(Darwin) {
    engine {
        configureRequest {
            // Stream lists ("…/stream/{type}/{id}.json") are never answered from the URL cache:
            // add-ons send cache headers for them, which kept an old list for minutes.
            if (URL?.path?.contains("/stream/") == true) {
                setCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
            }
        }
    }
}

/** Swift: `NuvioCoreFactoryKt.createNuvioCore()` – UserDefaults storage, main-thread callbacks. */
fun createNuvioCore(config: NuvioConfig): NuvioCore {
    val device = UserDefaultsStore(prefix = "nuvio.device.")
    val profile = com.nuvio.shared.settings.ProfileStore(device).lastProfileIndex
    return createNuvioCoreForProfile(config, profile)
}

/** Profile 1 keeps the original "nuvio." keys so existing data stays where it was. */
fun createNuvioCoreForProfile(config: NuvioConfig, profileIndex: Int): NuvioCore {
    val device = UserDefaultsStore(prefix = "nuvio.device.")
    // The app-wide User-Agent (device-wide, like on Android) before anything makes a request.
    com.nuvio.shared.network.AppUserAgent.initialize(device)
    com.nuvio.shared.settings.ProfileStore(device).lastProfileIndex = profileIndex
    return NuvioCore(
        store = UserDefaultsStore(prefix = if (profileIndex == 1) "nuvio." else "nuvio.p$profileIndex."),
        httpClient = createHttpClient(),
        dispatcher = Dispatchers.Main,
        config = config,
        profileIndex = profileIndex,
        deviceStore = device,
        cacheStore = com.nuvio.shared.storage.CachesFileStore(if (profileIndex == 1) "nuvio-cache" else "nuvio-cache-p$profileIndex")
    )
}
