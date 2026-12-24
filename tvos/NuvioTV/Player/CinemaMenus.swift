import NuvioShared
import SwiftUI

/// One row of a player menu.
struct PlayerMenuRow: Identifiable {
    enum Action {
        case run(() -> Void)
        case page(String)
        /// Left and right change the value; Select is one step forward.
        case step((Int) -> Void)
        case none
    }

    let id: String
    let title: String
    var detail: String? = nil
    /// Shown at the right: the current choice, or a stepper's value.
    var value: String? = nil
    var thumbnail: String? = nil
    var hasThumbnail = false
    var isSelected = false
    var action: Action = .none

    var height: CGFloat { hasThumbnail ? 120 : (detail == nil ? 70 : 90) }
}

/// The menu above one of the round buttons: pages of rows that slide into each other (Android
/// CinemaPlayerMenu). The open page is the last of [path].
struct PlayerMenuView: View {
    @EnvironmentObject private var app: AppModel
    @ObservedObject var model: PlayerModel
    let menu: PlayerControl
    let request: PlaybackRequest
    @Binding var path: [String]
    /// Kept while the menu is open: the season listed, the add-on and the language shown.
    @State private var season: Int32?
    @State private var addon: String?
    @State private var language: String?
    @State private var shown = false
    let focus: FocusState<PlayerFocus?>.Binding
    let onSwitchEngine: ((String) -> Void)?
    let onClose: () -> Void

    private var width: CGFloat { menu == .episodes ? 880 : 720 }

    var body: some View {
        let page = currentPage()
        let shape = RoundedRectangle(cornerRadius: 50, style: .continuous)
        VStack(alignment: .leading, spacing: 8) {
            Text(page.title)
                .font(.system(size: 22.5, weight: .semibold))
                .foregroundStyle(CinemaPlayer.faint)
                .padding(.horizontal, 24)
                .padding(.top, 10)
            MenuPage(rows: page.rows, focus: focus, onPage: open, onBack: back)
                .id(path.joined(separator: "/"))
                .transition(.opacity.combined(with: .offset(x: 16)))
        }
        .padding(16)
        .frame(width: width)
        .liquidGlass(in: shape, tint: Color(red: 0x1B / 255, green: 0x1D / 255, blue: 0x21 / 255).opacity(0.78))
        .scaleEffect(shown ? 1 : 0.9, anchor: .bottomTrailing)
        .focusSection()
        .onAppear { withAnimation(Motion.menuOpen) { shown = true } }
    }

    private func open(_ page: String) {
        if let video = request.meta.videos.first(where: { "video:\($0.id)" == page }) { model.loadChoices(for: video) }
        withAnimation(Motion.fade) { path.append(page) }
    }

    private func back() {
        guard !path.isEmpty else { return }
        withAnimation(Motion.fade) { _ = path.removeLast() }
    }

    // MARK: Pages

    private struct Page {
        let title: String
        let rows: [PlayerMenuRow]
    }

    private func currentPage() -> Page {
        let page = path.last
        switch menu {
        case .audio: return Page(title: "Audio", rows: audioRows)
        case .subtitles: return subtitlePage(page)
        case .sources: return page == "filter" ? filterPage : Page(title: "Sources", rows: sourceRows(for: request.video))
        case .episodes: return episodePage(page)
        case .more: return morePage(page)
        case .playPause: return Page(title: "", rows: [])
        }
    }

    // MARK: Audio

    private var audioRows: [PlayerMenuRow] {
        var rows = model.audioTracks.map { track in
            PlayerMenuRow(id: "audio\(track.id)", title: track.label, detail: track.details, isSelected: track.isSelected,
                          action: .run { model.selectAudio(track); onClose() })
        }
        if rows.isEmpty { rows.append(PlayerMenuRow(id: "none", title: "No audio tracks")) }
        if model.features.tuning {
            rows.append(PlayerMenuRow(id: "delay", title: "Audio delay", value: String(format: "%+.2f s", model.audioDelay),
                                      action: .step { change in
                                          model.audioDelay = ((model.audioDelay + Double(change) * 0.05) * 100).rounded() / 100
                                          model.rememberDelays()
                                      }))
            rows.append(PlayerMenuRow(id: "dialogue", title: "Dialogue boost", value: DialogueEnhancer.levels[model.dialogueBoost],
                                      action: .step { change in
                                          let count = DialogueEnhancer.levels.count
                                          model.dialogueBoost = (model.dialogueBoost + change + count) % count
                                      }))
        }
        return rows
    }

    // MARK: Subtitles

    private func code(_ track: MPVTrack) -> String { SubtitleLanguages.normalize(track.lang ?? "") }

    private func languageName(_ code: String) -> String { code.isEmpty ? "Other" : SubtitleLanguages.name(code) }

    private func subtitlePage(_ page: String?) -> Page {
        let tracks = model.subtitleTracks
        let current = tracks.first(where: \.isSelected)
        let shownLanguage = language ?? current.map(code) ?? tracks.first.map(code) ?? ""
        switch page {
        case "language":
            var seen = Set<String>()
            let codes = tracks.map(code).filter { seen.insert($0).inserted }
            return Page(title: "Language", rows: codes.map { item in
                PlayerMenuRow(id: "lang-\(item)", title: languageName(item),
                              detail: "\(tracks.filter { code($0) == item }.count) subtitles",
                              isSelected: item == shownLanguage,
                              action: .run {
                                  language = item
                                  if let first = tracks.first(where: { code($0) == item && !$0.isForced }) ?? tracks.first(where: { code($0) == item }) {
                                      model.selectSubtitle(first)
                                  }
                                  back()
                              })
            })
        case "track":
            return Page(title: languageName(shownLanguage), rows: tracks.filter { code($0) == shownLanguage }.map { track in
                PlayerMenuRow(id: "sub\(track.id)", title: track.label, detail: track.details, isSelected: track.isSelected,
                              action: .run { model.selectSubtitle(track); back() })
            })
        case "style":
            return Page(title: "Style", rows: styleRows)
        default:
            var rows = [PlayerMenuRow(id: "toggle", title: "Subtitles", value: current == nil ? "Off" : "On", action: .run { model.toggleSubtitles() })]
            if !tracks.isEmpty {
                rows.append(PlayerMenuRow(id: "language", title: "Language", value: languageName(shownLanguage), action: .page("language")))
                rows.append(PlayerMenuRow(id: "track", title: "Subtitle", value: current?.label ?? "None", action: .page("track")))
            }
            rows.append(PlayerMenuRow(id: "style", title: "Style", value: "\(model.subtitleLook.size)%", action: .page("style")))
            if model.features.tuning {
                rows.append(PlayerMenuRow(id: "delay", title: "Delay", value: String(format: "%+.2f s", model.subtitleDelay), action: .step { change in
                    model.subtitleDelay += Double(change) * 0.25
                    model.rememberDelays()
                }))
            }
            return Page(title: model.isLoadingAddonSubtitles ? "Subtitles · looking in your add-ons…" : "Subtitles", rows: rows)
        }
    }

    /// The Style settings of Settings > Subtitles, seen on the picture as they change.
    private var styleRows: [PlayerMenuRow] {
        let look = model.subtitleLook
        func name(_ value: String, in options: [(String, String)]) -> String {
            options.first { $0.0.caseInsensitiveCompare(value) == .orderedSame }?.1 ?? "Custom"
        }
        func next(_ value: String, in options: [(String, String)], by change: Int) -> String {
            guard let index = options.firstIndex(where: { $0.0.caseInsensitiveCompare(value) == .orderedSame }) else { return options[0].0 }
            return options[(index + change + options.count) % options.count].0
        }
        func clamp(_ value: Int, _ range: ClosedRange<Int>) -> Int { min(range.upperBound, max(range.lowerBound, value)) }
        var rows = [
            PlayerMenuRow(id: "size", title: "Size", value: "\(look.size)%", action: .step { change in
                model.subtitleLook.size = clamp(look.size + change * 10, 50...200)
            }),
            PlayerMenuRow(id: "bold", title: "Bold", value: look.bold ? "On" : "Off", action: .step { _ in
                model.subtitleLook.bold = !look.bold
            }),
            PlayerMenuRow(id: "color", title: "Text colour", value: name(look.color, in: SubtitleLook.colors), action: .step { change in
                model.subtitleLook.color = next(look.color, in: SubtitleLook.colors, by: change)
            }),
            PlayerMenuRow(id: "brightness", title: "Brightness", value: "\(look.brightness)%", action: .step { change in
                model.subtitleLook.brightness = clamp(look.brightness + change * 10, 0...100)
            }),
            PlayerMenuRow(id: "outline", title: "Outline", value: look.outline == 0 ? "Off" : "\(look.outline)", action: .step { change in
                model.subtitleLook.outline = clamp(look.outline + change, 0...5)
            }),
            PlayerMenuRow(id: "background", title: "Background", value: name(look.background, in: SubtitleLook.backgrounds), action: .step { change in
                model.subtitleLook.background = next(look.background, in: SubtitleLook.backgrounds, by: change)
            }),
            PlayerMenuRow(id: "offset", title: "Distance from bottom", value: "\(look.bottomOffset)%", action: .step { change in
                model.subtitleLook.bottomOffset = clamp(look.bottomOffset + change, 0...50)
            }),
        ]
        if model.features.tuning {
            rows.append(PlayerMenuRow(id: "restyle", title: "Restyle ASS/SSA", value: look.restylesAss ? "On" : "Off", action: .step { _ in
                model.subtitleLook.restylesAss = !look.restylesAss
            }))
        }
        rows.append(PlayerMenuRow(id: "reset", title: "Reset to defaults", action: .run { model.subtitleLook = SubtitleLook() }))
        return rows
    }

    // MARK: Sources

    private var filterPage: Page {
        let groups = model.choices?.groups ?? []
        let all = PlayerMenuRow(id: "all", title: "All add-ons", isSelected: addon == nil, action: .run { addon = nil; back() })
        return Page(title: "Filter", rows: [all] + groups.enumerated().map { index, group in
            PlayerMenuRow(id: "addon\(index)", title: group.addonName, value: "\(group.streams.count)", isSelected: addon == group.addonName,
                          action: .run { addon = group.addonName; back() })
        })
    }

    private func sourceRows(for video: Video?) -> [PlayerMenuRow] {
        let wanted = StreamTarget(meta: request.meta, video: video).videoId
        guard model.choicesVideoId == wanted, let choices = model.choices else {
            return [PlayerMenuRow(id: "status", title: "Finding streams…")]
        }
        var rows: [PlayerMenuRow] = []
        if menu == .sources, choices.groups.count > 1 {
            rows.append(PlayerMenuRow(id: "filter", title: "Filter", value: addon ?? "All add-ons", action: .page("filter")))
        }
        for (groupIndex, group) in choices.groups.enumerated() where addon == nil || addon == group.addonName {
            for (index, stream) in group.streams.enumerated() where !StreamRow.isInfo(stream) {
                rows.append(PlayerMenuRow(
                    id: "stream\(groupIndex)-\(index)",
                    title: Self.line(stream.getDisplayName()),
                    detail: [Self.line(stream.getDisplayDescription() ?? ""), stream.addonGroupName].filter { !$0.isEmpty }.joined(separator: " · "),
                    isSelected: model.isPlaying(stream),
                    action: .run { model.open(stream, for: video); onClose() }
                ))
            }
        }
        if !choices.isComplete {
            rows.append(PlayerMenuRow(id: "status", title: "Still looking…"))
        } else if rows.isEmpty {
            rows.append(PlayerMenuRow(id: "status", title: "No streams found"))
        }
        return rows
    }

    /// A stream's several lines on one.
    private static func line(_ text: String) -> String {
        text.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    // MARK: Episodes

    private func episodePage(_ page: String?) -> Page {
        let meta = request.meta
        let current = season ?? request.video?.season?.int32Value ?? meta.seasons().first?.int32Value ?? 1
        func name(_ number: Int32) -> String { number == 0 ? "Specials" : "Season \(number)" }
        if page == "season" {
            return Page(title: "Season", rows: meta.seasons().map { $0.int32Value }.map { number in
                PlayerMenuRow(id: "season\(number)", title: name(number), isSelected: number == current, action: .run { season = number; back() })
            })
        }
        if let page, page.hasPrefix("video:"), let video = meta.videos.first(where: { "video:\($0.id)" == page }) {
            return Page(title: [video.episodeLabel, video.title].compactMap { $0 }.joined(separator: " · "), rows: sourceRows(for: video))
        }
        var rows: [PlayerMenuRow] = []
        if meta.seasons().count > 1 {
            rows.append(PlayerMenuRow(id: "season", title: name(current), value: "Change", action: .page("season")))
        }
        rows += meta.episodesForSeason(season: current).map { video in
            PlayerMenuRow(id: "episode-\(video.id)",
                          title: [video.episode.map { "\($0.int32Value)." }, video.title].compactMap { $0 }.joined(separator: " "),
                          detail: video.isReleased ? video.overview : "Upcoming",
                          thumbnail: video.thumbnail ?? meta.backdropUrl, hasThumbnail: true,
                          isSelected: video.id == request.video?.id,
                          action: video.isReleased ? .page("video:\(video.id)") : .none)
        }
        return Page(title: "Episodes", rows: rows)
    }

    // MARK: More

    private static let speeds: [Double] = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2]

    private func morePage(_ page: String?) -> Page {
        switch page {
        case "speed":
            return Page(title: "Playback speed", rows: Self.speeds.map { speed in
                PlayerMenuRow(id: "speed\(speed)", title: speed == 1 ? "Normal" : String(format: "%.3g×", speed),
                              isSelected: abs(model.speed - speed) < 0.01, action: .run { model.setSpeed(speed); back() })
            })
        case "engine":
            let engines = [(AppSettings.companion.ENGINE_MPV, "mpv"), (AppSettings.companion.ENGINE_AETHER, "AetherEngine"),
                           (AppSettings.companion.ENGINE_AVPLAYER, "Apple's player")]
            return Page(title: "Video engine", rows: engines.map { engine in
                PlayerMenuRow(id: engine.0, title: engine.1, isSelected: engine.1 == model.engineName, action: .run {
                    if engine.1 != model.engineName { onSwitchEngine?(engine.0) }
                    onClose()
                })
            })
        case "details":
            let facts: [(String, String?)] = [
                ("Stream", Self.line(request.streamName)), ("File", request.filename), ("Add-on", request.addonName),
                ("Size", request.videoSize > 0 ? ByteCountFormatter.string(fromByteCount: request.videoSize, countStyle: .file) : nil),
                ("Audio", model.audioTracks.first(where: \.isSelected)?.displayName), ("Engine", model.engineName),
            ]
            return Page(title: "Stream details", rows: facts.compactMap { name, value in
                guard let value, !value.isEmpty else { return nil }
                return PlayerMenuRow(id: name, title: name, detail: value)
            })
        default:
            var rows: [PlayerMenuRow] = []
            if !request.isLive {
                rows.append(PlayerMenuRow(id: "restart", title: "From the beginning", action: .run { model.seek(to: 0); onClose() }))
                if model.nextVideo != nil {
                    rows.append(PlayerMenuRow(id: "next", title: "Next episode", detail: model.nextVideo?.title, action: .run { model.playNext(); onClose() }))
                }
                rows.append(PlayerMenuRow(id: "speed", title: "Playback speed", value: model.speed == 1 ? "Normal" : String(format: "%.3g×", model.speed),
                                          action: .page("speed")))
            }
            let modes = PlayerAspectMode.allCases.filter { model.features.forcedRatios || ($0 != .ratio16x9 && $0 != .ratio4x3) }
            rows.append(PlayerMenuRow(id: "aspect", title: "Picture size", value: model.aspectMode.title, action: .step { change in
                let index = modes.firstIndex(of: model.aspectMode) ?? 0
                model.setAspect(modes[(index + change + modes.count) % modes.count])
            }))
            if onSwitchEngine != nil {
                rows.append(PlayerMenuRow(id: "engine", title: "Video engine", value: model.engineName, action: .page("engine")))
            }
            rows.append(PlayerMenuRow(id: "details", title: "Stream details", action: .page("details")))
            return Page(title: "More", rows: rows)
        }
    }
}

/// A page's rows; the current choice (else the first row) has focus as it opens.
private struct MenuPage: View {
    let rows: [PlayerMenuRow]
    let focus: FocusState<PlayerFocus?>.Binding
    let onPage: (String) -> Void
    let onBack: () -> Void

    var body: some View {
        let height = rows.reduce(CGFloat(8)) { $0 + $1.height + 4 }
        ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                LazyVStack(spacing: 4) {
                    ForEach(rows) { row in
                        Button { press(row) } label: { MenuRowLabel(row: row) }
                            .buttonStyle(PlayerMenuRowStyle())
                            .focused(focus, equals: .menuRow(row.id))
                            .onMoveCommand { direction in
                                if case .step(let change) = row.action {
                                    if direction == .left { change(-1) }
                                    if direction == .right { change(1) }
                                } else if case .page(let page) = row.action, direction == .right {
                                    onPage(page)
                                } else if direction == .left {
                                    onBack()
                                }
                            }
                            .id(row.id)
                    }
                }
                .padding(.vertical, 4)
            }
            .frame(height: min(660, height))
            .onAppear {
                guard let first = rows.first(where: \.isSelected) ?? rows.first else { return }
                proxy.scrollTo(first.id, anchor: .center)
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { focus.wrappedValue = .menuRow(first.id) }
            }
        }
    }

    private func press(_ row: PlayerMenuRow) {
        switch row.action {
        case .run(let action): action()
        case .page(let page): onPage(page)
        case .step(let change): change(1)
        case .none: break
        }
    }
}

private struct MenuRowLabel: View {
    let row: PlayerMenuRow
    @Environment(\.isFocused) private var isFocused

    var body: some View {
        HStack(spacing: 18) {
            Image(systemName: "checkmark")
                .font(.system(size: 24, weight: .bold))
                .frame(width: 32)
                .opacity(row.isSelected ? 1 : 0)
            if row.hasThumbnail {
                RemoteImage(url: row.thumbnail, maxPixel: ImageLoader.cardSize)
                    .frame(width: 160, height: 90)
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title).font(.system(size: 28, weight: .medium)).lineLimit(1)
                if let detail = row.detail {
                    Text(detail).font(.system(size: 22)).opacity(0.65).lineLimit(row.hasThumbnail ? 2 : 1).multilineTextAlignment(.leading)
                }
            }
            Spacer(minLength: 12)
            if case .step = row.action {
                HStack(spacing: 14) {
                    Image(systemName: "chevron.left").opacity(isFocused ? 0.7 : 0)
                    Text(row.value ?? "").monospacedDigit()
                    Image(systemName: "chevron.right").opacity(isFocused ? 0.7 : 0)
                }
                .font(.system(size: 25, weight: .medium))
            } else {
                if let value = row.value { Text(value).font(.system(size: 25)).opacity(0.65).lineLimit(1).frame(maxWidth: 330, alignment: .trailing) }
                if case .page = row.action { Image(systemName: "chevron.right").font(.system(size: 22, weight: .bold)).opacity(0.6) }
            }
        }
        .padding(.leading, 10)
        .padding(.trailing, 24)
        .frame(maxWidth: .infinity, alignment: .leading)
        .frame(height: row.height)
    }
}

private struct PlayerMenuRowStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Row(configuration: configuration) }

    private struct Row: View {
        let configuration: ButtonStyle.Configuration
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .foregroundStyle(isFocused ? GlassPalette.onFocused : Color.white)
                .background {
                    RoundedRectangle(cornerRadius: 34, style: .continuous).fill(GlassPalette.focused).opacity(isFocused ? 1 : 0)
                }
                .scaleEffect(configuration.isPressed ? 0.98 : (isFocused ? 1.025 : 1))
                .animation(Motion.menu(isFocused), value: isFocused)
        }
    }
}
