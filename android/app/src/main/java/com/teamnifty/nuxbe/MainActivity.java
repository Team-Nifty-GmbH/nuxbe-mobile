package com.teamnifty.nuxbe;

import android.app.DownloadManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.Nullable;
import androidx.core.view.WindowCompat;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.Bridge;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebChromeClient;
import com.getcapacitor.CapConfig;
import com.getcapacitor.JSObject;
import com.getcapacitor.MessageHandler;

import org.json.JSONException;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;

public class MainActivity extends BridgeActivity {

    private static final String BRIDGE_NAME = "androidBridge";
    private static final Set<String> LOCAL_ORIGINS = Set.of("https://localhost:443", "http://localhost:80");

    private final Set<String> bridgeOrigins = new HashSet<>();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        registerPlugin(NuxbeSharePlugin.class);
        if (!Intent.ACTION_MAIN.equals(getIntent().getAction())) {
            skipLaunchSplash();
        }
        super.onCreate(savedInstanceState);
        // Before the first page loads
        connectPlugins();
        EdgeToEdge.enable(this);
        createNotificationChannel();
        ShareIntentHandler.cleanupOldFiles(this);
        // A file opened with nuxbe replaces waiting ones, and with them the server they are for
        ShareIntentHandler.handleIntent(this, getIntent());
        ShareIntentHandler.applyServer(this);
        allowBridgeOnServers();
        setupPullToRefresh();
        setupDownloads();

        // Ensure the system handles the status bar - content below it
        WindowCompat.setDecorFitsSystemWindows(getWindow(), true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        checkNotification(intent);
        super.onNewIntent(intent);

        // ShareActivity left files and opens the app, or a file was opened with nuxbe
        if (isFromShareCard(intent) || ShareIntentHandler.handleIntent(this, intent)) {
            ShareIntentHandler.applyServer(this);
            openShareTarget();
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        // The card was closed with files waiting for the app
        if (ShareIntentHandler.applyServer(this)) {
            openShareTarget();
        }
    }

    private void openShareTarget() {
        String serverUrl = getSavedServerUrl();
        if (serverUrl != null && !serverUrl.isEmpty()) {
            String target = serverUrl + "/mobile/share-target";
            WebView webView = bridge.getWebView();
            webView.post(() -> webView.loadUrl(target));
        }
    }

    /**
     * A notification of a known server goes to the open page. For any other server the start
     * page of the app takes over, it asks before it connects.
     */
    private void checkNotification(Intent intent) {
        if (!intent.hasExtra("google.message_id")) {
            return;
        }

        String server = intent.getStringExtra("url");
        String path = intent.getStringExtra("path");
        boolean isUsable = server != null && server.matches("(?i)https?://[^/\\\\?#\\s]+/?")
                && PagePath.isValid(path);
        boolean isWebLink = intent.hasCategory(Intent.CATEGORY_BROWSABLE);

        if (!isWebLink && isUsable && ShareCredentials.known(this).containsKey(ShareCredentials.origin(server))) {
            return;
        }

        intent.removeExtra("google.message_id");
        if (isWebLink || !isUsable) {
            return;
        }

        intent.setAction(Intent.ACTION_VIEW).setData(new Uri.Builder().scheme("nuxbe").authority("open")
                .appendQueryParameter("server", server)
                .appendQueryParameter("path", path)
                .build());

        WebView webView = bridge.getWebView();
        if (webView.getUrl() != null && !"localhost".equals(Uri.parse(webView.getUrl()).getHost())) {
            webView.post(() -> webView.loadUrl(bridge.getLocalUrl()));
        }
    }

    private static boolean isFromShareCard(Intent intent) {
        return "nuxbe".equals(intent.getScheme()) && intent.getData() != null
                && "share-target".equals(intent.getData().getHost());
    }

    /**
     * When a file or the share card starts the app and not its icon, the splash plugin never lets
     * the page draw and the app stays blank.
     */
    private void skipLaunchSplash() {
        try {
            config = CapConfig.loadDefault(this);
            config.getPluginConfiguration("SplashScreen").getConfigJSON().put("launchShowDuration", 0);
        } catch (JSONException e) {
            Log.w("MainActivity", "Could not skip the splash screen", e);
        }
    }

    private void setupPullToRefresh() {
        SwipeRefreshLayout swipeRefreshLayout = findViewById(R.id.swipeRefreshLayout);
        if (swipeRefreshLayout == null) return;

        WebView webView = bridge.getWebView();

        swipeRefreshLayout.setOnRefreshListener(() -> {
            webView.evaluateJavascript("window.location.reload()", value -> {
                swipeRefreshLayout.setRefreshing(false);
            });
        });

        // Only allow pull-to-refresh when WebView is scrolled to top
        swipeRefreshLayout.setOnChildScrollUpCallback((parent, child) -> webView.getScrollY() > 0);
    }

    // A WebView drops every download unless the app takes it over.
    private void setupDownloads() {
        bridge.getWebView().setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            // blob: URLs cannot be fetched from here: the PDF full view, and files a Livewire
            // component returns directly, such as list exports.
            if (!URLUtil.isNetworkUrl(url)) return;

            try {
                String fileName = DownloadFileName.from(url, contentDisposition, mimeType);
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url))
                        .setTitle(fileName)
                        .setMimeType(mimeType == null || mimeType.isEmpty() ? null : mimeType)
                        .addRequestHeader("User-Agent", userAgent)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);

                // Before Android 10 the public folder needs a storage permission, the app folder never does.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                } else {
                    request.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, fileName);
                }

                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null) request.addRequestHeader("Cookie", cookies);

                getSystemService(DownloadManager.class).enqueue(request);
                Toast.makeText(this, fileName, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Log.e("MainActivity", "Could not start download", e);
                Toast.makeText(this, R.string.download_failed, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void createNotificationChannel() {
        // Create notification channel for Android 8.0+ (API 26+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            String channelId = "nuxbe_default_channel";
            CharSequence channelName = "Nuxbe Notifications";
            String channelDescription = "Default channel for Nuxbe push notifications";
            int importance = NotificationManager.IMPORTANCE_HIGH;

            NotificationChannel channel = new NotificationChannel(channelId, channelName, importance);
            channel.setDescription(channelDescription);
            channel.enableVibration(true);
            channel.enableLights(true);

            NotificationManager notificationManager = getSystemService(NotificationManager.class);
            notificationManager.createNotificationChannel(channel);
        }
    }

    /**
     * Connects the plugins, camera and microphone with the start page and the servers set up in
     * the app. Other pages, like the sign-in of another provider, open without them. Capacitor
     * itself only knows a fixed list of hosts, while servers are added at any time.
     */
    private void connectPlugins() {
        WebView webView = bridge.getWebView();
        webView.setWebChromeClient(new BridgeWebChromeClient(bridge) {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                if (isAppPage(request.getOrigin())) {
                    super.onPermissionRequest(request);
                } else {
                    request.deny();
                }
            }
        });

        // Only the listener below answers
        webView.removeJavascriptInterface(BRIDGE_NAME);
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Log.e("MainActivity", "This WebView is too old for the plugins");
            return;
        }

        WebViewCompat.removeWebMessageListener(webView, BRIDGE_NAME);
        WebViewCompat.addWebMessageListener(webView, BRIDGE_NAME, Set.of("*"),
                (view, message, sourceOrigin, isMainFrame, replyProxy) -> {
                    if (!isMainFrame || !isAppPage(sourceOrigin)) {
                        return;
                    }

                    try {
                        JSObject call = new JSObject(message.getData());
                        MessageHandler.Interceptor handler = bridge.getCallInterceptor(call.getString("type", "message"));
                        if (handler != null) {
                            answerTo(replyProxy);
                            handler.intercept(call);
                        }
                    } catch (Exception e) {
                        Log.e("MainActivity", "Could not handle a plugin call", e);
                    }
                });
    }

    /** Answers go to the page that asked. */
    private void answerTo(JavaScriptReplyProxy page) {
        try {
            Field handler = Bridge.class.getDeclaredField("msgHandler");
            handler.setAccessible(true);
            Field proxy = MessageHandler.class.getDeclaredField("javaScriptReplyProxy");
            proxy.setAccessible(true);
            proxy.set(handler.get(bridge), page);
        } catch (ReflectiveOperationException e) {
            Log.w("MainActivity", "Could not set the reply proxy", e);
        }
    }

    private boolean isAppPage(Uri origin) {
        String page = ShareCredentials.origin(origin.toString());

        return origin.getHost() != null
                && (LOCAL_ORIGINS.contains(page) || ShareCredentials.known(this).containsKey(page));
    }

    /**
     * Injects the Capacitor bridge into the pages of every known server. Capacitor itself only
     * does that for the origins it knows at the start. Takes effect with the next page.
     */
    void allowBridgeOnServers() {
        // Only HTTP(S) origins are valid, custom schemes like capacitor:// are not supported
        Set<String> origins = new HashSet<>(Set.of("https://localhost", "http://localhost"));
        for (ShareCredentials server : ShareCredentials.known(this).values()) {
            try {
                URL url = new URL(server.serverUrl);
                String origin = url.getProtocol() + "://" + ShareCredentials.asciiHost(url.getHost());
                if (url.getPort() != -1 && url.getPort() != url.getDefaultPort()) {
                    origin += ":" + url.getPort();
                }
                origins.add(origin);
            } catch (Exception e) {
                Log.w("MainActivity", "Could not parse server URL: " + server.serverUrl, e);
            }
        }
        // A page must not get the script twice
        origins.removeAll(bridgeOrigins);

        if (origins.isEmpty() || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return;
        }

        try {
            Method getJsInjector = bridge.getClass().getDeclaredMethod("getJSInjector");
            getJsInjector.setAccessible(true);
            Object injector = getJsInjector.invoke(bridge);

            assert injector != null;
            Method getScriptString = injector.getClass().getDeclaredMethod("getScriptString");
            String scriptString = (String) getScriptString.invoke(injector);

            assert scriptString != null;
            WebViewCompat.addDocumentStartJavaScript(bridge.getWebView(), scriptString, origins);
            bridgeOrigins.addAll(origins);

            Log.d("MainActivity", "JS Injection patched for origins: " + origins);
        } catch (Exception e) {
            Log.e("MainActivity", "Error patching JS injection: " + (e.getMessage() != null ? e.getMessage() : ""), e);
        }
    }

    private String getSavedServerUrl() {
        try {
            // Capacitor stores preferences in SharedPreferences
            SharedPreferences prefs = getSharedPreferences("CapacitorStorage", MODE_PRIVATE);
            String savedUrl = prefs.getString("server_url", null);
            Log.d("MainActivity", "Reading saved server URL from SharedPreferences: " + savedUrl);
            return savedUrl;
        } catch (Exception e) {
            Log.w("MainActivity", "Could not read saved server URL from preferences", e);
            return null;
        }
    }
}
