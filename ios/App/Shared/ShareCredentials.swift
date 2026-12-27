import Foundation
import Security

let appGroupId = "group.com.teamnifty.nuxbe"

/// A server the app knows and, while the user is signed in there, a token that only works
/// for its share target. With this the share extension talks to the server on its own.
/// The keychain item lives in the app group, which the app and the extension share.
struct ShareCredentials: Codable, Identifiable {
    let serverUrl: URL
    var name: String
    var token: String?

    var id: String { serverUrl.origin }

    private static let query: [CFString: Any] = [
        kSecClass: kSecClassGenericPassword,
        kSecAttrService: "nuxbe-share-target",
        kSecAttrAccount: "credentials",
        kSecAttrAccessGroup: appGroupId,
    ]

    /// The server used last in the app comes first.
    static func all() -> [ShareCredentials] {
        var result: CFTypeRef?
        let search = query.merging([kSecReturnData: true]) { $1 }

        guard SecItemCopyMatching(search as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else {
            return []
        }

        return (try? JSONDecoder().decode([ShareCredentials].self, from: data)) ?? []
    }

    @discardableResult
    static func save(_ servers: [ShareCredentials]) -> OSStatus {
        guard let data = try? JSONEncoder().encode(servers) else { return errSecParam }

        SecItemDelete(query as CFDictionary)

        return SecItemAdd(query.merging([
            kSecValueData: data,
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]) { $1 } as CFDictionary, nil)
    }

    /// Signed out: the server stays, its token goes.
    static func removeToken(of origin: String) {
        save(all().map { server in
            var server = server
            if server.id == origin {
                server.token = nil
            }
            return server
        })
    }
}

extension URL {
    var origin: String {
        "\(scheme ?? "")://\(host ?? ""):\(port ?? (scheme == "http" ? 80 : 443))".lowercased()
    }
}
