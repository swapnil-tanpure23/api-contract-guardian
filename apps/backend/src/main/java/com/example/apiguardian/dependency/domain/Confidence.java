package com.example.apiguardian.dependency.domain;

/** Confidence category of an impact match, best first. */
public enum Confidence {
    /** A confirmed dependency at operation or schema scope matches the change. */
    CONFIRMED,
    /** An inferred dependency (e.g. from the consumer's spec) matches the change. */
    INFERRED,
    /** The consumer depends on the whole API; whether it uses the changed part is unknown. */
    POSSIBLE,
    /** Reached through another affected consumer; no evidence says the change propagates. */
    TRANSITIVE;

    public Confidence best(Confidence other) {
        return other == null || ordinal() <= other.ordinal() ? this : other;
    }
}
