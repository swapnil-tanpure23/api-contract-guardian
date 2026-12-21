package com.example.apiguardian.knowledge.infrastructure;

import com.example.apiguardian.knowledge.application.Embedder;
import com.example.apiguardian.knowledge.domain.HashingEmbedder;
import java.util.List;

/** The built-in, network-free embedder (ADR 0009). */
public class HashingEmbedderAdapter implements Embedder {

    private final HashingEmbedder embedder = new HashingEmbedder();

    @Override
    public String model() {
        return HashingEmbedder.MODEL;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        return texts.stream().map(embedder::embed).toList();
    }
}
