package com.example.apiguardian.specification.domain;

import java.util.Locale;
import java.util.Objects;

/**
 * Identity of an operation across versions: normalized path template + HTTP method.
 *
 * <p>Path parameter names are replaced by positional placeholders so that renaming
 * {@code /payments/{id}} to {@code /payments/{paymentId}} is matched as the same operation.
 */
public record OperationKey(String normalizedPath, String method) implements Comparable<OperationKey> {

    public OperationKey {
        Objects.requireNonNull(normalizedPath, "normalizedPath");
        Objects.requireNonNull(method, "method");
        method = method.toUpperCase(Locale.ROOT);
    }

    public static OperationKey of(String rawPath, String method) {
        return new OperationKey(normalizePath(rawPath), method);
    }

    static String normalizePath(String rawPath) {
        String path = rawPath.strip();
        if (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        StringBuilder out = new StringBuilder();
        int index = 0;
        int i = 0;
        while (i < path.length()) {
            char c = path.charAt(i);
            if (c == '{') {
                int close = path.indexOf('}', i);
                if (close < 0) {
                    out.append(path.substring(i));
                    break;
                }
                out.append("{p").append(index++).append('}');
                i = close + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    @Override
    public int compareTo(OperationKey other) {
        int byPath = normalizedPath.compareTo(other.normalizedPath);
        return byPath != 0 ? byPath : method.compareTo(other.method);
    }

    @Override
    public String toString() {
        return method + " " + normalizedPath;
    }
}
