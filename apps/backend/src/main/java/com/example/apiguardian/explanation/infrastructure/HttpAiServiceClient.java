package com.example.apiguardian.explanation.infrastructure;

import com.example.apiguardian.explanation.application.AiProperties;
import com.example.apiguardian.explanation.application.AiServiceClient;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.MDC;

/** HTTP adapter for the AI service. Bounded by a request timeout; never logs request bodies. */
public class HttpAiServiceClient implements AiServiceClient {

    private static final int MAX_RESPONSE_CHARS = 5_000_000;

    private final HttpClient http;
    private final ObjectMapper json;
    private final URI base;
    private final String token;
    private final Duration timeout;

    public HttpAiServiceClient(AiProperties properties, ObjectMapper json) {
        // HTTP/1.1: the default HTTP/2 client attempts an h2c upgrade on plain http://, which uvicorn rejects.
        this(properties, json, HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).build());
    }

    HttpAiServiceClient(AiProperties properties, ObjectMapper json, HttpClient http) {
        String url = properties.serviceUrl() == null ? "" : properties.serviceUrl().strip();
        if (url.isEmpty()) {
            throw new IllegalStateException("guardian.ai.service-url is required when the AI stage is enabled");
        }
        this.base = URI.create(url.endsWith("/") ? url : url + "/");
        this.token = properties.serviceToken() == null || properties.serviceToken().isBlank() ? null
                : properties.serviceToken();
        this.timeout = properties.timeout();
        this.http = http;
        this.json = json.copy().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    @Override
    public ExplanationResponse explain(ExplanationRequest request) {
        return post("v1/explanations", request, ExplanationResponse.class);
    }

    @Override
    public EmbeddingResponse embed(List<String> texts) {
        return post("v1/embeddings", Map.of("texts", texts), EmbeddingResponse.class);
    }

    @Override
    public WorkflowRunResponse runWorkflow(WorkflowRunRequest request, Duration runTimeout) {
        return post("v1/workflows/runs", request, WorkflowRunResponse.class, runTimeout);
    }

    private <T> T post(String path, Object body, Class<T> type) {
        return post(path, body, type, timeout);
    }

    private <T> T post(String path, Object body, Class<T> type, Duration requestTimeout) {
        HttpRequest.Builder builder;
        try {
            builder = HttpRequest.newBuilder(base.resolve(path))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        } catch (IOException e) {
            throw new AiServiceException("Request could not be serialized", false, e);
        }
        if (token != null) {
            builder.header("X-Internal-Token", token);
        }
        String correlation = MDC.get("correlationId");
        if (correlation != null) {
            builder.header("X-Correlation-Id", correlation);
        }
        HttpResponse<String> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new AiServiceException("AI service timed out", true, e);
        } catch (IOException e) {
            throw new AiServiceException("AI service unreachable: " + e.getClass().getSimpleName(), true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiServiceException("Interrupted", true, e);
        }
        int status = response.statusCode();
        if (status == 429 || status >= 500) {
            throw new AiServiceException("AI service returned HTTP " + status, true, null);
        }
        if (status >= 400) {
            // Contract or auth problem: retrying the same request cannot help.
            throw new AiServiceException("AI service rejected the request with HTTP " + status, false, null);
        }
        if (response.body().length() > MAX_RESPONSE_CHARS) {
            throw new AiServiceException("AI service response too large", false, null);
        }
        try {
            return json.readValue(response.body(), type);
        } catch (IOException e) {
            throw new AiServiceException("AI service returned an unreadable response", false, e);
        }
    }
}
