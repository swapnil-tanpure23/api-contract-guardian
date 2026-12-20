package com.example.apiguardian.specification.domain;

import java.util.Locale;

/**
 * Parameter identity: location + name. Header names are case-insensitive per HTTP semantics.
 */
public record ParameterKey(String location, String name) implements Comparable<ParameterKey> {

    public ParameterKey {
        location = location.toLowerCase(Locale.ROOT);
        if ("header".equals(location)) {
            name = name.toLowerCase(Locale.ROOT);
        }
    }

    @Override
    public int compareTo(ParameterKey other) {
        int byLocation = location.compareTo(other.location);
        return byLocation != 0 ? byLocation : name.compareTo(other.name);
    }

    @Override
    public String toString() {
        return location + ":" + name;
    }
}
