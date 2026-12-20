package com.example.apiguardian.specification.domain;

import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;

/** Response keyed by status code (e.g. {@code 200}, {@code 4XX}, {@code default}). */
public record Response(String statusCode, SortedMap<String, MediaType> content, String pointer) {

    public Response {
        content = Collections.unmodifiableSortedMap(new TreeMap<>(content));
    }

    public boolean isSuccess() {
        return statusCode.startsWith("2");
    }
}
