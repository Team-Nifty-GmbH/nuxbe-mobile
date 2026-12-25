package com.teamnifty.nuxbe;

import android.webkit.URLUtil;

import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DownloadFileName {

    private static final Pattern EXTENDED =
            Pattern.compile("filename\\*\\s*=\\s*utf-8''([^;\\s]+)", Pattern.CASE_INSENSITIVE);

    private DownloadFileName() {}

    static String from(String url, String contentDisposition, String mimeType) {
        String extended = extended(contentDisposition);

        return extended != null ? extended : URLUtil.guessFileName(url, contentDisposition, mimeType);
    }

    // The server names files with umlauts in filename*, which URLUtil only reads since Android 15.
    static String extended(String contentDisposition) {
        if (contentDisposition == null) return null;

        Matcher matcher = EXTENDED.matcher(contentDisposition);
        if (!matcher.find()) return null;

        try {
            // URLDecoder reads a plus as a space, in a header it is a plus.
            String name = URLDecoder.decode(matcher.group(1).replace("+", "%2B"), "UTF-8")
                    .replaceAll("[/\\\\:*?\"<>|\\p{Cntrl}]", "_")
                    .trim();

            return name.isEmpty() || name.equals(".") || name.equals("..") ? null : name;
        } catch (Exception e) {
            return null;
        }
    }
}
