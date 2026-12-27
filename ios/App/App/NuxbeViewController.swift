import UIKit
import WebKit
import Capacitor

class NuxbeViewController: CAPBridgeViewController {

    private let refreshControl = UIRefreshControl()

    override func capacitorDidLoad() {
        bridge?.registerPluginInstance(NuxbeSharePlugin())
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
