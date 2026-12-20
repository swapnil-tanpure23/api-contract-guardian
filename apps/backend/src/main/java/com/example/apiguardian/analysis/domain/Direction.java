package com.example.apiguardian.analysis.domain;

/**
 * Which side of the exchange a schema change is on. Compatibility semantics differ:
 * narrowing what a server accepts (request) breaks clients; narrowing what it returns (response)
 * usually does not, and vice versa.
 */
public enum Direction {
    REQUEST,
    RESPONSE,
    OPERATION
}
