package com.example.apiguardian.integration.github.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubClient.RepoRef;
import com.example.apiguardian.integration.github.domain.CheckRun;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** GitHub App client against a local HTTP stub: auth flow, files, check runs, error mapping. */
class GitHubAppClientTest {

    private static final String SHA = "a".repeat(40);
    private static KeyPair keys;
    private static String pkcs8Pem;
    private static String pkcs1Pem;

    private final ObjectMapper json = new ObjectMapper();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private volatile int fileStatus = 200;
    private volatile Map<String, String> fileHeaders = Map.of();
    private HttpServer server;
    private GitHubAppClient client;
    private final RepoRef repo = new RepoRef("77", "acme", "pay ments");

    @BeforeAll
    static void generateKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        byte[] pkcs8 = keys.getPrivate().getEncoded();
        pkcs8Pem = pem("PRIVATE KEY", pkcs8);
        // PKCS#8 for a 2048-bit RSA key = 26-byte header + the PKCS#1 RSAPrivateKey structure.
        byte[] pkcs1 = java.util.Arrays.copyOfRange(pkcs8, 26, pkcs8.length);
        pkcs1Pem = pem("RSA PRIVATE KEY", pkcs1);
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v3";
        client = new GitHubAppClient(url, new GitHubAppJwt("123", pkcs1Pem, Clock.systemUTC()), json,
                Clock.systemUTC(), 1000);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getRawPath() + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        requests.add(ex.getRequestMethod() + " " + path + " " + auth);
        if (path.endsWith("/access_tokens")) {
            tokenRequests.incrementAndGet();
            respond(ex, 201, "{\"token\":\"inst-token\",\"expires_at\":\"" + Instant.now().plusSeconds(3600) + "\"}", Map.of());
        } else if (path.contains("/contents/")) {
            respond(ex, fileStatus, fileStatus == 200 ? "openapi: 3.0.3" : "{}", fileHeaders);
        } else if (path.endsWith("/check-runs") && ex.getRequestMethod().equals("POST")) {
            JsonNode body = json.readTree(ex.getRequestBody());
            requests.add("BODY " + body);
            respond(ex, 201, "{\"id\":555}", Map.of());
        } else {
            JsonNode body = json.readTree(ex.getRequestBody());
            requests.add("BODY " + body);
            respond(ex, 200, "{\"id\":555}", Map.of());
        }
    }

    private static void respond(HttpExchange ex, int status, String body, Map<String, String> headers) throws IOException {
        headers.forEach((k, v) -> ex.getResponseHeaders().add(k, v));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    @Test
    void readsFilesWithACachedInstallationToken() {
        assertThat(client.readFile(repo, "api/open api.yaml", SHA)).contains("openapi: 3.0.3");
        assertThat(client.readFile(repo, "api/open api.yaml", SHA)).isPresent();

        assertThat(tokenRequests).hasValue(1);
        assertThat(requests).anySatisfy(r -> assertThat(r)
                .startsWith("GET /api/v3/repos/acme/pay%20ments/contents/api/open%20api.yaml?ref=" + SHA)
                .endsWith("Bearer inst-token"));
        assertThat(requests.getFirst()).startsWith("POST /api/v3/app/installations/77/access_tokens Bearer ey");
    }

    @Test
    void missingFileIsEmptyAndErrorsAreClassified() {
        fileStatus = 404;
        assertThat(client.readFile(repo, "openapi.yaml", SHA)).isEmpty();

        fileStatus = 403;
        assertThatThrownBy(() -> client.readFile(repo, "openapi.yaml", SHA))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("GITHUB_FORBIDDEN");
                    assertThat(e.permanent()).isTrue();
                });

        fileHeaders = Map.of("x-ratelimit-remaining", "0");
        assertThatThrownBy(() -> client.readFile(repo, "openapi.yaml", SHA))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("GITHUB_RATE_LIMITED");
                    assertThat(e.permanent()).isFalse();
                });

        fileStatus = 502;
        fileHeaders = Map.of();
        assertThatThrownBy(() -> client.readFile(repo, "openapi.yaml", SHA))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.permanent()).isFalse());
    }

    @Test
    void rejectsUnsafeInputsBeforeAnyRequest() {
        assertThatThrownBy(() -> client.readFile(repo, "../secrets", SHA)).isInstanceOf(GitHubApiException.class);
        assertThatThrownBy(() -> client.readFile(repo, "openapi.yaml", "main")).isInstanceOf(GitHubApiException.class);
        assertThatThrownBy(() -> client.readFile(new RepoRef(null, "a", "b"), "x", SHA))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.code()).isEqualTo("GITHUB_NO_INSTALLATION"));
        assertThat(requests).isEmpty();
    }

    @Test
    void createsAndUpdatesCheckRuns() {
        CheckRun run = new CheckRun("Guardian / api.yaml", SHA, "completed", "failure", "2 breaking changes", "summary",
                "text", "https://dash/analyses/1");
        assertThat(client.createCheckRun(repo, run)).isEqualTo(555L);
        client.updateCheckRun(repo, 555L, run);

        assertThat(requests).anySatisfy(r -> assertThat(r).startsWith("POST /api/v3/repos/acme/pay%20ments/check-runs "));
        assertThat(requests).anySatisfy(r -> assertThat(r).startsWith("PATCH /api/v3/repos/acme/pay%20ments/check-runs/555 "));
        assertThat(requests).filteredOn(r -> r.startsWith("BODY")).first().asString()
                .contains("\"name\":\"Guardian / api.yaml\"", "\"head_sha\":\"" + SHA + "\"", "\"conclusion\":\"failure\"",
                        "\"details_url\":\"https://dash/analyses/1\"", "\"title\":\"2 breaking changes\"");
        assertThat(client.blobUrlBase(repo)).isEqualTo("http://127.0.0.1:" + server.getAddress().getPort() + "/acme/pay ments/blob");
    }

    @Test
    void jwtIsSignedWithTheAppKeyInBothPemFormats() throws Exception {
        for (String pem : List.of(pkcs1Pem, pkcs8Pem)) {
            String token = new GitHubAppJwt("123", pem, Clock.systemUTC()).create();
            String[] parts = token.split("\\.");
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(keys.getPublic());
            verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
            JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(parts[1]));
            assertThat(claims.get("iss").asText()).isEqualTo("123");
            assertThat(claims.get("exp").asLong() - claims.get("iat").asLong()).isLessThanOrEqualTo(600);
        }
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }
}
