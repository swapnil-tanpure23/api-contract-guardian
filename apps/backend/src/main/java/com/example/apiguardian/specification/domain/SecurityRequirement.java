package com.example.apiguardian.specification.domain;

import java.util.Collections;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * One security requirement object: all listed schemes must be satisfied together (AND).
 * An operation's list of requirements is alternatives (OR).
 */
public record SecurityRequirement(SortedMap<String, SortedSet<String>> schemes) {

    public SecurityRequirement {
        TreeMap<String, SortedSet<String>> copy = new TreeMap<>();
        schemes.forEach((k, v) -> copy.put(k, Collections.unmodifiableSortedSet(new TreeSet<>(v))));
        schemes = Collections.unmodifiableSortedMap(copy);
    }

    public boolean isAnonymous() {
        return schemes.isEmpty();
    }

    @Override
    public String toString() {
        if (schemes.isEmpty()) {
            return "{}";
        }
        return schemes.entrySet().stream()
                .map(e -> e.getValue().isEmpty() ? e.getKey() : e.getKey() + e.getValue())
                .collect(Collectors.joining(" AND "));
    }
}
