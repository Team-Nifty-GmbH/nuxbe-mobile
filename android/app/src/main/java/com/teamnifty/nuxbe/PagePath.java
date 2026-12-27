package com.teamnifty.nuxbe;

import androidx.annotation.Nullable;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;

final class PagePath {

    private PagePath() {
    }

    /** A plain page path of a server. */
    static boolean isValid(@Nullable String path) {
        if (path == null || !path.matches("/[^\\p{Cntrl}]*")) {
            return false;
        }

        String page = path.split("[?#]", 2)[0];
        if (page.contains("//") || page.contains("\\")) {
            return false;
        }

        try {
            return !URLDecoder.decode(page, "UTF-8").contains("login-mobile");
        } catch (IllegalArgumentException | UnsupportedEncodingException e) {
            return false;
        }
    }
}
