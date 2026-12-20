package com.example.apiguardian.analysis.domain;

/** Compatibility classification of a contract change (spec §4.3). */
public enum Compatibility {
    BREAKING,
    POTENTIALLY_BREAKING,
    NON_BREAKING,
    INFORMATIONAL,
    UNKNOWN;

    /** Default severity for a classification; severity and compatibility are reported separately. */
    public Severity defaultSeverity() {
        return switch (this) {
            case BREAKING -> Severity.HIGH;
            case POTENTIALLY_BREAKING, UNKNOWN -> Severity.MEDIUM;
            case NON_BREAKING -> Severity.LOW;
            case INFORMATIONAL -> Severity.INFO;
        };
    }
}
