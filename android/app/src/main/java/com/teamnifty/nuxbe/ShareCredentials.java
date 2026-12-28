package com.teamnifty.nuxbe;

import android.content.Context;
import android.content.SharedPreferences;
import android.icu.text.IDNA;
import android.net.Uri;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * A server the app knows and, while the user is signed in there, a token that only works for
 * its share target. With this the share card talks to the server on its own. Everything is
 * encrypted with a key that never leaves the Android keystore.
 */
final class ShareCredentials {

    private static final String TAG = "ShareCredentials";
    private static final String KEY_ALIAS = "nuxbe-share-target";
    private static final String PREFS_NAME = "NuxbeShareTarget";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    final String serverUrl;
    final String name;
    /** Null when nobody is signed in there. */
    @Nullable final String token;

    ShareCredentials(String serverUrl, String name, @Nullable String token) {
        this.serverUrl = serverUrl;
        this.name = name;
        this.token = token;
    }

    String host() {
        return Uri.parse(serverUrl).getHost();
    }

    /** The server used last in the app comes first. */
    static synchronized List<ShareCredentials> all(Context context) {
        List<ShareCredentials> servers = new ArrayList<>();
        SharedPreferences prefs = prefs(context);
        String iv = prefs.getString("iv", null);
        String stored = prefs.getString("servers", null);
        if (iv == null || stored == null) {
            return servers;
        }

        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            JSONArray entries = new JSONArray(
                    new String(cipher.doFinal(Base64.decode(stored, Base64.NO_WRAP)), StandardCharsets.UTF_8));

            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                servers.add(new ShareCredentials(
                        entry.getString("serverUrl"),
                        entry.getString("name"),
                        entry.has("token") ? entry.getString("token") : null
                ));
            }
        } catch (Exception e) {
            // A backup restored on another device brings the preferences but not the key
            Log.w(TAG, "Stored credentials are unreadable", e);
            prefs.edit().clear().apply();
            servers.clear();
        }

        return servers;
    }

    /** Drops servers the user removed and puts the current one first, with a new token if there is one. */
    static synchronized void update(Context context, @Nullable String currentUrl, @Nullable String token)
            throws Exception {
        Map<String, ShareCredentials> known = known(context);
        Map<String, String> tokens = new HashMap<>();
        List<String> order = new ArrayList<>();

        String current = origin(currentUrl);
        if (known.containsKey(current)) {
            order.add(current);
        }
        for (ShareCredentials server : all(context)) {
            String origin = origin(server.serverUrl);
            tokens.put(origin, server.token);
            if (known.containsKey(origin) && !order.contains(origin)) {
                order.add(origin);
            }
        }
        if (token != null) {
            tokens.put(current, token);
        }

        List<ShareCredentials> servers = new ArrayList<>();
        for (String origin : order) {
            ShareCredentials server = known.get(origin);
            servers.add(new ShareCredentials(server.serverUrl, server.name, tokens.get(origin)));
        }
        save(context, servers);
    }

    /** Signed out: the server stays, its token goes. */
    static synchronized void removeToken(Context context, @Nullable String url) throws Exception {
        List<ShareCredentials> servers = new ArrayList<>();
        for (ShareCredentials server : all(context)) {
            boolean signedOut = origin(server.serverUrl).equals(origin(url));
            servers.add(new ShareCredentials(server.serverUrl, server.name, signedOut ? null : server.token));
        }
        save(context, servers);
    }

    /** Every server in the history of the app and the connected one, by origin and without tokens. */
    static Map<String, ShareCredentials> known(Context context) {
        SharedPreferences app = context.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE);
        Map<String, ShareCredentials> servers = new HashMap<>();

        String connected = app.getString("server_url", null);
        if (connected != null && !connected.isEmpty()) {
            servers.put(origin(connected), new ShareCredentials(connected, hostOf(connected), null));
        }

        try {
            JSONArray history = new JSONArray(app.getString("server_history", "[]"));
            for (int i = 0; i < history.length(); i++) {
                String url = history.getJSONObject(i).getString("url");
                String name = history.getJSONObject(i).optString("appName", url);
                // Without a name the history repeats the address
                servers.put(origin(url), new ShareCredentials(url, name.equals(url) ? hostOf(url) : name, null));
            }
        } catch (JSONException e) {
            Log.w(TAG, "Server history is unreadable", e);
        }

        return servers;
    }

    private static void save(Context context, List<ShareCredentials> servers) throws Exception {
        JSONArray entries = new JSONArray();
        for (ShareCredentials server : servers) {
            // put drops the key for a null token
            entries.put(new JSONObject()
                    .put("serverUrl", server.serverUrl)
                    .put("name", server.name)
                    .put("token", server.token));
        }

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] encrypted = cipher.doFinal(entries.toString().getBytes(StandardCharsets.UTF_8));

        prefs(context).edit()
                .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("servers", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .apply();
    }

    private static String hostOf(String url) {
        String host = Uri.parse(url).getHost();

        return host == null ? url : host;
    }

    static String origin(@Nullable String url) {
        Uri uri = Uri.parse(url == null ? "" : url);
        int port = uri.getPort() != -1 ? uri.getPort() : "http".equals(uri.getScheme()) ? 80 : 443;

        return (uri.getScheme() + "://" + asciiHost(uri.getHost()) + ":" + port).toLowerCase(java.util.Locale.ROOT);
    }

    /** The web view names a host with umlauts in its ASCII form, the user does not. */
    static String asciiHost(@Nullable String host) {
        if (host == null) {
            return "";
        }

        IDNA.Info info = new IDNA.Info();
        String ascii = IDNA.getUTS46Instance(IDNA.NONTRANSITIONAL_TO_ASCII)
                .nameToASCII(host, new StringBuilder(), info).toString();

        return info.hasErrors() ? host : ascii;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static SecretKey key() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        SecretKey existing = (SecretKey) keyStore.getKey(KEY_ALIAS, null);
        if (existing != null) {
            return existing;
        }

        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());

        return generator.generateKey();
    }
}
