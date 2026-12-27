package com.teamnifty.nuxbe;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The share target API of a Flux server (ShareTargetController in flux-core). Blocking. */
final class ShareTargetApi {

    enum Reason { SIGNED_OUT, UNSUPPORTED, TOO_LARGE, OFFLINE, REFUSED }

    static final class Failure extends Exception {
        final Reason reason;

        /** message is meant for the user and may be null */
        Failure(Reason reason, String message) {
            super(message);
            this.reason = reason;
        }
    }

    static final class SharedFile {
        final String name;
        final String mimeType;
        final long size;
        final File file;

        SharedFile(String name, String mimeType, long size, File file) {
            this.name = name;
            this.mimeType = mimeType;
            this.size = size;
            this.file = file;
        }
    }

    static final class Action {
        final String name;
        final String label;
        final boolean enabled;

        Action(String name, String label, boolean enabled) {
            this.name = name;
            this.label = label;
            this.enabled = enabled;
        }
    }

    static final class Targets {
        final String user;
        final List<Action> actions = new ArrayList<>();

        Targets(String user) {
            this.user = user;
        }
    }

    interface Progress {
        void onProgress(int percent);
    }

    private final ShareCredentials credentials;
    private volatile HttpURLConnection upload;
    private volatile boolean cancelled;

    ShareTargetApi(ShareCredentials credentials) {
        this.credentials = credentials;
    }

    Targets targets(List<SharedFile> files) throws Failure {
        StringBuilder path = new StringBuilder("/api/mobile/share-target/actions?");
        for (SharedFile file : files) {
            path.append("mime_types%5B%5D=").append(Uri.encode(file.mimeType)).append('&');
        }

        try {
            HttpURLConnection connection = open(path.toString());
            JSONObject data = new JSONObject(answer(connection)).getJSONObject("data");
            Targets targets = new Targets(data.getString("user"));
            JSONArray actions = data.getJSONArray("actions");
            for (int i = 0; i < actions.length(); i++) {
                JSONObject action = actions.getJSONObject(i);
                targets.actions.add(new Action(
                        action.getString("name"), action.getString("label"), action.getBoolean("enabled")
                ));
            }

            return targets;
        } catch (JSONException e) {
            throw new Failure(Reason.UNSUPPORTED, null);
        } catch (IOException e) {
            throw new Failure(Reason.OFFLINE, null);
        }
    }

    void run(Action action, List<SharedFile> files, Progress progress) throws Failure {
        String boundary = UUID.randomUUID().toString();
        byte[] end = utf8("--" + boundary + "--\r\n");
        byte[] actionPart = utf8("--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"action\"\r\n\r\n" + action.name + "\r\n");
        List<byte[]> headers = new ArrayList<>();
        long total = actionPart.length + end.length;

        for (SharedFile file : files) {
            byte[] header = fileHeader(boundary, file);
            headers.add(header);
            total += header.length + file.file.length() + 2;
        }

        HttpURLConnection connection = null;
        try {
            connection = open("/api/mobile/share-target");
            upload = connection;
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            // The server answers after it processed the files
            connection.setReadTimeout(180_000);
            connection.setFixedLengthStreamingMode(total);
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

            try (OutputStream out = connection.getOutputStream()) {
                out.write(actionPart);
                long sent = actionPart.length;
                byte[] buffer = new byte[64 * 1024];

                for (int i = 0; i < files.size(); i++) {
                    out.write(headers.get(i));
                    sent += headers.get(i).length;

                    try (InputStream in = new FileInputStream(files.get(i).file)) {
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            if (cancelled) {
                                throw new IOException("cancelled");
                            }
                            out.write(buffer, 0, read);
                            sent += read;
                            progress.onProgress((int) (sent * 100 / total));
                        }
                    }

                    out.write(utf8("\r\n"));
                }

                out.write(end);
            }

            progress.onProgress(100);
            answer(connection);
        } catch (IOException e) {
            // A server that refuses the size may close the connection while we still send
            throw new Failure(status(connection) == 413 ? Reason.TOO_LARGE : Reason.OFFLINE, null);
        }
    }

    /** Stops an upload, the server drops what it got so far. Not on the main thread. */
    void cancel() {
        cancelled = true;
        if (upload != null) {
            upload.disconnect();
        }
    }

    static byte[] fileHeader(String boundary, SharedFile file) {
        String name = file.name.replaceAll("[\\r\\n]", " ").replace("\"", "%22");

        return utf8("--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"files[]\"; filename=\"" + name
                + "\"\r\nContent-Type: " + file.mimeType.replaceAll("[\\r\\n]", "") + "\r\n\r\n");
    }

    private HttpURLConnection open(String path) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(credentials.serverUrl + path).openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(15_000);
        // A redirect means a login page or another host, neither may receive the files
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Authorization", "Bearer " + credentials.token);
        connection.setRequestProperty("Accept", "application/json");

        return connection;
    }

    private static String answer(HttpURLConnection connection) throws IOException, Failure {
        int status = connection.getResponseCode();
        if (status >= 200 && status < 300) {
            return read(connection.getInputStream());
        }

        switch (status) {
            case 401: throw new Failure(Reason.SIGNED_OUT, null);
            case 404:
            case 405: throw new Failure(Reason.UNSUPPORTED, null);
            case 413: throw new Failure(Reason.TOO_LARGE, null);
            case 422: throw new Failure(Reason.REFUSED, firstError(read(connection.getErrorStream())));
            default: throw new Failure(Reason.REFUSED, null);
        }
    }

    private static String firstError(String body) {
        try {
            JSONObject errors = new JSONObject(body).getJSONObject("errors");

            return errors.getJSONArray(errors.keys().next()).getString(0);
        } catch (Exception e) {
            return null;
        }
    }

    private static int status(HttpURLConnection connection) {
        try {
            return connection == null ? 0 : connection.getResponseCode();
        } catch (IOException e) {
            return 0;
        }
    }

    private static String read(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }

            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
