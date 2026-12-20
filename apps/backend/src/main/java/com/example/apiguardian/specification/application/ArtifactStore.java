package com.example.apiguardian.specification.application;

import java.util.Optional;

/**
 * Port: immutable, content-addressed storage for large artifacts (specification documents,
 * reports). Production uses S3-compatible storage; local development uses the filesystem adapter.
 */
public interface ArtifactStore {

    /** Stores bytes under their SHA-256 hash and returns the storage URI. Idempotent. */
    String put(String sha256, byte[] content);

    Optional<byte[]> get(String storageUri);
}
