package com.example.apiguardian.explanation.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.apiguardian.explanation.application.AiProperties;
import com.example.apiguardian.explanation.application.AiServiceClient.AiServiceException;
import com.example.apiguardian.explanation.application.AiServiceClient.ContextItem;
import com.example.apiguardian.explanation.application.AiServiceClient.ContextSource;
import com.example.apiguardian.explanation.application.AiServiceClient.ExplanationRequest;
import com.example.apiguardian.explanation.application.AiServiceClient.ExplanationResponse;
import com.example.apiguardian.explanation.application.AiServiceClient.FindingInput;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Wire contract with the AI service (apps/ai-service/app/schemas.py v2) over real HTTP. */
class HttpAiServiceClientTest {

    private static final String RESPONSE = """
            {"analysisId":"a1","status":"COMPLETED","provider":"openai","model":"m","promptVersion":"explain-findings/v2",
             "unsupportedCitations":1,"droppedExplanations":0,"futureField":true,
             "explanations":[{"fingerprint":"abcdef12","summary":"s","consumerImpact":"c","suggestedTests":["t"],
               "evidenceStatus":"GROUNDED","generatedBy":"MODEL",
               "citations":[{"kind":"FINDING","id":"abcdef12","ruleId":"CG-RES-010","pointer":"/p"},
                            {"kind":"CONTEXT","id":"C1","source":{"documentTitle":"Policy","section":"S","line":3}}]}]}
            """;

    private final ObjectMapper json = new ObjectMapper();
    private HttpServer server;
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicReference<String> token = new AtomicReference<>();
    private volatile int status = 200;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/explanations", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            byte[] out = (status == 200 ? RESPONSE : "{\"detail\":\"x\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpAiServiceClient client(String secret) {
        return new HttpAiServiceClient(new AiProperties(true, "http://127.0.0.1:" + server.getAddress().getPort(),
                secret, Duration.ofSeconds(5), "hashing", null, 100, 10,
                new AiProperties.Worker(true, Duration.ofSeconds(1), Duration.ofMinutes(1), 3, Duration.ZERO)), json);
    }

    private static ExplanationRequest request() {
        return new ExplanationRequest("a1", "acme/pay", null,
                List.of(new FindingInput("abcdef12", "CG-RES-010", "BREAKING", "HIGH", "t", "d", "GET /p", "loc",
                        "/b", null, "x", null, "impact", "fix", List.of("C1"))),
                List.of(new ContextItem("C1", "DOCUMENT", "text",
                        new ContextSource(null, null, null, null, 3, "Policy", "S"))));
    }

    @Test
    void sendsTheV2ContractWithTheInternalTokenAndReadsTheResponse() throws Exception {
        ExplanationResponse response = client("s3cret").explain(request());

        assertThat(token.get()).isEqualTo("s3cret");
        JsonNode sent = json.readTree(body.get());
        assertThat(sent.get("analysisId").asText()).isEqualTo("a1");
        JsonNode finding = sent.get("findings").get(0);
        assertThat(finding.get("ruleId").asText()).isEqualTo("CG-RES-010");
        assertThat(finding.get("basePointer").asText()).isEqualTo("/b");
        assertThat(finding.get("clientImpact").asText()).isEqualTo("impact");
        assertThat(finding.get("contextIds").get(0).asText()).isEqualTo("C1");
        assertThat(sent.get("context").get(0).get("source").get("documentTitle").asText()).isEqualTo("Policy");

        assertThat(response.status()).isEqualTo("COMPLETED");
        assertThat(response.unsupportedCitations()).isEqualTo(1);
        assertThat(response.explanations().getFirst().generatedBy()).isEqualTo("MODEL");
        assertThat(response.explanations().getFirst().citations().get(1).source().documentTitle()).isEqualTo("Policy");
    }

    @Test
    void omitsTheTokenWhenUnsetAndClassifiesErrors() {
        status = 503;
        assertThatThrownBy(() -> client("").explain(request()))
                .isInstanceOfSatisfying(AiServiceException.class, e -> assertThat(e.retryable()).isTrue());
        assertThat(token.get()).isNull();
        status = 401;
        assertThatThrownBy(() -> client("wrong").explain(request()))
                .isInstanceOfSatisfying(AiServiceException.class, e -> assertThat(e.retryable()).isFalse());
        server.stop(0);
        assertThatThrownBy(() -> client("s3cret").explain(request()))
                .isInstanceOfSatisfying(AiServiceException.class, e -> assertThat(e.retryable()).isTrue());
    }
}
