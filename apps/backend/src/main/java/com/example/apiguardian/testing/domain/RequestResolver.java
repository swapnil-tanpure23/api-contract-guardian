package com.example.apiguardian.testing.domain;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Turns a definition into the exact request for one target, or says why it cannot be sent. */
public final class RequestResolver {

    /** @param pathAndQuery appended to the target's base URL; already percent-encoded */
    public record Resolved(String pathAndQuery, Map<String, String> headers, String skipReason, String skipMessage) {
        public boolean skipped() {
            return skipReason != null;
        }
    }

    private RequestResolver() {
    }

    public static Resolved resolve(TestDefinition test, boolean allowMutations, Map<String, String> targetValues) {
        if (test.mutating() && !allowMutations) {
            return skip("MUTATION_NOT_ALLOWED", "This target does not allow tests that change data");
        }
        String path = test.request().path();
        StringBuilder query = new StringBuilder();
        Map<String, String> headers = new LinkedHashMap<>();
        for (TestDefinition.Param p : test.request().parameters()) {
            String configured = p.synthetic() ? targetValues.get(p.name()) : null;
            List<String> values = configured != null ? List.of(configured) : p.values();
            switch (p.in()) {
                case "path" -> {
                    if (p.synthetic() && configured == null) {
                        return skip("NO_PARAMETER_VALUE", "Set a value for " + p.name() + " on the target");
                    }
                    String value = values.getFirst();
                    if (value.isEmpty() || value.equals(".") || value.equals("..")) {
                        return skip("NO_PARAMETER_VALUE", "The value for " + p.name() + " cannot be used in a path");
                    }
                    path = path.replace("{" + p.name() + "}", encode(value));
                }
                case "query" -> values.forEach(v -> query.append(query.isEmpty() ? '?' : '&')
                        .append(encode(p.name())).append('=').append(encode(v)));
                default -> {
                    String value = values.getFirst();
                    if (!p.name().matches("[A-Za-z0-9!#$%&'*+.^_`|~-]+") || !value.matches("[\\x20-\\x7e]*")) {
                        return skip("INVALID_HEADER", "A header parameter cannot be sent safely");
                    }
                    headers.put(p.name(), value);
                }
            }
        }
        if (!path.startsWith("/") || path.contains("{") || !path.matches("[\\x21-\\x7e]+") || path.contains("?")
                || path.contains("#") || path.contains("/../") || path.endsWith("/..")) {
            return skip("INVALID_PATH", "The path cannot be sent safely");
        }
        return new Resolved(path + query, headers, null, null);
    }

    private static Resolved skip(String reason, String message) {
        return new Resolved(null, Map.of(), reason, message);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
