package com.example.apiguardian.testing.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/**
 * One generated contract test: a request an existing client of the base contract would send, and
 * what it relies on in the answer. Tests of a single value follow the head contract otherwise, so
 * that a refusal is about that value. Pure data, never code (ADR 0011).
 *
 * @param findings fingerprints of the findings this test exercises; empty for supporting checks
 * @param mutating true unless the method is GET or HEAD
 */
public record TestDefinition(String id, String name, Kind kind, String operation, List<String> findings,
                             boolean mutating, Request request, Expect expect) {

    public enum Kind { POSITIVE, BOUNDARY, SERIALIZATION, NEGATIVE, AUTHENTICATION }

    /**
     * @param path       template, e.g. {@code /payments/{paymentId}}
     * @param parameters path, query and header parameters to send
     * @param sendCredentials whether the runner adds the target's configured credentials
     */
    public record Request(String method, String path, List<Param> parameters, String contentType, JsonNode body,
                          boolean sendCredentials) {
    }

    /**
     * @param synthetic the value is made up and has no meaning to the service; a value configured on
     *                  the target replaces it, and a path parameter cannot be sent without one
     */
    public record Param(String in, String name, List<String> values, boolean synthetic) {
    }

    /**
     * @param statuses acceptable status codes, exact ({@code 201}) or ranges ({@code 2XX})
     * @param bodies   what a JSON body must satisfy, by documented status code
     */
    public record Expect(List<String> statuses, Map<String, BodyCheck> bodies) {
    }

    /**
     * @param schema  JSON Schema as the base contract's client understands it
     * @param present paths ({@code *} for array items) of optional properties the head contract drops
     */
    public record BodyCheck(JsonNode schema, List<List<String>> present) {
    }

    /** True if {@code status} matches one of {@code expected}. */
    public static boolean statusMatches(List<String> expected, int status) {
        String s = String.valueOf(status);
        return expected.stream().anyMatch(e -> e.equals(s)
                || (e.length() == 3 && e.toUpperCase(java.util.Locale.ROOT).endsWith("XX") && e.charAt(0) == s.charAt(0)));
    }
}
