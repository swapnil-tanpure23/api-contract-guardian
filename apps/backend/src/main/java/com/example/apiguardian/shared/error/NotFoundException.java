package com.example.apiguardian.shared.error;

/** Resource does not exist <em>or</em> is not visible to the caller's tenant (no existence leak). */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String resource, Object id) {
        super(resource + " " + id + " was not found");
    }
}
