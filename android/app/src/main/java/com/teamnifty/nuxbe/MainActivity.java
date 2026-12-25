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
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.Nullable;
import androidx.core.view.WindowCompat;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.BridgeActivity;

import java.lang.reflect.Method;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        createNotificationChannel();
        patchJSInjection();
        setupPullToRefresh();
        setupDownloads();

        ShareIntentHandler.cleanupOldFiles(this);
        ShareIntentHandler.handleIntent(this, getIntent());

        // Ensure the system handles the status bar - content below it
        WindowCompat.setDecorFitsSystemWindows(getWindow(), true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);

        if (ShareIntentHandler.handleIntent(this, intent)) {
            String serverUrl = getSavedServerUrl();
            if (serverUrl != null && !serverUrl.isEmpty()) {
                String target = serverUrl + "/mobile/share-target";
                WebView webView = bridge.getWebView();
                webView.post(() -> webView.loadUrl(target));
            }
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

    private void patchJSInjection() {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                Method getJsInjector = bridge.getClass().getDeclaredMethod("getJSInjector");
                getJsInjector.setAccessible(true);
                Object injector = getJsInjector.invoke(bridge);

                assert injector != null;
                Method getScriptString = injector.getClass().getDeclaredMethod("getScriptString");
                String scriptString = (String) getScriptString.invoke(injector);

                Set<String> allowedOrigins = new HashSet<>();
                // Add origins that the Capacitor JS Bridge should be injected into
                // Note: Only HTTP(S) origins are valid, custom schemes like capacitor:// are not supported
                allowedOrigins.add("https://localhost");
                allowedOrigins.add("http://localhost");

                // Get saved server URL from Capacitor Preferences
                String savedServerUrl = getSavedServerUrl();
                if (savedServerUrl != null && !savedServerUrl.isEmpty()) {
                    try {
                        // Extract origin from URL (protocol + host + port)
                        URL url = new URL(savedServerUrl);
                        String origin = url.getProtocol() + "://" + url.getHost();
                        if (url.getPort() != -1 && url.getPort() != url.getDefaultPort()) {
                            origin += ":" + url.getPort();
                        }
                        allowedOrigins.add(origin);
                        Log.d("MainActivity", "Added saved server origin: " + origin);
                    } catch (Exception e) {
                        Log.w("MainActivity", "Could not parse saved server URL: " + savedServerUrl, e);
                    }
                }

                assert scriptString != null;
                WebViewCompat.addDocumentStartJavaScript(bridge.getWebView(), scriptString, allowedOrigins);

                Log.d("MainActivity", "JS Injection patched for origins: " + allowedOrigins);
            }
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
