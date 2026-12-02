import Foundation
import Security
import NuvioShared
import NuvioUsenet

/// The Go Usenet engine, linked as a static library (tvOS can't start Android's sidecar process):
/// `nuvio_usenet_start` runs its loopback HTTP server in this process. The shared core drives it.
final class UsenetEngineBridge: NSObject, UsenetEngineHost {
    static let shared = UsenetEngineBridge()

    var isAvailable: Bool { nuvio_usenet_available() == 1 }

    var nzbCacheDir: String {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        let dir = base.appendingPathComponent("usenet-nzb", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.path
    }

    func start(bootstrapJson: String) -> String {
        var bytes = Array(bootstrapJson.utf8CString)
        return bytes.withUnsafeMutableBufferPointer { buffer -> String in
            guard let record = nuvio_usenet_start(buffer.baseAddress) else {
                return #"{"error":"The Usenet engine did not answer."}"#
            }
            defer { nuvio_usenet_free(record) }
            return String(cString: record)
        }
    }

    func stop() {
        nuvio_usenet_stop()
    }

    /// Empties the engine's NZB cache (Usenet settings › Clear NZB cache).
    static func clearNzbCache() {
        let dir = URL(fileURLWithPath: shared.nzbCacheDir)
        let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? []
        files.forEach { try? FileManager.default.removeItem(at: $0) }
    }

    static func nzbCacheSize() -> Int64 {
        let dir = URL(fileURLWithPath: shared.nzbCacheDir)
        let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return files.reduce(0) { $0 + Int64((try? $1.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
    }
}

/// Provider passwords and indexer API keys (the profile's Usenet sources) live in the Keychain,
/// on this device only: they are never synced or backed up to another device.
final class KeychainStore: NSObject, KeyValueStore {
    private let service: String

    init(service: String) {
        self.service = service
    }

    func getString(key: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func putString(key: String, value: String?) {
        let match: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key
        ]
        guard let value else {
            SecItemDelete(match as CFDictionary)
            return
        }
        let data = Data(value.utf8)
        let update: [String: Any] = [kSecValueData as String: data]
        if SecItemUpdate(match as CFDictionary, update as CFDictionary) == errSecItemNotFound {
            var add = match
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            SecItemAdd(add as CFDictionary, nil)
        }
    }
}
