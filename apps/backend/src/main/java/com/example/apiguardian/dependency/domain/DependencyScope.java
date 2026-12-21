package com.example.apiguardian.dependency.domain;

/** How much of a provider API a dependency covers. See docs/adr/0008-consumer-impact-analysis.md. */
public enum DependencyScope {
    /** Uses the API; which parts is unknown. */
    API,
    /** Calls one operation; optionally only the listed response fields. */
    OPERATION,
    /** Uses a component schema, or one property path inside it. */
    SCHEMA
}
