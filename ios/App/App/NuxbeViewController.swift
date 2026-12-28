import UIKit
import WebKit
import Capacitor

class NuxbeViewController: CAPBridgeViewController {

    private let refreshControl = UIRefreshControl()
    /// The web view does not keep its delegate
    private var pageAccess: PageAccess?

    override func capacitorDidLoad() {
        bridge?.registerPluginInstance(NuxbeSharePlugin())
        connectPlugins()
    }

    /// Capacitor itself only knows a fixed list of hosts, while servers are added at any time.
    private func connectPlugins() {
        guard let webView, let bridge else { return }

        let controller = webView.configuration.userContentController
        controller.removeScriptMessageHandler(forName: "bridge")

        guard let capacitor = webView.uiDelegate as? WebViewDelegationHandler else { return }

        let pageAccess = PageAccess(capacitor: capacitor, startPage: bridge.config.localURL)
        controller.add(pageAccess, name: "bridge")
        webView.uiDelegate = pageAccess
        self.pageAccess = pageAccess
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        webView?.allowsBackForwardNavigationGestures = true

        if #available(iOS 26.0, *) {
            // Meant for bars floating over the content, here the page starts below the status bar
            webView?.scrollView.topEdgeEffect.isHidden = true
        }

        if ProcessInfo.processInfo.arguments.contains("--screenshot-mode") {
            let script = WKUserScript(
                source: "window.__screenshotMode = true;",
                injectionTime: .atDocumentStart,
                forMainFrameOnly: true
            )
            webView?.configuration.userContentController.addUserScript(script)
        }

        setupPullToRefresh()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        removeSafeAreaBelowStatusBar()
    }

    /// The web view starts right below the status bar. On iPhones with a Dynamic Island the
    /// safe area reaches 8 points further down, and iOS paints that strip over the page.
    private func removeSafeAreaBelowStatusBar() {
        guard let window = view.window else { return }

        let webViewTop = view.convert(view.bounds, to: window).minY
        // Overlaying the status bar the page needs its safe area
        let correction = webViewTop > 0 ? min(0, webViewTop - window.safeAreaInsets.top) : 0

        if additionalSafeAreaInsets.top != correction {
            additionalSafeAreaInsets.top = correction
        }
    }

    private func setupPullToRefresh() {
        guard let scrollView = webView?.scrollView else { return }
        scrollView.bounces = true
        scrollView.alwaysBounceVertical = true
        refreshControl.addTarget(self, action: #selector(handleRefresh), for: .valueChanged)
        scrollView.refreshControl = refreshControl
    }

    @objc private func handleRefresh() {
        webView?.evaluateJavaScript("window.location.reload()") { [weak self] _, _ in
            self?.refreshControl.endRefreshing()
        }
    }
}

/// Connects the plugins, camera and microphone with the start page and the servers set up in the
/// app. Other pages, like the sign-in of another provider, open without them. Everything else
/// goes on to Capacitor.
private class PageAccess: NSObject, WKScriptMessageHandler, WKUIDelegate {

    private let capacitor: WebViewDelegationHandler
    private let startPage: URL

    init(capacitor: WebViewDelegationHandler, startPage: URL) {
        self.capacitor = capacitor
        self.startPage = startPage
    }

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard isAppPage(message.frameInfo.securityOrigin) else {
            // The page would wait forever, for example after a server moved to another address.
            // An answer to the console would be logged there again, without an end.
            if message.frameInfo.isMainFrame,
               let call = message.body as? [String: Any], call["pluginId"] as? String != "Console",
               let id = call["callbackId"] as? String,
               let callbackId = (try? JSONEncoder().encode(id)).map({ String(decoding: $0, as: UTF8.self) }) {
                message.webView?.evaluateJavaScript(
                    "window.Capacitor?.fromNative?.({ callbackId: \(callbackId), success: false, error: { message: 'Not available on this page' } })"
                )
            }
            return
        }

        capacitor.userContentController(controller, didReceive: message)
    }

    func webView(
        _ webView: WKWebView,
        requestMediaCapturePermissionFor origin: WKSecurityOrigin,
        initiatedByFrame frame: WKFrameInfo,
        type: WKMediaCaptureType,
        decisionHandler: @escaping (WKPermissionDecision) -> Void
    ) {
        guard isAppPage(frame.securityOrigin) else {
            decisionHandler(.deny)
            return
        }

        capacitor.webView(webView, requestMediaCapturePermissionFor: origin, initiatedByFrame: frame, type: type, decisionHandler: decisionHandler)
    }

    override func responds(to selector: Selector!) -> Bool {
        super.responds(to: selector) || capacitor.responds(to: selector)
    }

    override func forwardingTarget(for selector: Selector!) -> Any? {
        capacitor
    }

    private func isAppPage(_ page: WKSecurityOrigin) -> Bool {
        let port = page.port != 0 ? page.port : page.protocol == "http" ? 80 : 443
        let origin = "\(page.protocol)://\(page.host):\(port)".lowercased()

        return origin == startPage.origin || NuxbeSharePlugin.knownServers()[origin] != nil
    }
}
