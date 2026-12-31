# KuvioTV for Apple TV (tvOS)

A native SwiftUI tvOS app built on the Kotlin Multiplatform core in [`../shared`](../shared).

```
shared/   Kotlin Multiplatform: models, Stremio add-on protocol, add-on/catalog/meta/stream/search
          repositories, watch progress + library storage. Targets: jvm, tvosArm64, tvosSimulatorArm64.
          Ships to Swift as NuvioShared.xcframework.
tvos/     SwiftUI app (XcodeGen spec) that uses NuvioShared.
```

## What's ported

| Area | Apple TV implementation |
| --- | --- |
| Add-ons | Install (URL / `stremio://`), enable, reorder, remove, cached manifests; Cinemeta + OpenSubtitles defaults. |
| Home | The Android layouts — **Cinema** (default: full-screen hero, rankings, feature cards, moods, genres), **Modern** (focus-driven hero + landscape rows), **Classic** (hero carousel + poster rows over a focus backdrop), **Grid** (sectioned poster grids) — hero sources, catalog rows (hideable), paging, "See all" with genre filters, Continue Watching (optionally straight on to the episode's streams), Upcoming (all of the library), Jellyfin/Emby library rows. |
| Search | Every add-on search catalog in parallel. On the Cinema layout: letters beside the results, suggestions, browse by genre and mood, recent searches. |
| Details | Add-on meta (Android candidate rules), TMDB enrichment (logo, cast/crew photos, person pages, collections, "More like this", certification), MDBList ratings, seasons/episodes, watched marks, trailers (playing silently over the artwork, with an unmute button), looping theme music. |
| Streams | Add-ons in parallel, embedded streams, Jellyfin/Emby copies, debrid cache badges, auto-play regex. |
| Player | **mpv (MPVKit)**: MKV and every FFmpeg codec, **libass** ASS/SSA, audio/subtitle tracks, add-on subtitles (OpenSubtitles…), subtitle style/size/position/delay, audio delay, speed, resume, skip intro/recap/credits (IntroDB, AniSkip), auto-next episode with binge-group matching, HDR/DV passthrough, Match Content (frame rate + dynamic range). Pause screen as on Android: slow scenes or the title's details, and who is in the paused scene (XrayDB, in every engine). Apple's AVPlayer selectable in Settings. |
| AetherEngine | Second built-in engine (Settings ▸ Player ▸ Video engine), with the same player screen and controls as mpv, for movies, series and Live TV: [AetherEngine](https://github.com/superuser404notfound/AetherEngine) 7.84.0 (LGPL-3.0 with an App Store exception) with every optional component on (TrueHD Atmos / DTS:X heights, Dolby Vision Profile 7 FEL). Plays through Apple's own pipeline where it can (Dolby Vision, HDR10+, Atmos, Match Content handled by the engine) and decodes the rest with its own FFmpeg (AV1, VC-1, WMV, RealMedia, PGS/DVB/DVD subtitles…). Extra settings: Atmos / DTS:X height rendering, audio passthrough, night mode, stereo downmix, upscaling (anime upscaler too), HDR10 tone mapping, Live TV rewind. Linked through `tvos/Packages/NuvioAether`, a dynamic framework, so its FFmpeg stays apart from MPVKit's. Needs tvOS 17.4. |
| Debrid | Torbox, Premiumize (device code or API key), Real-Debrid (API key): torrent / clientResolve streams resolved to direct links, cache checks. |
| Accounts | Nuvio account (QR or email): add-ons, library, progress and watched history synced with the Android app. "Mark as watched at" (50–100 %, default 90) in Settings > Player. Trakt (scrobble, history, progress, watchlist), Simkl, AniList. |
| Usenet | Android's built-in Usenet: the Go engine ([nuvio-usenet-engine](https://github.com/chrisk325/nuvio-usenet-engine), GPL-3.0, with AGPL-3.0 PAR2 repair parts) built in CI as a tvOS static library and run in-process; NNTP providers and Newznab indexers (priorities, fallback search, hide repeated releases, caps/cooldown/quota handling, Keychain credentials), "Built-in Usenet" results with UNAVAILABLE / AVAILABLE / SEASON PACK labels, add-on NZB streams, automatic fallback, prepare first result, engine tuning, separate search / download User-Agents (also per indexer, with per-indexer categories and request timeout), Test provider / indexer, Tune connections, set up from phone (QR), statistics, indexer proxy (HTTP / SOCKS5) for searches and NZB downloads, rebuild from PAR2 (playback waits for the repair), RemuxDB media info. Torznab (Jackett / Prowlarr) torrent indexers, searched like Usenet indexers and played through the debrid service, with "Only cached torrents". |
| Live TV | M3U, Xtream Codes, Stalker portals; XMLTV guide (gzip too), now/next, per-channel guide, catch-up, favourites, recents, ▲/▼ channel zapping. |
| Other | Profiles with PIN, release calendar, library (local + Trakt watchlist), settings for everything above. |

## Not ported

- **Plugins**: local JS scrapers and CloudStream extensions are intentionally not included.
- **Torrent streaming** (no torrent engine; use debrid).
- Android-only player internals with no tvOS equivalent: ExoPlayer extractors, DV5→HDR10 GL tone mapper, NEON libass blending, ffmpeg downmix module, tunneling. mpv + tvOS handle these areas their own way.
- Smaller items not done yet: seek-bar thumbnails, watch party, ambient/screensaver mode, theme/layout variants, phone-assisted setup page (the iPhone keyboard works for typing), in-app updater (not applicable on tvOS), Supabase avatars/membership extras.

## Build

CI (`.github/workflows/tvos-build.yml`) runs on the `xcode-27` runner (override with the repository
variables `TVOS_RUNNER` / `XCODE_DEVELOPER_DIR`), takes API keys from the `LOCAL_PROPERTIES_BASE64`
(or `NUVIO_LOCAL_PROPERTIES_BASE64`) secret, and uploads:
`NuvioTV-tvOS-simulator` (`.app` for the Apple TV simulator) and `NuvioTV-tvOS-unsigned-ipa`.

Locally on a Mac (Xcode 16+, JDK 17):

```sh
./gradlew -p shared jvmTest assembleNuvioSharedReleaseXCFramework
brew install xcodegen
tvos/scripts/write-secrets.sh local.properties   # optional: TMDB/Trakt/Simkl/… keys
cd tvos && xcodegen generate && open NuvioTV.xcodeproj
```

Pick your team under *Signing & Capabilities* to run on a real Apple TV.

After changing Kotlin code, rebuild the XCFramework (the Xcode project links the prebuilt
`shared/build/XCFrameworks/release/NuvioShared.xcframework`).

## Installing the unsigned IPA

The CI IPA is unsigned. Re-sign it with your own Apple ID / developer certificate
(e.g. Xcode, Sideloadly or AltStore-style tools that support tvOS) before installing on an Apple TV.

## Swift interop notes

- Kotlin `suspend` functions are `async throws` in Swift and must be called from the main actor.
- Observations (`observeAddons`, `loadStreams`, …) take callbacks and return a `CoreSubscription`; call `cancel()`.
- Kotlin `description` properties appear as `description_`; Kotlin `Stream` is `AddonStream` in Swift
  (see `AppModel.swift`) to avoid clashing with `Foundation.Stream`.
