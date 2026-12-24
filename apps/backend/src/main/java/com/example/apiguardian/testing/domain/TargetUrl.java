package com.example.apiguardian.testing.domain;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** A base URL tests may be sent to. The runner separately checks the host and its address. */
public final class TargetUrl {

    private TargetUrl() {
    }

    /** @throws IllegalArgumentException when the URL is not a plain http(s) base URL */
    public static String normalize(String raw, boolean allowHttp) {
        URI uri;
        try {
            uri = new URI(raw == null ? "" : raw.strip());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("The base URL is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(allowHttp && scheme.equals("http"))) {
            throw new IllegalArgumentException(allowHttp ? "The base URL must start with http:// or https://"
                    : "The base URL must start with https://");
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("The base URL must be a host with an optional port and path, "
                    + "without credentials, query or fragment");
        }
        String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/+$", "");
        if (path.contains("/..") || path.contains("//")) {
            throw new IllegalArgumentException("The base URL has an invalid path");
        }
        return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + path;
    }
}
