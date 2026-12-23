import SwiftUI
import NuvioShared

/// How the streams list is ordered (Android's StreamSortMode). Addon order is the list as it always was.
enum StreamSortMode: String, CaseIterable, Identifiable {
    case highestQuality, smallestFile, largestFile, addonOrder

    var id: String { rawValue }

    var title: String {
        switch self {
        case .highestQuality: return "Highest quality"
        case .smallestFile: return "Smallest file"
        case .largestFile: return "Largest file"
        case .addonOrder: return "Addon order"
        }
    }

    var detail: String {
        switch self {
        case .highestQuality: return "4K first, then HDR, then 1080p"
        case .smallestFile: return "Starts faster and uses less data"
        case .largestFile: return "Usually the highest bitrate"
        case .addonOrder: return "Grouped by addon, like before"
        }
    }
}

/// "Use for every title": the sort is remembered on this Apple TV; otherwise each title starts in addon order.
enum StreamSortPreferences {
    private static let rememberKey = "nuvio.streams.sort.remember"
    private static let modeKey = "nuvio.streams.sort.mode"

    static var remember: Bool { UserDefaults.standard.bool(forKey: rememberKey) }

    static var initialMode: StreamSortMode {
        guard remember, let raw = UserDefaults.standard.string(forKey: modeKey) else { return .addonOrder }
        return StreamSortMode(rawValue: raw) ?? .addonOrder
    }

    static func save(remember: Bool, mode: StreamSortMode) {
        UserDefaults.standard.set(remember, forKey: rememberKey)
        if remember { UserDefaults.standard.set(mode.rawValue, forKey: modeKey) }
        else { UserDefaults.standard.removeObject(forKey: modeKey) }
    }
}

/// Stable sorts: streams that tie keep their addon order, and unknown sizes or qualities go last.
enum StreamSorter {
    static func sorted(_ streams: [AddonStream], by mode: StreamSortMode) -> [AddonStream] {
        guard streams.count > 1, mode != .addonOrder else { return streams }
        let indexed = Array(streams.enumerated())
        switch mode {
        case .highestQuality:
            let keys = indexed.map { (key: qualityKey($0.element), offset: $0.offset, stream: $0.element) }
            return keys.sorted { a, b in
                if a.key.resolution != b.key.resolution { return a.key.resolution > b.key.resolution }
                if a.key.hdr != b.key.hdr { return a.key.hdr > b.key.hdr }
                if (a.key.size ?? -1) != (b.key.size ?? -1) { return (a.key.size ?? -1) > (b.key.size ?? -1) }
                return a.offset < b.offset
            }.map(\.stream)
        case .smallestFile, .largestFile:
            let keys = indexed.map { (size: size(of: $0.element), offset: $0.offset, stream: $0.element) }
            return keys.sorted { a, b in
                switch (a.size, b.size) {
                case let (x?, y?) where x != y: return mode == .smallestFile ? x < y : x > y
                case (nil, _?): return false
                case (_?, nil): return true
                default: return a.offset < b.offset
                }
            }.map(\.stream)
        case .addonOrder:
            return streams
        }
    }

    private struct QualityKey {
        let resolution: Int
        let hdr: Int
        let size: Int64?
    }

    private static func text(_ stream: AddonStream) -> String {
        [stream.name, stream.title, stream.description_, stream.behaviorHints?.filename].compactMap { $0 }.joined(separator: " ")
    }

    /// 4K first, then HDR (Dolby Vision above plain HDR), then 1080p and down; larger files break ties.
    private static func qualityKey(_ stream: AddonStream) -> QualityKey {
        let lower = text(stream).lowercased()
        let hdr: Int
        if lower.range(of: #"(?<![a-z0-9])(dv|dovi|dolby[ ._-]?vision)(?![a-z0-9])"#, options: .regularExpression) != nil { hdr = 2 }
        else if lower.range(of: #"(?<![a-z0-9])(hdr(10\+?|10plus)?|hlg)(?![a-z0-9])"#, options: .regularExpression) != nil { hdr = 1 }
        else { hdr = 0 }
        // What RemuxDB probed of a Usenet release's file beats what its name says.
        if let probe = stream.remuxDb, probe.resolution > 0 {
            return QualityKey(resolution: Int(probe.resolution), hdr: Int(probe.hdrRank), size: size(of: stream))
        }
        return QualityKey(resolution: max(0, Int(stream.qualityRank)), hdr: hdr, size: size(of: stream))
    }

    /// The file size: the stream's own (or a Usenet pack's per-episode share), else the first size its text names.
    static func size(of stream: AddonStream) -> Int64? {
        if let bytes = stream.behaviorHints?.videoSize?.int64Value, bytes > 0 { return bytes }
        let source = text(stream)
        guard let regex = try? NSRegularExpression(pattern: #"(\d+(?:[.,]\d+)?)\s*(TB|TiB|GB|GiB|MB|MiB)\b"#, options: [.caseInsensitive]),
              let match = regex.firstMatch(in: source, range: NSRange(source.startIndex..., in: source)),
              let numberRange = Range(match.range(at: 1), in: source),
              let unitRange = Range(match.range(at: 2), in: source),
              let number = Double(source[numberRange].replacingOccurrences(of: ",", with: "."))
        else { return nil }
        let unit = source[unitRange].uppercased()
        let factor: Double = unit.hasPrefix("T") ? 1_099_511_627_776 : unit.hasPrefix("G") ? 1_073_741_824 : 1_048_576
        return Int64(number * factor)
    }
}

/// The sort choices, with "Use for every title".
struct StreamSortSheet: View {
    @Binding var mode: StreamSortMode
    let onDone: () -> Void
    @State private var remember = StreamSortPreferences.remember

    var body: some View {
        NavigationStack {
            GlassList {
                Section("Sort streams") {
                    ForEach(StreamSortMode.allCases) { option in
                        Button {
                            mode = option
                            StreamSortPreferences.save(remember: remember, mode: option)
                            onDone()
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(option.title)
                                    Text(option.detail).font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer()
                                if option == mode { Image(systemName: "checkmark") }
                            }
                        }
                    }
                }
                Section {
                    Toggle("Use for every title", isOn: Binding(get: { remember }, set: { value in
                        remember = value
                        StreamSortPreferences.save(remember: value, mode: mode)
                    }))
                } footer: {
                    Text("Remember this sort next time.")
                }
            }
            .frame(maxWidth: 1100)
        }
    }
}
