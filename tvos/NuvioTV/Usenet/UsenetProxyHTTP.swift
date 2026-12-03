import Foundation
import Network
import NuvioShared

/// Indexer requests through the indexer proxy (Settings › Usenet › Indexer proxy), so indexers see
/// the proxy's address instead of the Apple TV's. HTTP proxies forward plain requests and tunnel
/// HTTPS with CONNECT, answering the proxy's login challenge; SOCKS5 proxies resolve the indexer's
/// name themselves and take the login in the handshake. Nothing here falls back to a direct
/// connection: a proxy that can't be reached fails the request.
final class UsenetProxyHTTP: NSObject, UsenetProxyTransport, URLSessionTaskDelegate {
    static let shared = UsenetProxyHTTP()

    private let lock = NSLock()
    /// One session per proxy (address and login).
    private var sessions: [String: URLSession] = [:]
    private var credentials: [ObjectIdentifier: URLCredential] = [:]

    func request(
        url: String,
        method: String,
        headers: [String: String],
        proxyUrl: String,
        timeoutSeconds: Double,
        callback: @escaping (UsenetTransportResult) -> Void
    ) -> UsenetTransportCall {
        guard let target = URL(string: url), let proxy = IndexerProxy.companion.parse(raw: proxyUrl),
              let session = session(for: proxy, key: proxyUrl) else {
            callback(UsenetTransportResult(status: 0, headers: [:], body: nil, error: "Invalid proxy"))
            return TaskCall(task: nil)
        }
        var request = URLRequest(url: target, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeoutSeconds)
        request.httpMethod = method
        headers.forEach { request.setValue($0.value, forHTTPHeaderField: $0.key) }
        let task = session.dataTask(with: request) { data, response, error in
            guard let http = response as? HTTPURLResponse else {
                callback(UsenetTransportResult(status: 0, headers: [:], body: nil,
                                               error: error.map { _ in "Could not reach the indexer through the proxy" } ?? "No answer"))
                return
            }
            var fields: [String: String] = [:]
            for (key, value) in http.allHeaderFields {
                if let key = key as? String { fields[key.lowercased()] = "\(value)" }
            }
            let body = data.flatMap { $0.count <= 4 * 1024 * 1024 + 1 ? String(decoding: $0, as: UTF8.self) : nil }
            callback(UsenetTransportResult(status: Int32(http.statusCode), headers: fields, body: body, error: nil))
        }
        task.resume()
        return TaskCall(task: task)
    }

    private func session(for proxy: IndexerProxy, key: String) -> URLSession? {
        lock.lock(); defer { lock.unlock() }
        if let existing = sessions[key] { return existing }
        guard let port = UInt16(exactly: proxy.port) else { return nil }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        if proxy.isSocks {
            var socks = ProxyConfiguration(socksv5Proxy: .hostPort(host: NWEndpoint.Host(proxy.host),
                                                                    port: NWEndpoint.Port(rawValue: port) ?? 1080))
            if proxy.hasCredentials { socks.applyCredential(username: proxy.username, password: proxy.password) }
            config.proxyConfigurations = [socks]
        } else {
            config.connectionProxyDictionary = [
                "HTTPEnable": 1, "HTTPProxy": proxy.host, "HTTPPort": Int(port),
                "HTTPSEnable": 1, "HTTPSProxy": proxy.host, "HTTPSPort": Int(port),
            ]
        }
        let session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        if proxy.hasCredentials {
            credentials[ObjectIdentifier(session)] = URLCredential(user: proxy.username, password: proxy.password, persistence: .forSession)
        }
        // Old proxies' sessions are let go: their login must not linger.
        if sessions.count >= 4 {
            sessions.values.forEach { credentials[ObjectIdentifier($0)] = nil; $0.finishTasksAndInvalidate() }
            sessions.removeAll()
        }
        sessions[key] = session
        return session
    }

    /// The HTTP proxy's login, asked once; a second ask means it was refused.
    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.isProxy() else {
            completionHandler(.performDefaultHandling, nil)
            return
        }
        lock.lock()
        let credential = credentials[ObjectIdentifier(session)]
        lock.unlock()
        if let credential, challenge.previousFailureCount == 0 {
            completionHandler(.useCredential, credential)
        } else {
            completionHandler(.cancelAuthenticationChallenge, nil)
        }
    }

    private final class TaskCall: NSObject, UsenetTransportCall {
        let task: URLSessionTask?
        init(task: URLSessionTask?) { self.task = task }
        func cancel() { task?.cancel() }
    }
}
