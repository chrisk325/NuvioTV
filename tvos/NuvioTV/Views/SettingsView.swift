import SwiftUI
import NuvioShared

/// SwiftUI bindings over the Kotlin AppSettings properties.
@MainActor
final class SettingsBinder: ObservableObject {
    let settings: AppSettings
    init(_ settings: AppSettings) { self.settings = settings }

    func bind<T>(_ get: @escaping (AppSettings) -> T, _ set: @escaping (AppSettings, T) -> Void) -> Binding<T> {
        Binding(
            get: { get(self.settings) },
            set: { value in
                set(self.settings, value)
                self.objectWillChange.send()
            }
        )
    }
}

/// Settings categories, shown in the sidebar (tvOS Settings-app style two-pane layout).
enum SettingsCategory: String, CaseIterable, Identifiable {
    case profiles, appearance, player, subtitles, home, metadata, accounts, debrid, usenet, servers, about

    var id: String { rawValue }

    var title: String {
        switch self {
        case .profiles: return "Profiles"
        case .appearance: return "Appearance"
        case .player: return "Player"
        case .subtitles: return "Subtitles"
        case .home: return "Home"
        case .metadata: return "Metadata"
        case .accounts: return "Accounts"
        case .debrid: return "Debrid"
        case .usenet: return "Usenet"
        case .servers: return "Media servers"
        case .about: return "About"
        }
    }

    var icon: String {
        switch self {
        case .profiles: return "person.2.fill"
        case .appearance: return "paintbrush.fill"
        case .player: return "play.rectangle.fill"
        case .subtitles: return "captions.bubble.fill"
        case .home: return "house.fill"
        case .metadata: return "info.circle.fill"
        case .accounts: return "person.crop.circle.badge.checkmark"
        case .debrid: return "bolt.fill"
        case .usenet: return "antenna.radiowaves.left.and.right"
        case .servers: return "server.rack"
        case .about: return "questionmark.circle.fill"
        }
    }

    var summary: String {
        switch self {
        case .profiles: return "Who's watching, PINs"
        case .appearance: return "Top bar items"
        case .player: return "Engine, HDR, audio, auto-play"
        case .subtitles: return "Languages, style, timing"
        case .home: return "Layout, hero, catalogs"
        case .metadata: return "TMDB and MDBList"
        case .accounts: return "Nuvio, Trakt, Simkl, MDBList, AniList"
        case .debrid: return "Torbox, Premiumize, Real-Debrid"
        case .usenet: return "Built-in Usenet: providers, indexers, engine"
        case .servers: return "Jellyfin and Emby"
        case .about: return "Version, image cache, network, credits"
        }
    }
}

struct SettingsView: View {
    @EnvironmentObject private var app: AppModel
    @State private var selected: SettingsCategory = .player

    var body: some View {
        let binder = SettingsBinder(app.settings)
        HStack(spacing: 0) {
            sidebar
                .frame(width: 600)
                .glassPanel(cornerRadius: 44, tint: nil)
                .padding(.vertical, 30)
                .padding(.leading, 30)
            VStack(alignment: .leading, spacing: 0) {
                paneHeader
                pane(binder)
                    .id(selected)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .focusSection()
        }
        .background(
            LinearGradient(colors: [Color(white: 0.09), Color(white: 0.03)], startPoint: .topLeading, endPoint: .bottomTrailing)
                .ignoresSafeArea()
        )
        .toolbar(.hidden, for: .navigationBar)
    }

    private var sidebar: some View {
        ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: 14) {
                Text("Settings")
                    .font(.system(size: 52, weight: .bold))
                    .padding(.horizontal, 24)
                    .padding(.bottom, 24)
                ForEach(SettingsCategory.allCases) { category in
                    Button {
                        selected = category
                    } label: {
                        HStack(spacing: 22) {
                            Image(systemName: category.icon)
                                .font(.title3)
                                .frame(width: 48)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(category.title).font(.headline)
                                Text(category.summary).font(.caption).opacity(0.7).lineLimit(1)
                            }
                            Spacer(minLength: 0)
                        }
                        // Like the tvOS Settings app, focusing a category shows it.
                        .background(FocusReporter { selected = category })
                    }
                    .buttonStyle(GlassRowButtonStyle(isSelected: selected == category))
                }
            }
            .padding(.horizontal, 40)
            .padding(.vertical, 60)
        }
        .focusSection()
    }

    private var paneHeader: some View {
        HStack(spacing: 24) {
            Image(systemName: selected.icon)
                .font(.system(size: 40))
                .frame(width: 84, height: 84)
                .liquidGlass(in: RoundedRectangle(cornerRadius: 20, style: .continuous), tint: .accentColor.opacity(0.45))
            VStack(alignment: .leading, spacing: 6) {
                Text(selected.title).font(.title2.bold())
                Text(selected.summary).font(.callout).foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, 70)
        .padding(.top, 70)
        .padding(.bottom, 10)
    }

    @ViewBuilder
    private func pane(_ binder: SettingsBinder) -> some View {
        switch selected {
        case .profiles: ProfilesSettingsView()
        case .appearance: AppearanceSettingsPane(binder: binder)
        case .player: PlayerSettingsPane(binder: binder)
        case .subtitles: SubtitleSettingsPane(binder: binder)
        case .home: HomeSettingsPane(binder: binder)
        case .metadata: MetadataSettingsPane(binder: binder)
        case .accounts: AccountsView()
        case .debrid: DebridSettingsView()
        case .usenet: UsenetSettingsView()
        case .servers: MediaServersView()
        case .about: AboutSettingsPane()
        }
    }
}

private let languageOptions: [(String, String)] = [
    ("", "Default"), ("en", "English"), ("es", "Spanish"), ("fr", "French"), ("de", "German"),
    ("it", "Italian"), ("pt", "Portuguese"), ("ru", "Russian"), ("ja", "Japanese"), ("ko", "Korean"),
    ("zh", "Chinese"), ("ar", "Arabic"), ("hi", "Hindi"), ("tr", "Turkish"), ("pl", "Polish"),
    ("nl", "Dutch"), ("sv", "Swedish"), ("no", "Norwegian"), ("da", "Danish"), ("fi", "Finnish"),
    ("el", "Greek"), ("he", "Hebrew"), ("cs", "Czech"), ("hu", "Hungarian"), ("ro", "Romanian"),
    ("uk", "Ukrainian"), ("vi", "Vietnamese"), ("th", "Thai"), ("id", "Indonesian"), ("hr", "Croatian"),
]

/// Default audio language: Android AudioLanguageOption (default / device / original) + languages.
private let audioLanguageOptions: [(String, String)] =
    [(TrackLanguages.fileDefault, "File default"), (TrackLanguages.device, "Apple TV language"),
     (TrackLanguages.original, "Original language")] + languageOptions.dropFirst()

private let fallbackAudioLanguageOptions: [(String, String)] =
    [("", "None")] + languageOptions.dropFirst()

private struct PlayerSettingsPane: View {
    @ObservedObject var binder: SettingsBinder

    var body: some View {
        let s = binder
        GlassList {
            Section {
                ChoiceRow(title: "Video engine",
                          options: [(AppSettings.companion.ENGINE_MPV, "mpv (MKV, ASS, all codecs)"),
                                    (AppSettings.companion.ENGINE_AETHER, "AetherEngine (HDR / Dolby Vision, Atmos, all codecs)"),
                                    (AppSettings.companion.ENGINE_AVPLAYER, "Apple player (HLS/MP4)"),
                                    (AppSettings.companion.ENGINE_INFUSE, "Infuse (external app)"),
                                    (AppSettings.companion.ENGINE_VLC, "VLC (external app)")],
                          selection: s.bind({ $0.playerEngine }, { $0.playerEngine = $1 }))
                Toggle("Hardware decoding", isOn: s.bind({ $0.hardwareDecoding }, { $0.hardwareDecoding = $1 }))
            } header: {
                Text("Playback engine")
            } footer: {
                Text("mpv plays MKV, every FFmpeg codec and styled ASS/SSA subtitles. AetherEngine plays the same files through Apple's own video pipeline where it can (true Dolby Vision, HDR10+, Atmos) and decodes the rest itself (AV1, VC-1, WMV, RealMedia, DTS, TrueHD, PGS subtitles…), for movies, series and Live TV, with the same controls as mpv. Apple's player only handles HLS and MP4, with the same controls. Infuse / VLC open the stream in that app (it must be installed); progress, skip intro, add-on subtitles and auto-play next stay in Nuvio's own players.")
            }

            if s.settings.playerEngine == AppSettings.companion.ENGINE_AETHER {
                AetherSettingsSection(binder: s)
            }

            Section {
                Toggle("HDR / Dolby Vision passthrough", isOn: s.bind({ $0.hdrPassthrough }, { $0.hdrPassthrough = $1 }))
            } header: {
                Text("Picture")
            } footer: {
                Text("Turn on Settings ▸ Video and Audio ▸ Match Content on the Apple TV to switch frame rate and dynamic range per title.")
            }

            Section {
                ChoiceRow(title: "Default audio language", options: audioLanguageOptions,
                          selection: s.bind({ $0.preferredAudioLanguage }, { $0.preferredAudioLanguage = $1 }))
                ChoiceRow(title: "Fallback audio language", options: fallbackAudioLanguageOptions,
                          selection: s.bind({ $0.secondaryAudioLanguage }, { $0.secondaryAudioLanguage = $1 }))
                NumberRow(title: "Audio delay", unit: "ms", step: 50, range: -5000...5000,
                          value: s.bind({ Int($0.audioDelayMs) }, { $0.audioDelayMs = Int32($1) }))
                ChoiceRow(title: "Dialogue boost (mpv / AetherEngine)",
                          options: DialogueEnhancer.levels.enumerated().map { (String($0.offset), $0.element) },
                          selection: s.bind({ String($0.dialogueBoost) }, { $0.dialogueBoost = Int32($1) ?? 0 }))
            } header: {
                Text("Audio")
            } footer: {
                Text("The player starts on an audio track in the default language, else the fallback one, else the file's own default. Original language uses the title's original language from TMDB.")
            }

            Section("Controls & buffering") {
                NumberRow(title: "Seek step", unit: "s", step: 5, range: 5...60,
                          value: s.bind({ Int($0.seekStepSeconds) }, { $0.seekStepSeconds = Int32($1) }))
                Toggle("Preview picture while seeking", isOn: s.bind({ $0.seekPreviews }, { $0.seekPreviews = $1 }))
                NumberRow(title: "Buffer ahead", unit: "s", step: 30, range: 10...600,
                          value: s.bind({ Int($0.cacheSeconds) }, { $0.cacheSeconds = Int32($1) }))
                Toggle("Skip intro / recap / credits button", isOn: s.bind({ $0.skipIntroEnabled }, { $0.skipIntroEnabled = $1 }))
                Toggle("Auto-skip intros and recaps", isOn: s.bind({ $0.autoSkipIntro }, { $0.autoSkipIntro = $1 }))
                    .disabled(!s.settings.skipIntroEnabled)
                Toggle("Auto-skip credits", isOn: s.bind({ $0.autoSkipCredits }, { $0.autoSkipCredits = $1 }))
                    .disabled(!s.settings.skipIntroEnabled)
            }

            Section {
                Toggle("Pause overlay", isOn: s.bind({ $0.pauseOverlay }, { $0.pauseOverlay = $1 }))
                Toggle("Pause scenes", isOn: s.bind({ $0.pauseScenes }, { $0.pauseScenes = $1 }))
                    .disabled(!s.settings.pauseOverlay)
                Toggle("Actors in the scene", isOn: s.bind({ $0.pauseSceneCast }, { $0.pauseSceneCast = $1 }))
                    .disabled(!s.settings.pauseOverlay)
            } header: {
                Text("Pause screen")
            } footer: {
                Text("Comes up after 10 seconds of pause. Pause scenes shows slow-moving scenes from the title instead of the paused picture. Actors in the scene shows who is in it, over the controls as soon as you pause and on the pause screen: the app's XrayDB server is told which film or episode starts, and as soon as you pause it gets pictures of the scene, compares the faces with the cast and does not keep them.")
            }

            Section {
                NumberRow(title: "Mark as watched at", unit: "%", step: 5, range: 50...100,
                          value: s.bind({ Int($0.watchedThresholdPercent) }, { $0.watchedThresholdPercent = Int32($1) }))
            } header: {
                Text("Watched")
            } footer: {
                Text("How much of a movie or episode has to play before it's marked as watched, leaves Continue Watching and brings up the next episode. Trakt, Simkl and MDBList follow it too. 100 % means the very end, credits included. Changing it applies to what you play from now on.")
            }

            Section {
                Toggle("Auto-play next episode", isOn: s.bind({ $0.autoPlayNextEpisode }, { $0.autoPlayNextEpisode = $1 }))
                NumberRow(title: "Show “Up next” before end", unit: "s", step: 5, range: 5...180,
                          value: s.bind({ Int($0.nextEpisodePromptSeconds) }, { $0.nextEpisodePromptSeconds = Int32($1) }))
                TextField("Auto-play stream regex (e.g. 2160p|REMUX)",
                          text: s.bind({ $0.streamAutoPlayRegex }, { $0.streamAutoPlayRegex = $1 }))
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
            } header: {
                Text("Auto-play")
            } footer: {
                Text("With a regex set, the first stream whose name matches starts on its own.")
            }
        }
        .padding(.horizontal, 30)
    }
}

/// Settings ▸ Player while AetherEngine is the video engine.
private struct AetherSettingsSection: View {
    @ObservedObject var binder: SettingsBinder

    var body: some View {
        let s = binder
        Section {
            ChoiceRow(title: "Atmos / DTS:X heights",
                      options: [("off", "Off (lossless 7.1)"), ("5.1.2", "5.1.2"), ("5.1.4", "5.1.4"),
                                ("7.1.2", "7.1.2"), ("7.1.4", "7.1.4"), ("9.1.6", "9.1.6")],
                      selection: s.bind({ $0.aetherObjectAudio }, { $0.aetherObjectAudio = $1 }))
            ChoiceRow(title: "Audio passthrough (experimental)",
                      options: [("off", "Off"), ("lossy", "Dolby Digital (+) and DTS core"),
                                ("lossless", "Also TrueHD and DTS-HD MA / DTS:X")],
                      selection: s.bind({ $0.aetherPassthrough }, { $0.aetherPassthrough = $1 }))
            Toggle("Night mode", isOn: s.bind({ $0.aetherNightMode }, { $0.aetherNightMode = $1 }))
            Toggle("Downmix to stereo", isOn: s.bind({ $0.aetherStereoDownmix }, { $0.aetherStereoDownmix = $1 }))
        } header: {
            Text("AetherEngine audio")
        } footer: {
            Text("Atmos / DTS:X heights renders TrueHD Atmos and DTS:X with their height channels into the speaker layout you pick (needs tvOS 26 and an Atmos receiver or soundbar); off sends them as lossless 7.1. Passthrough sends the original audio to an HDMI receiver to decode (on-demand titles at normal speed). Night mode evens out loud and quiet scenes. Downmix to stereo is for TV speakers and stereo soundbars.")
        }

        Section {
            ChoiceRow(title: "Upscaling",
                      options: [("off", "Off"), ("sd", "Below 1080p"), ("hd", "Below 4K (1080p too)")],
                      selection: s.bind({ $0.aetherUpscale }, { $0.aetherUpscale = $1 }))
            Toggle("Anime upscaler", isOn: s.bind({ $0.aetherLineArtUpscale }, { $0.aetherLineArtUpscale = $1 }))
                .disabled(s.settings.aetherUpscale == "off")
            Toggle("Tone map bright HDR10", isOn: s.bind({ $0.aetherToneMap }, { $0.aetherToneMap = $1 }))
            Toggle("Dolby Vision Profile 7 FEL (dual layer)",
                   isOn: s.bind({ $0.aetherDualLayerDolbyVision }, { $0.aetherDualLayerDolbyVision = $1 }))
            Toggle("Dolby Vision on TVs without it (experimental)",
                   isOn: s.bind({ $0.aetherForceDolbyVision }, { $0.aetherForceDolbyVision = $1 }))
        } header: {
            Text("AetherEngine picture")
        } footer: {
            Text("Upscaling sharpens SDR video to the TV's resolution on the Apple TV (the anime upscaler suits animation). Tone mapping brings HDR10 titles mastered brighter than about 1000 nit down to the TV. Profile 7 FEL composes a UHD Blu-ray's full Dolby Vision enhancement layer (heavy; off plays its base layer with the Dolby Vision metadata). The last option has the Apple TV compose Dolby Vision itself for a TV that only takes HDR10.")
        }

        Section {
            NumberRow(title: "Live TV rewind", unit: "min", step: 15, range: 0...120,
                      value: s.bind({ Int($0.aetherLiveTimeshiftMinutes) }, { $0.aetherLiveTimeshiftMinutes = Int32($1) }))
        } header: {
            Text("AetherEngine Live TV")
        } footer: {
            Text("Keeps this much of a channel so ◀ / ▶ can rewind and catch up while it plays; 0 plays live only.")
        }
    }
}

private struct SubtitleSettingsPane: View {
    @ObservedObject var binder: SettingsBinder

    var body: some View {
        let s = binder
        GlassList {
            Section {
                Toggle("Show subtitles", isOn: s.bind({ $0.subtitlesEnabled }, { $0.subtitlesEnabled = $1 }))
                ChoiceRow(title: "Preferred subtitle language", options: languageOptions,
                          selection: s.bind({ $0.subtitleLanguage }, { $0.subtitleLanguage = $1 }))
                ChoiceRow(title: "Fallback subtitle language", options: languageOptions,
                          selection: s.bind({ $0.secondarySubtitleLanguage }, { $0.secondarySubtitleLanguage = $1 }))
                Toggle("Forced subtitles", isOn: s.bind({ $0.useForcedSubtitles }, { $0.useForcedSubtitles = $1 }))
                Toggle("Add-on subtitles (OpenSubtitles…)", isOn: s.bind({ $0.loadAddonSubtitles }, { $0.loadAddonSubtitles = $1 }))
            } header: {
                Text("Languages")
            } footer: {
                Text("With Forced subtitles on, a title whose audio is already in your subtitle language only shows its forced subtitles (foreign dialogue), or none; switch it off to always get full subtitles. Add-on subtitles in your languages are listed first in the player's Subtitles menu.")
            }

            Section {
                Toggle("Remember choice per series / movie",
                       isOn: s.bind({ $0.rememberSubtitlePerTitle }, { $0.rememberSubtitlePerTitle = $1 }))
            } footer: {
                Text("The subtitle you pick (or Off) is used again for that show or movie: same language, forced, SDH and source, e.g. SDH for Breaking Bad and forced for Love Island.")
            }

            Section {
                NumberRow(title: "Subtitle size", unit: "%", step: 10, range: 50...200,
                          value: s.bind({ Int($0.subtitleSize) }, { $0.subtitleSize = Int32($1) }))
                NumberRow(title: "Distance from bottom", unit: "%", step: 1, range: 0...50,
                          value: s.bind({ Int($0.subtitleVerticalOffset) }, { $0.subtitleVerticalOffset = Int32($1) }))
                Toggle("Bold", isOn: s.bind({ $0.subtitleBold }, { $0.subtitleBold = $1 }))
                ChoiceRow(title: "Text colour", options: SubtitleLook.colors,
                          selection: s.bind({ $0.subtitleTextColor }, { $0.subtitleTextColor = $1 }))
                NumberRow(title: "Brightness", unit: "%", step: 10, range: 0...100,
                          value: s.bind({ Int($0.subtitleBrightness) }, { $0.subtitleBrightness = Int32($1) }))
                NumberRow(title: "Outline thickness", unit: "px", step: 1, range: 0...5,
                          value: s.bind({ Int($0.subtitleOutlineWidth) }, { $0.subtitleOutlineWidth = Int32($1) }))
                ChoiceRow(title: "Background behind text", options: SubtitleLook.backgrounds,
                          selection: s.bind({ $0.subtitleBackgroundColor }, { $0.subtitleBackgroundColor = $1 }))
            } header: {
                Text("Style")
            } footer: {
                Text("Also in the player, under Subtitles > Style, where changes show right away and are kept.")
            }

            Section {
                Toggle("Restyle ASS/SSA subtitles", isOn: s.bind({ $0.overrideAssStyle }, { $0.overrideAssStyle = $1 }))
                NumberRow(title: "Subtitle delay", unit: "ms", step: 100, range: -10000...10000,
                          value: s.bind({ Int($0.subtitleDelayMs) }, { $0.subtitleDelayMs = Int32($1) }))
            } header: {
                Text("Advanced")
            } footer: {
                Text("Leave restyling off to keep anime typesetting exactly as authored (rendered by libass).")
            }
        }
        .padding(.horizontal, 30)
    }
}

private struct AppearanceSettingsPane: View {
    @ObservedObject var binder: SettingsBinder
    @EnvironmentObject private var app: AppModel

    var body: some View {
        let s = binder
        GlassList {
            Section {
                ForEach(TopBarTab.allCases) { tab in
                    Toggle(isOn: s.bind(
                        { !$0.isTabHidden(tab: tab.rawValue) },
                        { $0.setTabHidden(tab: tab.rawValue, hidden: !$1); app.objectWillChange.send() }
                    )) {
                        Label(tab.title, systemImage: tab.icon)
                    }
                }
            } header: {
                Text("Top bar")
            } footer: {
                Text("Choose which items appear in the top bar. Home and Settings are always shown.")
            }
        }
        .padding(.horizontal, 30)
    }
}

private struct HomeSettingsPane: View {
    @ObservedObject var binder: SettingsBinder
    @EnvironmentObject private var app: AppModel

    var body: some View {
        let s = binder
        GlassList {
            Section {
                ChoiceRow(title: "Home layout",
                          options: [(AppSettings.companion.LAYOUT_CINEMA, "Cinema"),
                                    (AppSettings.companion.LAYOUT_MODERN, "Modern"),
                                    (AppSettings.companion.LAYOUT_CLASSIC, "Classic"),
                                    (AppSettings.companion.LAYOUT_GRID, "Grid")],
                          selection: s.bind({ $0.homeLayout }, { $0.homeLayout = $1; app.objectWillChange.send() }))
                Toggle("Hero carousel (Cinema / Classic / Grid)", isOn: s.bind({ $0.showHero }, { $0.showHero = $1; app.objectWillChange.send() }))
                Toggle("Landscape posters", isOn: s.bind({ $0.modernLandscapePosters }, { $0.modernLandscapePosters = $1; app.objectWillChange.send() }))
            } header: {
                Text("Layout")
            } footer: {
                Text("Cinema: full-screen hero, then rows of rankings, large cards, moods and genres (always portrait posters), and Search with its own keyboard. Modern: artwork follows focus above poster rows. Classic: hero carousel and poster rows. Grid: every catalog as a poster grid. Landscape posters turns every poster in the app into a 16:9 card with the add-on's landscape art (its landscape poster, else its background, else its poster).")
            }

            Section {
                Toggle("Hero trailers", isOn: s.bind({ $0.heroTrailers }, { $0.heroTrailers = $1; app.objectWillChange.send() }))
                    .disabled(!app.core.hasTrailerApi)
            } header: {
                Text("Hero")
            } footer: {
                Text(app.core.hasTrailerApi
                     ? "The hero title's trailer plays silently over its artwork (the same trailer as on its details page). In Cinema, Classic and Grid the carousel waits for it to end. Off: still artwork only."
                     : "Trailers need the trailer service, which isn't set up in this build.")
            }

            Section {
                Toggle("Continue Watching row", isOn: s.bind({ $0.showContinueWatching }, { $0.showContinueWatching = $1 }))
                Toggle("Auto fetch the episode from Continue Watching and Up Next section",
                       isOn: s.bind({ $0.autoFetchResume }, { $0.autoFetchResume = $1; app.objectWillChange.send() }))
                Toggle("Hide unreleased episodes in Up next",
                       isOn: s.bind({ $0.hideUnreleasedUpNext }, { $0.hideUnreleasedUpNext = $1; app.reloadContinueWatching() }))
                Toggle("Separate Upcoming row",
                       isOn: s.bind({ $0.separateUpcomingRow }, { $0.separateUpcomingRow = $1; app.reloadContinueWatching() }))
                Toggle("Upcoming above Next Up",
                       isOn: s.bind({ $0.upcomingAboveNextUp }, { $0.upcomingAboveNextUp = $1; app.objectWillChange.send() }))
                    .disabled(!binder.settings.separateUpcomingRow)
                NavigationLink("Catalogs and hero sources") { HomeCatalogsSettings(binder: binder) }
                NavigationLink("Nuvio collections") { NuvioCollectionsSettingsView() }
            } header: {
                Text("Rows")
            } footer: {
                Text("With auto fetch on, picking a card there opens the title's details, where Play shows Loading while your add-ons are searched, then the streams open; press Play to see what has been found so far. Upcoming lists the next episodes of shows you watch and every movie and show in your library with a release date still ahead, watched or not.")
            }

            Section {
                Toggle("Theme music", isOn: s.bind({ $0.themeMusic }, { $0.themeMusic = $1 }))
                    .disabled(!app.core.config.hasTmdb)
                Toggle("Auto-play trailers", isOn: s.bind({ $0.detailTrailers }, { $0.detailTrailers = $1 }))
                Toggle("Trakt comments", isOn: s.bind({ $0.traktComments }, { $0.traktComments = $1 }))
                Toggle("Season posters", isOn: s.bind({ $0.detailSeasonPosters }, { $0.detailSeasonPosters = $1 }))
            } header: {
                Text("Details page")
            } footer: {
                Text("Theme music plays a title's theme over and over while its details are open: the full theme from ThemerrDB, or a short soundtrack preview when it has none. Auto-play trailers shows the trailer in place of the artwork, without sound until you unmute it; the theme music plays on until then. Trakt comments show while you are signed in to Trakt. Season posters show seasons as posters instead of text tabs when available (from the add-on, or from TMDB with Metadata > Season posters).")
            }
        }
        .padding(.horizontal, 30)
    }
}

private struct MetadataSettingsPane: View {
    @ObservedObject var binder: SettingsBinder
    @EnvironmentObject private var app: AppModel

    var body: some View {
        let s = binder
        GlassList {
            Section {
                Toggle("TMDB enrichment", isOn: s.bind({ $0.tmdbEnrichment }, { $0.tmdbEnrichment = $1 }))
                    .disabled(!app.core.config.hasTmdb)
                TextField("TMDB language (en-US)", text: s.bind({ $0.tmdbLanguage }, { $0.tmdbLanguage = $1 }))
                    .autocorrectionDisabled()
            } header: {
                Text("TMDB")
            } footer: {
                Text(app.core.config.hasTmdb
                     ? "Off: details use the add-on's own metadata. On: the groups below choose what TMDB replaces."
                     : "This build has no TMDB key.")
            }

            if binder.settings.tmdbEnrichment {
                Section {
                    Toggle("Artwork (logo, backdrop)", isOn: s.bind({ $0.tmdbUseArtwork }, { $0.tmdbUseArtwork = $1 }))
                    Toggle("Basic info (title, description, genres, rating)", isOn: s.bind({ $0.tmdbUseBasicInfo }, { $0.tmdbUseBasicInfo = $1 }))
                    Toggle("Details (runtime, status, age rating, country)", isOn: s.bind({ $0.tmdbUseDetails }, { $0.tmdbUseDetails = $1 }))
                    Toggle("Credits (cast photos, director, writer)", isOn: s.bind({ $0.tmdbUseCredits }, { $0.tmdbUseCredits = $1 }))
                    Toggle("Episodes (titles, overviews, thumbnails)", isOn: s.bind({ $0.tmdbUseEpisodes }, { $0.tmdbUseEpisodes = $1 }))
                    Toggle("Season posters", isOn: s.bind({ $0.tmdbUseSeasonPosters }, { $0.tmdbUseSeasonPosters = $1 }))
                    Toggle("Production companies", isOn: s.bind({ $0.tmdbUseProductions }, { $0.tmdbUseProductions = $1 }))
                    Toggle("Networks", isOn: s.bind({ $0.tmdbUseNetworks }, { $0.tmdbUseNetworks = $1 }))
                    Toggle("Trailers", isOn: s.bind({ $0.tmdbUseTrailers }, { $0.tmdbUseTrailers = $1 }))
                    Toggle("More like this", isOn: s.bind({ $0.tmdbUseMoreLikeThis }, { $0.tmdbUseMoreLikeThis = $1 }))
                    Toggle("Collections", isOn: s.bind({ $0.tmdbUseCollections }, { $0.tmdbUseCollections = $1 }))
                } header: {
                    Text("Use TMDB for")
                } footer: {
                    Text("Groups switched off keep the add-on's own data.")
                }
            }

            Section {
                Toggle("MDBList ratings", isOn: s.bind({ $0.showMdbListRatings }, { $0.showMdbListRatings = $1 }))
                Toggle("Ratings on the Home hero", isOn: s.bind({ $0.showMdbListOnHero }, { $0.showMdbListOnHero = $1 }))
                TextField("MDBList API key", text: s.bind({ $0.mdbListApiKey }, { $0.mdbListApiKey = $1 }))
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
            } header: {
                Text("Ratings")
            } footer: {
                Text("IMDb, Rotten Tomatoes, Metacritic, Letterboxd and more on the details page.")
            }
        }
        .padding(.horizontal, 30)
    }
}

private struct AboutSettingsPane: View {
    /// Disk space the image cache uses; nil until read.
    @State private var cacheBytes: Int?
    @State private var confirmClear = false
    @State private var isClearing = false
    /// The app-wide User-Agent ("" = default), read again each time the pane shows.
    @State private var userAgent = AppUserAgent.shared.userAgent

    var body: some View {
        GlassList {
            Section("KuvioTV for Apple TV") {
                LabeledContent("Version", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "").glassRow()
                LabeledContent("Build", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "").glassRow()
            }
            Section {
                Button {
                    confirmClear = true
                } label: {
                    LabeledContent("Clear image cache", value: cacheLabel)
                }
            } header: {
                Text("Storage")
            } footer: {
                Text("Posters, backdrops, logos and animated covers saved on this Apple TV. Clearing frees the space; images download again as they're shown.")
            }
            Section {
                NavigationLink {
                    AppUserAgentSettingsView()
                } label: {
                    LabeledContent("User-Agent", value: userAgent.isEmpty ? NuvioUserAgent.default : userAgent)
                        .lineLimit(1)
                }
            } header: {
                Text("Network")
            } footer: {
                Text("How KuvioTV names itself to add-ons, artwork servers and stream hosts.")
            }
            Section("Built with") {
                LabeledContent("Player", value: "mpv via MPVKit · AetherEngine 7.84 (LGPL-3.0)").glassRow()
                LabeledContent("Subtitles", value: "libass").glassRow()
                LabeledContent("Decoding", value: "FFmpeg, VideoToolbox").glassRow()
                LabeledContent("Actors in the scene", value: "XrayDB · cast from TMDB and TVmaze").glassRow()
                LabeledContent("Shared core", value: "Kotlin Multiplatform").glassRow()
            }
        }
        .padding(.horizontal, 30)
        .task { cacheBytes = await ImageLoader.shared.diskUsage() }
        .onAppear { userAgent = AppUserAgent.shared.userAgent }
        .alert("Clear image cache?", isPresented: $confirmClear) {
            Button("Clear", role: .destructive) { clearCache() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Saved posters and artwork are removed. They download again when shown.")
        }
    }

    private var cacheLabel: String {
        if isClearing { return "Clearing…" }
        guard let cacheBytes else { return "" }
        if cacheBytes == 0 { return "Empty" }
        return ByteCountFormatter.string(fromByteCount: Int64(cacheBytes), countStyle: .file)
    }

    private func clearCache() {
        guard !isClearing else { return }
        isClearing = true
        Task { @MainActor in
            await ImageLoader.shared.clearCache()
            // The size of the files actually left (none, once cleared).
            cacheBytes = await ImageLoader.shared.diskUsage()
            isClearing = false
        }
    }
}

/// tvOS has no Stepper: the setting's name on the left, − value + on the right. The two
/// buttons use their own style so the List doesn't turn each into a full-width row.
struct NumberRow: View {
    let title: String
    let unit: String
    let step: Int
    let range: ClosedRange<Int>
    @Binding var value: Int

    var body: some View {
        HStack(spacing: 24) {
            Text(title)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button { value = max(range.lowerBound, value - step) } label: {
                Image(systemName: "minus")
            }
            .buttonStyle(StepButtonStyle())
            .disabled(value <= range.lowerBound)
            Text(formatted)
                .monospacedDigit()
                .frame(minWidth: 170)
            Button { value = min(range.upperBound, value + step) } label: {
                Image(systemName: "plus")
            }
            .buttonStyle(StepButtonStyle())
            .disabled(value >= range.upperBound)
        }
        .glassRow()
    }

    private var formatted: String {
        let sign = range.lowerBound < 0 && value > 0 ? "+" : ""
        return unit.isEmpty ? "\(sign)\(value)" : "\(sign)\(value) \(unit)"
    }
}

/// Round − / + button of glass.
struct StepButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        GlassCircleButtonStyle().makeBody(configuration: configuration)
    }
}

/// A labelled setting with a list of choices: shows the setting's name and the current
/// choice, and opens the full list (tvOS Pickers in a List render as an unlabelled
/// segmented control that squeezes long option lists into single letters).
struct ChoiceRow: View {
    let title: String
    let options: [(String, String)]
    @Binding var selection: String

    var body: some View {
        NavigationLink {
            ChoiceList(title: title, options: options, selection: $selection)
        } label: {
            HStack {
                Text(title)
                Spacer()
                Text(options.first { $0.0 == selection }?.1 ?? selection)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

private struct ChoiceList: View {
    let title: String
    let options: [(String, String)]
    @Binding var selection: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        GlassList {
            Section(title) {
                ForEach(options, id: \.0) { option in
                    Button {
                        selection = option.0
                        dismiss()
                    } label: {
                        HStack {
                            Text(option.1)
                            Spacer()
                            if option.0 == selection {
                                Image(systemName: "checkmark")
                            }
                        }
                    }
                }
            }
        }
        .frame(maxWidth: 1100)
    }
}

private struct HomeCatalogsSettings: View {
    @ObservedObject var binder: SettingsBinder
    @EnvironmentObject private var app: AppModel

    var body: some View {
        GlassList {
            Section("Shown on Home") {
            ForEach(app.core.allHomeSlots(), id: \.key) { slot in
                Toggle(isOn: Binding(
                    get: { !binder.settings.isCatalogHidden(key: slot.key) },
                    set: { visible in
                        binder.settings.setCatalogHidden(key: slot.key, hidden: !visible)
                        binder.objectWillChange.send()
                        app.objectWillChange.send()
                    }
                )) {
                    VStack(alignment: .leading) {
                        Text(slot.title)
                        Text(slot.addon.displayName).font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            }
            Section("Hero sources (none selected = all rows)") {
                ForEach(app.core.allHomeSlots(), id: \.key) { slot in
                    Toggle(slot.title, isOn: Binding(
                        get: { binder.settings.isHeroCatalog(key: slot.key) },
                        set: { on in
                            binder.settings.setHeroCatalog(key: slot.key, enabled: on)
                            binder.objectWillChange.send()
                            app.objectWillChange.send()
                        }
                    ))
                }
            }
        }
        .navigationTitle("Catalogs on Home")
    }
}


/// The app's own User-Agent, shown as the default (the shared core's NUVIO_USER_AGENT).
enum NuvioUserAgent {
    static let `default` = "kuviotvos/1.0.0"
}

/// Settings > About > Network > User-Agent (port of the Android app's app-wide User-Agent dialog).
struct AppUserAgentSettingsView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var value = AppUserAgent.shared.userAgent
    @State private var invalid = false

    var body: some View {
        GlassList {
            Section {
                TextField(NuvioUserAgent.default, text: $value)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .onChange(of: value) { _, _ in invalid = false }
                if invalid {
                    Text("Use printable ASCII characters only, on one line, up to 256 characters.")
                        .font(.callout)
                        .foregroundStyle(.red)
                        .glassRow()
                }
            } header: {
                Text("User-Agent")
            } footer: {
                Text("Used while browsing catalogs, fetching streams and playing them, and for artwork and subtitles. A User-Agent an add-on sets for its own stream is kept. Leave blank for the default.")
            }
            Section {
                Button("Save") {
                    if AppUserAgent.shared.setUserAgent(newValue: value) { dismiss() } else { invalid = true }
                }
                Button("Reset to default") {
                    _ = AppUserAgent.shared.setUserAgent(newValue: "")
                    dismiss()
                }
                Button("Cancel", role: .cancel) { dismiss() }
            }
        }
        .padding(.horizontal, 30)
    }
}
