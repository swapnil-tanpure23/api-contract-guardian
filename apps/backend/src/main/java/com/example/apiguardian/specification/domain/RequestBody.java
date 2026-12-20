package com.example.apiguardian.specification.domain;

import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;

/** Request body keyed by media type. */
public record RequestBody(boolean required, SortedMap<String, MediaType> content, String pointer) {

    public RequestBody {
        content = Collections.unmodifiableSortedMap(new TreeMap<>(content));
    }
}
