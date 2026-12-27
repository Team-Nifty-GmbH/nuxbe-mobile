import Capacitor
import Foundation

/// Tells the share extension which servers there are and lets the Flux page of each one
/// hand over its share target token.
@objc(NuxbeSharePlugin)
class NuxbeSharePlugin: CAPPlugin, CAPBridgedPlugin {

    let identifier = "NuxbeSharePlugin"
    let jsName = "NuxbeShare"
    let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "syncServers", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "setCredentials", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "clearCredentials", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "hasCredentials", returnType: CAPPluginReturnPromise),
    ]

    /// Called by the app itself whenever its list of servers or the connected one changed.
    @objc func syncServers(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            Self.update(current: Self.savedServerUrl)
            call.resolve()
        }
    }

    @objc func setCredentials(_ call: CAPPluginCall) {
        guard let token = call.getString("token"), !token.isEmpty,
              let serverUrl = call.getString("serverUrl").flatMap(URL.init(string:)) else {
            call.reject("serverUrl and token are required")
            return
        }

        DispatchQueue.main.async { [weak self] in
            // The web view can end up on any page. Only servers the user picked in the
            // app may receive shared files, and each page only speaks for itself.
            guard let page = self?.webView?.url,
                  page.origin == serverUrl.origin,
                  Self.knownServers()[page.origin] != nil else {
                call.reject("Not a connected server")
                return
            }

            let status = Self.update(current: page, token: token)

            if status == errSecSuccess {
                call.resolve()
            } else {
                call.reject("Keychain error \(status)")
            }
        }
    }

    /// Nobody is signed in on the page that calls this.
    @objc func clearCredentials(_ call: CAPPluginCall) {
        DispatchQueue.main.async { [weak self] in
            if let page = self?.webView?.url {
                ShareCredentials.removeToken(of: page.origin)
                Self.update(current: page)
            }
            call.resolve()
        }
    }

    @objc func hasCredentials(_ call: CAPPluginCall) {
        DispatchQueue.main.async { [weak self] in
            let page = self?.webView?.url
            Self.update(current: page)
            call.resolve(["value": ShareCredentials.all().contains { $0.id == page?.origin && $0.token != nil }])
        }
    }

    private static var savedServerUrl: URL? {
        UserDefaults.standard.string(forKey: "CapacitorStorage.server_url").flatMap(URL.init(string:))
    }

    /// Url and name of every server in the history of the app and of the connected one, by origin.
    private static func knownServers() -> [String: (url: URL, name: String)] {
        var servers: [String: (url: URL, name: String)] = [:]

        if let url = savedServerUrl {
            servers[url.origin] = (url, url.host ?? url.absoluteString)
        }

        let history = UserDefaults.standard.string(forKey: "CapacitorStorage.server_history")?.data(using: .utf8)
            .flatMap { try? JSONSerialization.jsonObject(with: $0) as? [[String: Any]] } ?? []

        for entry in history {
            guard let address = entry["url"] as? String, let url = URL(string: address) else { continue }
            let name = entry["appName"] as? String

            // Without a name the history repeats the address
            servers[url.origin] = (url, name == nil || name == address ? url.host ?? address : name ?? address)
        }

        return servers
    }

    /// Drops servers the user removed and puts the current one first.
    @discardableResult
    private static func update(current: URL?, token: String? = nil) -> OSStatus {
        let known = knownServers()
        var servers = ShareCredentials.all().compactMap { server in
            known[server.id].map { ShareCredentials(serverUrl: $0.url, name: $0.name, token: server.token) }
        }

        if let origin = current?.origin, let server = known[origin] {
            let stored = servers.first { $0.id == origin }?.token
            servers.removeAll { $0.id == origin }
            servers.insert(ShareCredentials(serverUrl: server.url, name: server.name, token: token ?? stored), at: 0)
        }

        return ShareCredentials.save(servers)
    }
}
