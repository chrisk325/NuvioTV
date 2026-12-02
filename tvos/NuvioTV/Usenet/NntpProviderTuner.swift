import Foundation
import NuvioShared

/// One measured setting: download speed with `connections` connections on `port`.
struct TuneReading: Hashable {
    let port: Int
    let tls: Bool
    let connections: Int
    let mbps: Double
}

struct TuneProgress {
    enum Phase { case limit, port, connections }
    let phase: Phase
    let connections: Int
    let port: Int
    let tls: Bool
    let readings: [TuneReading]
}

struct TuneResult {
    /// Connections the provider accepted before it refused one; nil when no refusal was confirmed.
    let limit: Int?
    let tried: Int
    let port: Int
    let tls: Bool
    /// The allowance to use: within the limit, never lower than needed for the measured speed.
    let connections: Int
    let fastestConnections: Int
    let mbps: Double
    let readings: [TuneReading]
    let downloadedBytes: Int64
}

enum TuneOutcome {
    case success(TuneResult)
    case failed(String)
}

/// Android's TunePlan: the decisions of a tuning run, apart from the network.
enum TunePlan {
    static let probeCapDefault = 100
    static let maxProbe = 200
    static let probeBatch = 8
    static let portConnections = 8
    static let goodEnough = 0.95
    static let portWin = 1.10
    static let gain = 1.03
    static let ladderSteps = [4, 8, 12, 16, 24, 32, 48, 64, 80, 100, 128, 160, 200]
    static let minDrainMs = 3_000.0
    static let maxDrainMs = 15_000.0

    static func probeCap(_ allowance: Int) -> Int { min(max(probeCapDefault, allowance), maxProbe) }

    static func usable(limit: Int?, tried: Int) -> Int {
        guard let limit else { return tried }
        return max(1, limit - max(1, limit / 10))
    }

    static func ladder(_ usable: Int) -> [Int] {
        var out = ladderSteps.filter { $0 < usable }
        if !out.contains(usable) { out.append(usable) }
        return out
    }

    static func ports(port: Int, tls: Bool) -> [(Int, Bool)] {
        var list: [(Int, Bool)] = [(port, tls)]
        let extra: [(Int, Bool)] = tls ? [(563, true), (443, true)] : [(119, false)]
        for candidate in extra where !list.contains(where: { $0.0 == candidate.0 && $0.1 == candidate.1 }) { list.append(candidate) }
        return list
    }

    static func averages(_ readings: [TuneReading], key: (TuneReading) -> Int) -> [Int: Double] {
        Dictionary(grouping: readings, by: key).mapValues { same in same.map(\.mbps).reduce(0, +) / Double(same.count) }
    }

    static func fastestConnections(_ readings: [TuneReading]) -> Int? {
        let speeds = averages(readings) { $0.connections }
        guard let best = speeds.values.max(), best > 0 else { return nil }
        return speeds.filter { $0.value >= best * goodEnough }.keys.min()
    }

    static func recommend(current: Int, fastest: Int, limit: Int?, tried: Int, initial: [Int: Double], repeats: [Int: Double]) -> Int {
        func fasterThanCurrent(_ speeds: [Int: Double]) -> Bool {
            guard let baseline = speeds[current], let candidate = speeds[fastest] else { return false }
            return baseline < candidate * goodEnough
        }
        let wanted = fastest > current && fasterThanCurrent(initial) && fasterThanCurrent(repeats) ? fastest : current
        guard let limit else { return wanted }
        return min(wanted, usable(limit: limit, tried: tried))
    }

    static func countsToRepeat(current: Int, candidate: Int, initial: [Int: Double]) -> [Int] {
        candidate > current && initial[current] != nil ? [current, candidate] : []
    }

    static func stopRising(_ speeds: [Double]) -> Bool {
        guard speeds.count >= 3 else { return false }
        func noGain(_ i: Int) -> Bool { speeds[i] < (speeds[0..<i].max() ?? 0) * gain }
        return noGain(speeds.count - 1) && noGain(speeds.count - 2)
    }

    static func drainMs(connections: Int, pipeline: Int, bodyBytes: Double, bytesPerSecond: Double) -> Double {
        guard bodyBytes > 0, bytesPerSecond > 0 else { return minDrainMs }
        let expected = Double(connections * pipeline) * bodyBytes / bytesPerSecond * 1000
        return min(max(2 * expected, minDrainMs), maxDrainMs)
    }

    static func messageIds(_ nzb: String) -> [String] {
        guard let regex = try? NSRegularExpression(pattern: "<segment\\b[^>]*>\\s*<?([^<>\\s]+?)>?\\s*</segment>") else { return [] }
        return regex.matches(in: nzb, range: NSRange(nzb.startIndex..., in: nzb)).compactMap {
            Range($0.range(at: 1), in: nzb).map { String(nzb[$0]) }
        }
    }
}

/// Counters shared by a step's download workers.
private final class StepCounters: @unchecked Sendable {
    private let lock = NSLock()
    private var _received: Int64 = 0
    private var _bodies = 0
    private var _answered = 0
    private var _missing = 0
    private var _next = 0
    private var _ending = false

    func add(received: Int64 = 0, body: Bool = false, answered: Bool = false, missing: Bool = false) {
        lock.lock(); defer { lock.unlock() }
        _received += received
        if body { _bodies += 1 }
        if answered { _answered += 1 }
        if missing { _missing += 1 }
    }
    var received: Int64 { lock.lock(); defer { lock.unlock() }; return _received }
    var bodies: Int { lock.lock(); defer { lock.unlock() }; return _bodies }
    var answered: Int { lock.lock(); defer { lock.unlock() }; return _answered }
    var missing: Int { lock.lock(); defer { lock.unlock() }; return _missing }
    var ending: Bool {
        get { lock.lock(); defer { lock.unlock() }; return _ending }
        set { lock.lock(); _ending = newValue; lock.unlock() }
    }
    func nextIndex(start: Int) -> Int { lock.lock(); defer { lock.unlock() }; _next += 1; return start + _next }
}

/// Measures a provider's connection limit and the port and connection allowance that download
/// fastest here (Android's NntpProviderTuner), with the articles of SABnzbd's public 1 GB test NZB.
/// Runs only when started from settings; nothing is saved until Apply.
final class NntpProviderTuner {
    static let testNzbUrl = "https://sabnzbd.org/tests/test_download_1GB.nzb"
    private let stepMs = 8_000.0
    private let settleMs = 2_500.0
    private let warmupMs = 1_500.0
    private let minStepMs = 3_000.0
    private let maxStepBytes: Int64 = 250 * 1024 * 1024
    private let minArticles = 50
    private let missingSample = 10

    private let provider: UsenetProvider
    private let allowPrivate: Bool
    private let pipeline: Int
    private let onProgress: @MainActor (TuneProgress) -> Void
    private var readings: [TuneReading] = []
    private var downloaded: Int64 = 0
    private var articles: [String] = []
    private var articleStart = 0
    private var lastFailure: String?
    private var missingArticles = false

    init(provider: UsenetProvider, allowPrivate: Bool, pipeline: Int, onProgress: @escaping @MainActor (TuneProgress) -> Void) {
        self.provider = provider
        self.allowPrivate = allowPrivate
        self.pipeline = max(1, pipeline)
        self.onProgress = onProgress
    }

    private func progress(_ phase: TuneProgress.Phase, _ connections: Int, _ port: Int, _ tls: Bool) {
        let snapshot = TuneProgress(phase: phase, connections: connections, port: port, tls: tls, readings: readings)
        Task { @MainActor in onProgress(snapshot) }
    }

    private func sleep(_ ms: Double) async throws {
        try await Task.sleep(nanoseconds: UInt64(max(0, ms) * 1_000_000))
    }

    func run() async -> TuneOutcome {
        if !allowPrivate && NntpProviderTester.isPrivate(provider.host) {
            return .failed("This is a local address. Turn on Allow self-hosted servers in Usenet settings to use it.")
        }
        let testData = Task { await Self.downloadTestArticles() }
        defer { testData.cancel() }
        do {
            // 1. The limit: sign in batch after batch, holding every connection, until one is refused.
            let cap = TunePlan.probeCap(Int(provider.connections))
            var held: [NntpConnection] = []
            var limit: Int?
            do {
                defer { Self.signOut(held) }
                while held.count < cap {
                    try Task.checkCancellation()
                    progress(.limit, held.count, Int(provider.port), provider.tls)
                    let batch = await openBatch(port: Int(provider.port), tls: provider.tls, count: min(TunePlan.probeBatch, cap - held.count))
                    held += batch.compactMap(\.connection)
                    if let failure = batch.first(where: { $0.connection == nil }) {
                        if held.isEmpty { return .failed(failure.message ?? "The provider could not be reached.") }
                        let retry = await openBatch(port: Int(provider.port), tls: provider.tls, count: 1)[0]
                        if let connection = retry.connection {
                            held.append(connection)
                        } else {
                            if retry.refused && batch.contains(where: \.refused) { limit = held.count }
                            break
                        }
                    }
                }
            }
            let tried = limit.map { $0 + 1 } ?? held.count
            try await sleep(settleMs)

            articles = await testData.value
            if articles.count < minArticles {
                return .failed("The test NZB from sabnzbd.org could not be downloaded.")
            }
            articleStart = Int.random(in: 0..<articles.count)
            let usable = TunePlan.usable(limit: limit, tried: tried)

            // 2. The port, at a few connections.
            let portCount = min(TunePlan.portConnections, usable)
            for (port, tls) in TunePlan.ports(port: Int(provider.port), tls: provider.tls) {
                let reading = try await measure(.port, port: port, tls: tls, connections: portCount)
                if reading == nil && missingArticles {
                    return .failed("This provider doesn't have the test articles, so its speed can't be measured.")
                }
            }
            guard let picked = try await pickPort() else {
                return .failed(lastFailure ?? "Too little arrived to measure a speed.")
            }
            let (port, tls) = picked

            // 3. The connection count on that port.
            var rising: [Double] = []
            for count in TunePlan.ladder(usable) {
                let reading = try await measure(.connections, port: port, tls: tls, connections: count)
                rising.append(reading?.mbps ?? 0)
                if reading == nil && lastFailure != nil && !missingArticles { break }
                if TunePlan.stopRising(rising) { break }
            }
            let current = Int(provider.connections)
            if current <= usable && !readings.contains(where: { $0.port == port && $0.tls == tls && $0.connections == current }) {
                _ = try await measure(.connections, port: port, tls: tls, connections: current)
            }
            let round = readings.filter { $0.port == port && $0.tls == tls }
            let initial = TunePlan.averages(round) { $0.connections }
            guard let candidate = TunePlan.fastestConnections(round) else { return .failed("Too little arrived to measure a speed.") }
            var repeats: [Int: Double] = [:]
            for count in TunePlan.countsToRepeat(current: current, candidate: candidate, initial: initial) {
                if let again = try await measure(.connections, port: port, tls: tls, connections: count), again.connections == count {
                    repeats[count] = again.mbps
                }
            }
            let measured = readings.filter { $0.port == port && $0.tls == tls }
            guard let fastest = TunePlan.fastestConnections(measured) else { return .failed("Too little arrived to measure a speed.") }
            let recommended = TunePlan.recommend(current: current, fastest: fastest, limit: limit, tried: tried, initial: initial, repeats: repeats)
            let speeds = TunePlan.averages(measured) { $0.connections }
            let mbps = speeds[recommended] ?? speeds.filter { $0.key <= recommended }.max { $0.key < $1.key }?.value ?? speeds[fastest] ?? 0
            return .success(TuneResult(limit: limit, tried: tried, port: port, tls: tls, connections: recommended,
                                       fastestConnections: fastest, mbps: mbps, readings: readings, downloadedBytes: downloaded))
        } catch {
            return .failed("Stopped.")
        }
    }

    private func pickPort() async throws -> (Int, Bool)? {
        let working = readings.filter { $0.mbps > 0 }
        guard let count = working.map(\.connections).min() else { return nil }
        var comparable: [TuneReading] = []
        for reading in working {
            if reading.connections == count { comparable.append(reading) }
            else if let again = try await measure(.port, port: reading.port, tls: reading.tls, connections: count), again.connections == count {
                comparable.append(again)
            }
        }
        let current = (Int(provider.port), provider.tls)
        func isCurrent(_ r: TuneReading) -> Bool { r.port == current.0 && r.tls == current.1 }
        let now = comparable.first(where: isCurrent)
        if now == nil && working.contains(where: isCurrent) { return current }
        guard let best = comparable.max(by: { $0.mbps < $1.mbps }) else { return current }
        if let now, best.mbps < now.mbps * TunePlan.portWin { return current }
        return (best.port, best.tls)
    }

    private struct Opened {
        let connection: NntpConnection?
        let refused: Bool
        let message: String?
    }

    private func openBatch(port: Int, tls: Bool, count: Int) async -> [Opened] {
        let username = provider.username, password = provider.password, host = provider.host
        return await withTaskGroup(of: (Int, Opened).self) { group in
            for i in 0..<count {
                group.addTask {
                    let connection = NntpConnection(host: host, port: port, tls: tls)
                    do {
                        try await connection.open()
                        try await connection.signIn(username: username, password: password)
                        return (i, Opened(connection: connection, refused: false, message: nil))
                    } catch let failure as NntpConnection.Failure {
                        connection.close()
                        switch failure {
                        case .refused: return (i, Opened(connection: nil, refused: true, message: "The provider refused the connection."))
                        case .rejected: return (i, Opened(connection: nil, refused: false, message: "The provider rejected the username or password."))
                        case .tls: return (i, Opened(connection: nil, refused: false, message: "The secure (TLS) connection failed."))
                        default: return (i, Opened(connection: nil, refused: false, message: "Could not reach \(host):\(port)."))
                        }
                    } catch {
                        connection.close()
                        return (i, Opened(connection: nil, refused: false, message: "The connection failed."))
                    }
                }
            }
            var results = [Opened?](repeating: nil, count: count)
            for await (i, opened) in group { results[i] = opened }
            return results.map { $0 ?? Opened(connection: nil, refused: false, message: nil) }
        }
    }

    /// Downloads with `connections` connections for a step after a short warm-up; nil when nothing could be measured.
    private func measure(_ phase: TuneProgress.Phase, port: Int, tls: Bool, connections: Int) async throws -> TuneReading? {
        lastFailure = nil
        missingArticles = false
        progress(phase, connections, port, tls)
        let sessions = await openBatch(port: port, tls: tls, count: connections).compactMap(\.connection)
        guard !sessions.isEmpty else {
            lastFailure = "The provider could not be reached on port \(port)."
            try await sleep(settleMs)
            return nil
        }
        let counters = StepCounters()
        let ids = articles
        let start = articleStart
        let depth = pipeline
        let workers = sessions.map { session in
            Task.detached { await Self.download(session, ids: ids, start: start, pipeline: depth, counters: counters) }
        }
        var bytesPerSecond = 0.0
        do {
            try await sleep(warmupMs)
            let startBytes = counters.received
            let began = Date()
            while true {
                try await sleep(100)
                let elapsed = Date().timeIntervalSince(began) * 1000
                if elapsed >= stepMs { break }
                if elapsed >= minStepMs && counters.received - startBytes >= maxStepBytes { break }
            }
            let seconds = Date().timeIntervalSince(began)
            let bytes = counters.received - startBytes
            bytesPerSecond = Double(bytes) / seconds
            var reading: TuneReading?
            if counters.answered >= missingSample && counters.missing * 2 > counters.answered {
                missingArticles = true
                lastFailure = "Missing articles"
            } else if bytes <= 0 {
                lastFailure = "Too slow"
            } else {
                reading = TuneReading(port: port, tls: tls, connections: sessions.count, mbps: Double(bytes) * 8 / 1e6 / seconds)
                readings.append(reading!)
                progress(phase, connections, port, tls)
            }
            let spent = await finish(sessions, workers: workers, counters: counters,
                                     drainMs: TunePlan.drainMs(connections: sessions.count, pipeline: depth,
                                                               bodyBytes: Double(counters.received) / Double(max(1, counters.bodies)),
                                                               bytesPerSecond: bytesPerSecond))
            downloaded += counters.received
            try await sleep(spent.map { settleMs - $0 } ?? settleMs)
            return reading
        } catch {
            _ = await finish(sessions, workers: workers, counters: counters, drainMs: TunePlan.minDrainMs)
            downloaded += counters.received
            throw error
        }
    }

    /// Ends a step: workers send QUIT after their next reply and read what is still due, within `drainMs`.
    private func finish(_ sessions: [NntpConnection], workers: [Task<Void, Never>], counters: StepCounters, drainMs: Double) async -> Double? {
        counters.ending = true
        let began = Date()
        let allDone: Bool = await withTaskGroup(of: Bool.self) { group in
            group.addTask {
                for worker in workers { await worker.value }
                return true
            }
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(drainMs * 1_000_000))
                return false
            }
            let first = await group.next() ?? false
            group.cancelAll()
            return first
        }
        sessions.forEach { $0.close() }
        return allDone ? Date().timeIntervalSince(began) * 1000 : nil
    }

    /// BODY requests, `pipeline` in flight; once ending, QUIT after the next reply, then read what is still due.
    private static func download(_ session: NntpConnection, ids: [String], start: Int, pipeline: Int, counters: StepCounters) async {
        func nextId() -> String { ids[((counters.nextIndex(start: start)) % ids.count + ids.count) % ids.count] }
        var quitting = false
        do {
            for _ in 0..<pipeline { try await session.send("BODY <\(nextId())>") }
            while true {
                let status = try await session.readLine()
                counters.add(answered: true)
                switch status.prefix(3) {
                case "222":
                    let bytes = try await session.skipBody()
                    counters.add(received: Int64(bytes), body: true)
                case "430", "423":
                    counters.add(missing: true)
                default:
                    return
                }
                if quitting { continue }
                if counters.ending {
                    quitting = true
                    try await session.send("QUIT")
                } else {
                    try await session.send("BODY <\(nextId())>")
                }
            }
        } catch {
            // Closed at the end of the step, or the connection failed.
        }
    }

    private static func signOut(_ sessions: [NntpConnection]) {
        for session in sessions {
            Task.detached { await session.quit() }
        }
    }

    static func downloadTestArticles() async -> [String] {
        guard let url = URL(string: testNzbUrl) else { return [] }
        var request = URLRequest(url: url, timeoutInterval: 30)
        request.setValue(AppUserAgent.shared.orDefault(fallback: NuvioUserAgent.default), forHTTPHeaderField: "User-Agent")
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200, data.count <= 4 * 1024 * 1024 else { return [] }
        return TunePlan.messageIds(String(decoding: data, as: UTF8.self))
    }
}
