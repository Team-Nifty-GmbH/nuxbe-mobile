import UIKit
import Capacitor
import Firebase
import FirebaseMessaging
import UniformTypeIdentifiers

// Capacitor Notification Names Extension
extension Notification.Name {
    static let capacitorDidReceiveNotification = Notification.Name("CapacitorDidReceiveNotification")
    static let capacitorDidReceiveNotificationResponse = Notification.Name("CapacitorDidReceiveNotificationResponse")
}

@main
class AppDelegate: UIResponder, UIApplicationDelegate, MessagingDelegate {

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        // Firebase initialisieren
        FirebaseApp.configure()

        // FCM Delegate setzen
        Messaging.messaging().delegate = self

        // WICHTIG: NICHT den UNUserNotificationCenter.delegate setzen!
        // Capacitor macht das automatisch und registriert sich selbst.
        // Wenn wir das hier setzen, überschreiben wir Capacitor.

        // Check if notification permission should be disabled (for UI testing/screenshots)
        // Check both environment variable and launch arguments for compatibility
        let disableNotificationPermission = ProcessInfo.processInfo.environment["DISABLE_NOTIFICATION_PERMISSION"] == "1" ||
                                            ProcessInfo.processInfo.arguments.contains("--disable-notification-permission")

        if !disableNotificationPermission {
            // Push Notifications registrieren
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { granted, error in
                print("FCM: Permission granted: \(granted)")
                if let error = error {
                    print("FCM: Error requesting authorization: \(error)")
                }
            }
            application.registerForRemoteNotifications()
        } else {
            print("FCM: Notification permission request disabled via launch argument")
        }

        // Override point for customization after application launch.
        return true
    }

    // MARK: - FCM Token Handling

    // Wird aufgerufen wenn FCM Token sich ändert
    func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        print("FCM: Token received: \(fcmToken ?? "nil")")

        guard let token = fcmToken else {
            print("FCM: Token is nil")
            return
        }

        // Token in Capacitor Preferences speichern (damit JavaScript es lesen kann)
        UserDefaults.standard.set(token, forKey: "CapacitorStorage.fcm_token")
        print("FCM: Token saved to Capacitor Preferences with key 'fcm_token'")

        // Device Name auch speichern (z.B. "Patrick's iPhone")
        let deviceName = UIDevice.current.name
        UserDefaults.standard.set(deviceName, forKey: "CapacitorStorage.device_name")
        print("FCM: Device name saved: \(deviceName)")

        // Auch das Token direkt ausgeben für Debugging
        print("FCM: ====================================")
        print("FCM: TOKEN: \(token)")
        print("FCM: DEVICE: \(deviceName)")
        print("FCM: ====================================")
    }

    // MARK: - APNs Token Handling

    // Wird aufgerufen wenn APNs Token empfangen wird
    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        print("APNs: Device token received")

        // APNs Token an FCM weiterleiten - WICHTIG für FCM!
        Messaging.messaging().apnsToken = deviceToken
        print("APNs: Token forwarded to FCM")
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        print("APNs: Failed to register: \(error)")
    }

    // MARK: - UNUserNotificationCenterDelegate
    // ENTFERNT: Wir implementieren diese Methoden NICHT mehr hier
    // Capacitor registriert sich selbst als UNUserNotificationCenterDelegate
    // und handhabt Notifications automatisch

    func applicationWillResignActive(_ application: UIApplication) {
        // Sent when the application is about to move from active to inactive state. This can occur for certain types of temporary interruptions (such as an incoming phone call or SMS message) or when the user quits the application and it begins the transition to the background state.
        // Use this method to pause ongoing tasks, disable timers, and invalidate graphics rendering callbacks. Games should use this method to pause the game.
    }

    func applicationDidEnterBackground(_ application: UIApplication) {
        // Use this method to release shared resources, save user data, invalidate timers, and store enough application state information to restore your application to its current state in case it is terminated later.
        // If your application supports background execution, this method is called instead of applicationWillTerminate: when the user quits.
    }

    func applicationWillEnterForeground(_ application: UIApplication) {
        // Called as part of the transition from the background to the active state; here you can undo many of the changes made on entering the background.
    }

    // MARK: - Share Extension Inbox

    /// Moves files the share extension left in the app group container into the
    /// Capacitor cache and stores the same preference keys the Android
    /// ShareIntentHandler uses, then navigates to the share target page.
    func processShareInbox() {
        let fileManager = FileManager.default

        guard let container = fileManager.containerURL(forSecurityApplicationGroupIdentifier: "group.com.teamnifty.nuxbe") else {
            return
        }

        let metaUrl = container.appendingPathComponent("share_inbox.json")
        let inbox = container.appendingPathComponent("share_inbox", isDirectory: true)

        guard let data = try? Data(contentsOf: metaUrl),
              let entries = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]],
              !entries.isEmpty,
              let cachesDir = fileManager.urls(for: .cachesDirectory, in: .userDomainMask).first else {
            return
        }

        let sharedDir = cachesDir.appendingPathComponent("shared_files", isDirectory: true)
        try? fileManager.removeItem(at: sharedDir)

        do {
            try fileManager.createDirectory(at: sharedDir, withIntermediateDirectories: true)
        } catch {
            print("SHARE: Failed to create shared_files directory: \(error)")
            return
        }

        var meta: [[String: Any]] = []

        for entry in entries {
            guard let fileName = entry["path"] as? String else { continue }

            let source = inbox.appendingPathComponent(fileName)
            let target = sharedDir.appendingPathComponent(fileName)

            do {
                try fileManager.moveItem(at: source, to: target)
            } catch {
                print("SHARE: Failed to move shared file from inbox: \(error)")
                continue
            }

            meta.append([
                "name": entry["name"] ?? fileName,
                "mimeType": entry["mimeType"] ?? "application/octet-stream",
                "size": entry["size"] ?? 0,
                "path": "shared_files/\(fileName)",
                // No other server may get the file, see showWebView in app.js
                "server": entry["server"] ?? "",
            ])
        }

        try? fileManager.removeItem(at: metaUrl)
        try? fileManager.removeItem(at: inbox)

        guard !meta.isEmpty,
              let json = try? JSONSerialization.data(withJSONObject: meta),
              let jsonString = String(data: json, encoding: .utf8) else {
            return
        }

        UserDefaults.standard.set(jsonString, forKey: "CapacitorStorage.pending_shared_files")
        UserDefaults.standard.set("1", forKey: "CapacitorStorage.pending_share_redirect")
        print("SHARE: Imported \(meta.count) shared file(s) from extension inbox")

        // The files belong to the server chosen in the share card
        let connected = UserDefaults.standard.string(forKey: "CapacitorStorage.server_url")
        let chosen = entries.first?["server"] as? String ?? ""
        let switched = !chosen.isEmpty && URL(string: chosen)?.origin != connected.flatMap(URL.init(string:))?.origin
        if switched {
            UserDefaults.standard.set(chosen, forKey: "CapacitorStorage.server_url")
        }

        navigateToShareTargetIfRunning(fromOtherServer: switched)
    }

    func applicationWillTerminate(_ application: UIApplication) {
        // Called when the application is about to terminate. Save data if appropriate. See also applicationDidEnterBackground:.
    }

    // MARK: - Opened URLs (delivered by SceneDelegate)

    /// Opened files and the share extension hand-off are handled here, every other URL by Capacitor.
    func isOwnURL(_ url: URL) -> Bool {
        url.isFileURL || (url.scheme == "nuxbe" && url.host == "share-target")
    }

    func handleOwnURL(_ url: URL) -> Bool {
        // Files opened via "Open in Nuxbe" (Files, Mail, ...) arrive as file URLs.
        // They are cached for the Flux share target page, mirroring the Android ShareIntentHandler.
        if url.isFileURL {
            handleSharedFile(url: url)
            return true
        }

        // Hand-off from the share extension: files are waiting in the app group inbox
        if isOwnURL(url) {
            processShareInbox()
            return true
        }

        return false
    }

    // MARK: - Share Target Handling

    private func handleSharedFile(url: URL) {
        // This file replaces those of the share card, otherwise they would replace it right away
        if let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.teamnifty.nuxbe") {
            try? FileManager.default.removeItem(at: container.appendingPathComponent("share_inbox.json"))
        }

        let needsScope = url.startAccessingSecurityScopedResource()
        defer {
            if needsScope {
                url.stopAccessingSecurityScopedResource()
            }
        }

        let fileManager = FileManager.default

        guard let cachesDir = fileManager.urls(for: .cachesDirectory, in: .userDomainMask).first else {
            return
        }

        let sharedDir = cachesDir.appendingPathComponent("shared_files", isDirectory: true)
        try? fileManager.removeItem(at: sharedDir)

        do {
            try fileManager.createDirectory(at: sharedDir, withIntermediateDirectories: true)
        } catch {
            print("SHARE: Failed to create shared_files directory: \(error)")
            return
        }

        let stamp = Int(Date().timeIntervalSince1970 * 1000)
        let sanitizedName = url.lastPathComponent.replacingOccurrences(
            of: "[^a-zA-Z0-9._-]",
            with: "_",
            options: .regularExpression
        )
        let target = sharedDir.appendingPathComponent("\(stamp)_0_\(sanitizedName)")

        do {
            try fileManager.copyItem(at: url, to: target)
        } catch {
            print("SHARE: Failed to copy shared file: \(error)")
            return
        }

        let size = ((try? fileManager.attributesOfItem(atPath: target.path)[.size] as? NSNumber) ?? nil)?.intValue ?? 0
        let mimeType = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"

        let meta: [[String: Any]] = [[
            "name": url.lastPathComponent,
            "mimeType": mimeType,
            "size": size,
            "path": "shared_files/\(target.lastPathComponent)",
        ]]

        guard let data = try? JSONSerialization.data(withJSONObject: meta),
              let json = String(data: data, encoding: .utf8) else {
            return
        }

        UserDefaults.standard.set(json, forKey: "CapacitorStorage.pending_shared_files")
        UserDefaults.standard.set("1", forKey: "CapacitorStorage.pending_share_redirect")
        print("SHARE: Cached shared file \(url.lastPathComponent)")

        navigateToShareTargetIfRunning()
    }

    private func navigateToShareTargetIfRunning(fromOtherServer: Bool = false) {
        guard let serverUrl = UserDefaults.standard.string(forKey: "CapacitorStorage.server_url"),
              !serverUrl.isEmpty,
              let window = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first,
              let bridgeViewController = window.rootViewController as? CAPBridgeViewController,
              let webView = bridgeViewController.webView,
              let current = webView.url,
              let serverHost = URL(string: serverUrl)?.host,
              // On the local start page the app takes the files along when it connects
              current.host == serverHost || (fromOtherServer && current.scheme?.hasPrefix("http") == true),
              let target = URL(string: serverUrl + "/mobile/share-target") else {
            return
        }

        DispatchQueue.main.async {
            webView.load(URLRequest(url: target))
        }
    }

}
