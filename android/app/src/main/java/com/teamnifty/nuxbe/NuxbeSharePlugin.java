package com.teamnifty.nuxbe;

import android.content.Context;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * Tells the share card which servers there are and lets the Flux page of each one hand over
 * its share target token.
 */
@CapacitorPlugin(name = "NuxbeShare")
public class NuxbeSharePlugin extends Plugin {

    /** Called by the app itself whenever its list of servers or the connected one changed. */
    @PluginMethod
    public void syncServers(PluginCall call) {
        onPage(call, page -> {
            String connected = getContext()
                    .getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                    .getString("server_url", null);
            ((MainActivity) getActivity()).allowBridgeOnServers();
            ShareCredentials.update(getContext(), connected, null);
            call.resolve();
        });
    }

    @PluginMethod
    public void setCredentials(PluginCall call) {
        String serverUrl = call.getString("serverUrl", "");
        String token = call.getString("token", "");
        if (serverUrl.isEmpty() || token.isEmpty()) {
            call.reject("serverUrl and token are required");
            return;
        }

        onPage(call, page -> {
            // The web view can end up on any page. Only servers the user picked in the
            // app may receive shared files, and each page only speaks for itself.
            String origin = ShareCredentials.origin(page);
            if (!origin.equals(ShareCredentials.origin(serverUrl))
                    || !ShareCredentials.known(getContext()).containsKey(origin)) {
                call.reject("Not a connected server");
                return;
            }

            ShareCredentials.update(getContext(), page, token);
            call.resolve();
        });
    }

    /** Nobody is signed in on the page that calls this. */
    @PluginMethod
    public void clearCredentials(PluginCall call) {
        onPage(call, page -> {
            ShareCredentials.removeToken(getContext(), page);
            ShareCredentials.update(getContext(), page, null);
            call.resolve();
        });
    }

    @PluginMethod
    public void hasCredentials(PluginCall call) {
        onPage(call, page -> {
            ShareCredentials.update(getContext(), page, null);

            boolean found = false;
            for (ShareCredentials server : ShareCredentials.all(getContext())) {
                found |= server.token != null
                        && ShareCredentials.origin(server.serverUrl).equals(ShareCredentials.origin(page));
            }
            call.resolve(new JSObject().put("value", found));
        });
    }

    private interface PageTask {
        void run(String page) throws Exception;
    }

    /** The address of the web view is only available on the main thread. */
    private void onPage(PluginCall call, PageTask task) {
        getActivity().runOnUiThread(() -> {
            try {
                task.run(getBridge().getWebView().getUrl());
            } catch (Exception e) {
                call.reject("Could not store the credentials", e);
            }
        });
    }
}
