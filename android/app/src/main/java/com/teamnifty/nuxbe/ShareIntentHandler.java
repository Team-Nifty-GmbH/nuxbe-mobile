package com.teamnifty.nuxbe;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.annotation.Nullable;

import com.teamnifty.nuxbe.ShareTargetApi.SharedFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Receives files shared into the app (ACTION_SEND / ACTION_SEND_MULTIPLE / ACTION_VIEW),
 * copies them into the cache dir "shared_files/" and stores metadata in the
 * CapacitorStorage SharedPreferences so the Flux web page can read them via the
 * Capacitor Preferences + Filesystem plugins.
 */
public class ShareIntentHandler {

    private static final String TAG = "ShareIntentHandler";
    private static final String CACHE_SUBDIR = "shared_files";
    private static final String PREFS_NAME = "CapacitorStorage";
    private static final String PREFS_KEY_FILES = "pending_shared_files";
    private static final String PREFS_KEY_REDIRECT = "pending_share_redirect";
    private static final String PREFS_KEY_SERVER = "pending_share_server";
    private static final long MAX_AGE_MS = 24L * 60 * 60 * 1000;

    /**
     * Returns true if the intent was a share intent and at least one file was cached.
     */
    public static boolean handleIntent(Context context, Intent intent) {
        if (intent == null) {
            return false;
        }

        List<Uri> uris = extractUris(intent);
        if (uris.isEmpty()) {
            return false;
        }

        List<SharedFile> files = cache(context, uris, intent.getType());
        handOver(context, files, null);

        return !files.isEmpty();
    }

    /**
     * Copies the files of a share intent into the cache. The app does not know them until handOver.
     */
    static List<SharedFile> collect(Context context, Intent intent) {
        return cache(context, extractUris(intent), intent.getType());
    }

    /**
     * Leaves the files for the share target page of the app, on the given server or the connected one.
     */
    static void handOver(Context context, List<SharedFile> files, @Nullable ShareCredentials server) {
        if (files.isEmpty()) {
            return;
        }

        JSONArray meta = new JSONArray();
        for (SharedFile file : files) {
            try {
                // Path relative to the cache dir, readable via Filesystem plugin (directory: CACHE)
                meta.put(new JSONObject()
                        .put("name", file.name)
                        .put("mimeType", file.mimeType)
                        .put("size", file.size)
                        // No other server may get the file, see showWebView in app.js
                        .put("server", server == null ? "" : server.serverUrl)
                        .put("path", CACHE_SUBDIR + "/" + file.file.getName()));
            } catch (JSONException e) {
                Log.e(TAG, "Failed to describe shared file", e);
            }
        }

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(PREFS_KEY_FILES, meta.toString())
            .putString(PREFS_KEY_REDIRECT, "1")
            .putString(PREFS_KEY_SERVER, server == null ? null : server.serverUrl)
            .apply();
    }

    /**
     * Connects the app to the server the waiting files were meant for. Returns true if there were any.
     */
    static boolean applyServer(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String chosen = prefs.getString(PREFS_KEY_SERVER, null);
        if (chosen == null) {
            return false;
        }

        SharedPreferences.Editor editor = prefs.edit().remove(PREFS_KEY_SERVER);
        if (!ShareCredentials.origin(chosen).equals(ShareCredentials.origin(prefs.getString("server_url", null)))) {
            editor.putString("server_url", chosen);
        }
        editor.apply();

        return true;
    }

    /**
     * Takes back handOver, so the app does not offer files that are being sent already.
     */
    static void withdraw(Context context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(PREFS_KEY_FILES)
            .remove(PREFS_KEY_REDIRECT)
            .remove(PREFS_KEY_SERVER)
            .apply();
    }

    static void discard(Context context) {
        withdraw(context);
        deleteContents(new File(context.getCacheDir(), CACHE_SUBDIR));
    }

    private static List<SharedFile> cache(Context context, List<Uri> uris, String intentType) {
        // The files of an earlier share go away here, the app must not look for them anymore
        discard(context);

        File dir = new File(context.getCacheDir(), CACHE_SUBDIR);
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "Could not create cache dir: " + dir);
        }

        List<SharedFile> files = new ArrayList<>();
        long stamp = System.currentTimeMillis();
        int index = 0;

        for (Uri uri : uris) {
            try {
                String name = resolveDisplayName(context, uri);
                String mimeType = resolveMimeType(context, uri, intentType);
                File target = new File(dir, stamp + "_" + index + "_" + sanitize(name));
                long size = copyUriToFile(context, uri, target);

                files.add(new SharedFile(name, mimeType, size, target));
                index++;
            } catch (Exception e) {
                Log.e(TAG, "Failed to cache shared file: " + uri, e);
            }
        }

        Log.d(TAG, "Cached " + files.size() + " shared file(s)");
        return files;
    }

    /**
     * Deletes cached shared files older than 24h. Called on app start.
     */
    public static void cleanupOldFiles(Context context) {
        File dir = new File(context.getCacheDir(), CACHE_SUBDIR);
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        long cutoff = System.currentTimeMillis() - MAX_AGE_MS;
        for (File file : files) {
            if (file.lastModified() < cutoff && !file.delete()) {
                Log.w(TAG, "Could not delete stale shared file: " + file);
            }
        }
    }

    private static List<Uri> extractUris(Intent intent) {
        List<Uri> uris = new ArrayList<>();
        String action = intent.getAction();

        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) {
                uris.add(uri);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                uris.addAll(list);
            }
        } else if (Intent.ACTION_VIEW.equals(action)) {
            Uri data = intent.getData();
            // nuxbe:// deep links also arrive as ACTION_VIEW - only accept file-like URIs
            if (data != null && ("content".equals(data.getScheme()) || "file".equals(data.getScheme()))) {
                uris.add(data);
            }
        }

        return uris;
    }

    private static String resolveDisplayName(Context context, Uri uri) {
        if ("content".equals(uri.getScheme())) {
            try (Cursor cursor = context.getContentResolver()
                    .query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    String name = cursor.getString(0);
                    if (name != null && !name.isEmpty()) {
                        return name;
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Could not resolve display name for " + uri, e);
            }
        }
        String segment = uri.getLastPathSegment();
        return segment != null ? segment : "shared_file";
    }

    private static String resolveMimeType(Context context, Uri uri, String intentType) {
        ContentResolver resolver = context.getContentResolver();
        String type = resolver.getType(uri);
        if (type != null) {
            return type;
        }
        if (intentType != null && !intentType.contains("*")) {
            return intentType;
        }
        return "application/octet-stream";
    }

    private static long copyUriToFile(Context context, Uri uri, File target) throws Exception {
        long total = 0;
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(target)) {
            if (in == null) {
                throw new IllegalStateException("Could not open input stream for " + uri);
            }
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                total += read;
            }
        }
        return total;
    }

    private static String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static void deleteContents(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (!file.delete()) {
                    Log.w(TAG, "Could not delete: " + file);
                }
            }
        }
    }
}
