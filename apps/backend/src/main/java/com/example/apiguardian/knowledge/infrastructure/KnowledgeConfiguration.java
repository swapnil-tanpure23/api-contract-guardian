package com.example.apiguardian.knowledge.infrastructure;

import com.example.apiguardian.explanation.application.AiProperties;
import com.example.apiguardian.explanation.application.AiServiceClient;
import com.example.apiguardian.explanation.infrastructure.HttpAiServiceClient;
import com.example.apiguardian.knowledge.application.Embedder;
import com.example.apiguardian.knowledge.domain.SpecChunker;
import com.example.apiguardian.specification.infrastructure.openapi.ParserLimits;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

@Configuration
public class KnowledgeConfiguration {

    @Bean
    SpecChunker specChunker(ParserLimits limits) {
        return new SpecChunker(limits.maxDocumentChars());
    }

    /** Created on first use, so a disabled AI stage needs no service URL. */
    @Bean
    @Lazy
    AiServiceClient aiServiceClient(AiProperties properties, ObjectMapper json) {
        return new HttpAiServiceClient(properties, json);
    }

    @Bean
    Embedder embedder(AiProperties properties, @Lazy AiServiceClient client) {
        return properties.useAiServiceEmbeddings()
                ? new AiServiceEmbedder(client, properties.embeddingModel())
                : new HashingEmbedderAdapter();
    }
}
