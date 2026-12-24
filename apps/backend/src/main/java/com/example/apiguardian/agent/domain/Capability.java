package com.example.apiguardian.agent.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** A workflow capability: 256 random bits, handed to the run once; only its SHA-256 is stored. */
public final class Capability {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Capability() {
    }

    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return "wfc_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hash(String capability) {
        return sha256(capability);
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Plausible shape only; the lookup by hash is the real check. */
    public static boolean wellFormed(String capability) {
        return capability != null && capability.length() == 47 && capability.startsWith("wfc_");
    }
}
