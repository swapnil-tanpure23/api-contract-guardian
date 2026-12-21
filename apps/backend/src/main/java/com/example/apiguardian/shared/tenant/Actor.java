package com.example.apiguardian.shared.tenant;

import java.util.Objects;
import java.util.UUID;

/**
 * Who performs an action, for the audit log.
 *
 * @param type   {@code USER} (signed in), {@code DEV} (local trusted-header stub) or {@code SYSTEM}
 * @param userId the user's ID when {@code type} is {@code USER}
 * @param label  human-readable identity (GitHub login, "dev-header", "system")
 */
public record Actor(Type type, UUID userId, String label) {

    public enum Type { USER, DEV, SYSTEM }

    public static final Actor SYSTEM = new Actor(Type.SYSTEM, null, "system");
    public static final Actor DEV = new Actor(Type.DEV, null, "dev-header");

    public Actor {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(label, "label");
    }
}
