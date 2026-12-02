import Foundation
import Network
import NuvioShared

/// One NNTP connection (Network.framework): line reads, commands, and the timed download the
/// connection tuner uses. Never logs credentials.
final class NntpConnection {
    enum Failure: Error {
        case unreachable, tls, timeout, closed
        case refused(String)
        case rejected(String)
        case response(String)
    }

    private let connection: NWConnection
    private let queue = DispatchQueue(label: "nuvio.nntp")
    private var buffer = Data()

    init(host: String, port: Int, tls: Bool) {
        let tcp = NWProtocolTCP.Options()
        tcp.connectionTimeout = 10
        tcp.noDelay = true
        let parameters = tls ? NWParameters(tls: NWProtocolTLS.Options(), tcp: tcp) : NWParameters(tls: nil, tcp: tcp)
        let endpointHost = NWEndpoint.Host(host.trimmingCharacters(in: CharacterSet(charactersIn: "[]")))
        connection = NWConnection(host: endpointHost, port: NWEndpoint.Port(rawValue: UInt16(clamping: port)) ?? 563, using: parameters)
    }

    func open(timeout: TimeInterval = 12) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            var resumed = false
            let finish: (Result<Void, Error>) -> Void = { result in
                guard !resumed else { return }
                resumed = true
                continuation.resume(with: result)
            }
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready: finish(.success(()))
                case .failed(let error), .waiting(let error):
                    if case .tls = error { finish(.failure(Failure.tls)) } else { finish(.failure(Failure.unreachable)) }
                case .cancelled: finish(.failure(Failure.closed))
                default: break
                }
            }
            connection.start(queue: queue)
            queue.asyncAfter(deadline: .now() + timeout) { finish(.failure(Failure.timeout)) }
        }
    }

    func close() {
        connection.cancel()
    }

    func send(_ line: String) async throws {
        try await sendData(Data((line + "\r\n").utf8))
    }

    func sendData(_ data: Data) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            connection.send(content: data, completion: .contentProcessed { error in
                if error != nil { continuation.resume(throwing: Failure.closed) } else { continuation.resume() }
            })
        }
    }

    private func receiveMore(timeout: TimeInterval) async throws {
        let chunk: Data = try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
            var resumed = false
            let lock = NSLock()
            func finish(_ result: Result<Data, Error>) {
                lock.lock(); defer { lock.unlock() }
                guard !resumed else { return }
                resumed = true
                continuation.resume(with: result)
            }
            connection.receive(minimumIncompleteLength: 1, maximumLength: 256 * 1024) { data, _, complete, error in
                if let data, !data.isEmpty { finish(.success(data)) }
                else if error != nil || complete { finish(.failure(Failure.closed)) }
                else { finish(.success(Data())) }
            }
            queue.asyncAfter(deadline: .now() + timeout) { finish(.failure(Failure.timeout)) }
        }
        buffer.append(chunk)
    }

    /// One response line, without CRLF.
    func readLine(timeout: TimeInterval = 15) async throws -> String {
        while true {
            if let range = buffer.firstRange(of: Data([13, 10])) {
                let line = buffer.subdata(in: buffer.startIndex..<range.lowerBound)
                buffer.removeSubrange(buffer.startIndex..<range.upperBound)
                return String(decoding: line, as: UTF8.self)
            }
            if buffer.count > 64 * 1024 { throw Failure.response("Line too long") }
            try await receiveMore(timeout: timeout)
        }
    }

    /// Reads a multi-line body up to its terminating ".", returning the number of bytes read.
    func skipBody(timeout: TimeInterval = 15) async throws -> Int {
        var total = 0
        while true {
            if let range = buffer.firstRange(of: Data([13, 10, 46, 13, 10])) {
                total += range.upperBound - buffer.startIndex
                buffer.removeSubrange(buffer.startIndex..<range.upperBound)
                return total
            }
            // Keep the last bytes in case the terminator straddles two reads.
            if buffer.count > 8 {
                let keep = 4
                total += buffer.count - keep
                buffer.removeSubrange(buffer.startIndex..<(buffer.endIndex - keep))
            }
            try await receiveMore(timeout: timeout)
        }
    }

    static func code(_ line: String) -> Int { Int(line.prefix(3)) ?? 0 }

    /// Greeting and sign-in, as the engine does it.
    func signIn(username: String, password: String) async throws {
        let greeting = try await readLine()
        let greetingCode = Self.code(greeting)
        guard greetingCode == 200 || greetingCode == 201 else {
            throw Failure.refused(String(greeting.prefix(120)))
        }
        guard !username.isEmpty || !password.isEmpty else { return }
        try await send("AUTHINFO USER \(username)")
        var answer = try await readLine()
        if Self.code(answer) == 381 {
            try await send("AUTHINFO PASS \(password)")
            answer = try await readLine()
        }
        let code = Self.code(answer)
        let text = String(answer.prefix(120))
        if code == 281 { return }
        // "Too many connections" comes as 400, or 482 / 502 naming the connections.
        if code == 400 || ((code == 482 || code == 502) && answer.lowercased().contains("connection")) {
            throw Failure.refused(text)
        }
        if code == 481 || code == 482 || code == 502 { throw Failure.rejected(text) }
        throw Failure.response(text)
    }

    func quit() async {
        try? await send("QUIT")
        _ = try? await readLine(timeout: 2)
        close()
    }
}

/// Settings › Usenet › Test provider: connect, negotiate TLS and sign in with the entered settings.
enum NntpProviderTester {
    /// A local address the engine refuses unless "Allow self-hosted servers" is on.
    static func isPrivate(_ host: String) -> Bool {
        let h = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if h == "localhost" || h.hasSuffix(".local") || h.hasSuffix(".lan") || h.hasSuffix(".home") { return true }
        if h == "::1" || h.hasPrefix("fe80:") || h.hasPrefix("fc") || h.hasPrefix("fd") && h.contains(":") { return true }
        let parts = h.split(separator: ".").compactMap { Int($0) }
        guard parts.count == 4 else { return false }
        switch (parts[0], parts[1]) {
        case (10, _), (127, _), (169, 254), (192, 168), (0, _): return true
        case (172, 16...31), (100, 64...127): return true
        default: return false
        }
    }

    /// nil when the provider signed in; otherwise what went wrong, in words.
    static func test(_ provider: UsenetProvider, allowPrivate: Bool) async -> String? {
        do { try provider.validate() } catch { return (error as NSError).localizedDescription }
        if !allowPrivate && isPrivate(provider.host) {
            return "This is a local address. Turn on Allow self-hosted servers in Usenet settings to use it."
        }
        let connection = NntpConnection(host: provider.host, port: Int(provider.port), tls: provider.tls)
        defer { connection.close() }
        do {
            try await connection.open()
            try await connection.signIn(username: provider.username, password: provider.password)
            await connection.quit()
            return nil
        } catch let failure as NntpConnection.Failure {
            switch failure {
            case .unreachable, .closed: return "Could not reach \(provider.host):\(provider.port). Check the host and port."
            case .timeout: return "\(provider.host) did not answer in time."
            case .tls: return "The secure (TLS) connection failed. Check the port and the TLS setting."
            case .refused(let line): return "The provider refused the connection (\(line)). The account's connection limit may be reached."
            case .rejected: return "The provider rejected the username or password."
            case .response(let line): return "Unexpected answer from the provider: \(line)"
            }
        } catch {
            return "The connection failed."
        }
    }
}
