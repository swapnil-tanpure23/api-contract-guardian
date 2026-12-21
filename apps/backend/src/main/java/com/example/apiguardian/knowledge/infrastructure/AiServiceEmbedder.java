package com.example.apiguardian.knowledge.infrastructure;

import com.example.apiguardian.explanation.application.AiServiceClient;
import com.example.apiguardian.explanation.application.AiServiceClient.AiServiceException;
import com.example.apiguardian.knowledge.application.Embedder;
import com.example.apiguardian.knowledge.domain.Vectors;
import java.util.ArrayList;
import java.util.List;

/**
 * Embeddings from the AI service's configured model. The expected model name is configured, and a
 * response for any other model is rejected, so vectors from different models are never mixed.
 */
public class AiServiceEmbedder implements Embedder {

    private static final int BATCH = 64;
    private static final int MAX_CHARS = 8000;

    private final AiServiceClient client;
    private final String model;

    public AiServiceEmbedder(AiServiceClient client, String model) {
        if (model == null || model.isBlank()) {
            throw new IllegalStateException("guardian.ai.embedding-model is required when guardian.ai.embeddings=ai-service");
        }
        this.client = client;
        this.model = model.strip();
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        List<float[]> out = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i += BATCH) {
            List<String> batch = texts.subList(i, Math.min(texts.size(), i + BATCH)).stream()
                    .map(t -> t.length() > MAX_CHARS ? t.substring(0, MAX_CHARS) : t).toList();
            AiServiceClient.EmbeddingResponse response = client.embed(batch);
            if (!model.equals(response.model()) || response.vectors().size() != batch.size()) {
                throw new AiServiceException("AI service embedded with model '" + response.model()
                        + "' but '" + model + "' is configured", false, null);
            }
            for (List<Float> vector : response.vectors()) {
                float[] v = new float[vector.size()];
                for (int d = 0; d < v.length; d++) {
                    v[d] = vector.get(d);
                }
                out.add(Vectors.normalize(v));
            }
        }
        return out;
    }
}
