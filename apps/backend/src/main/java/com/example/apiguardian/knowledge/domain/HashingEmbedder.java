package com.example.apiguardian.knowledge.domain;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic feature-hashing "embedding" (ADR 0009): identifier-aware tokens and adjacent token
 * pairs hashed into {@value #DIMENSIONS} signed buckets, sublinear term frequency, L2-normalized.
 * It is a lexical signal, not a semantic one, and is labelled {@value #MODEL} so it is never compared
 * with vectors from a real embedding model. Needs no network, so local runs and tests are hermetic.
 */
public final class HashingEmbedder {

    public static final String MODEL = "hashing-v1";
    public static final int DIMENSIONS = 256;

    public float[] embed(String text) {
        List<String> tokens = Tokenizer.tokens(text);
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < tokens.size(); i++) {
            counts.merge(tokens.get(i), 1, Integer::sum);
            if (i + 1 < tokens.size()) {
                counts.merge(tokens.get(i) + "_" + tokens.get(i + 1), 1, Integer::sum);
            }
        }
        float[] v = new float[DIMENSIONS];
        counts.forEach((feature, n) -> {
            int h = fnv1a(feature);
            float weight = (float) (1 + Math.log(n)) * (feature.indexOf('_') >= 0 ? 0.5f : 1f);
            v[Math.floorMod(h, DIMENSIONS)] += (h & 0x40000000) == 0 ? weight : -weight;
        });
        return Vectors.normalize(v);
    }

    private static int fnv1a(String s) {
        int h = 0x811c9dc5;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x01000193;
        }
        return h;
    }
}
