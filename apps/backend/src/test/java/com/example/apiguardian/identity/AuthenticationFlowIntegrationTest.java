package com.example.apiguardian.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.apiguardian.support.IntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Real sign-in flow against a stub GitHub (authorize redirect with PKCE, code exchange, /user),
 * then organization roles, CSRF, installation proof, sign-out and the audit log.
 */
class AuthenticationFlowIntegrationTest extends IntegrationTest {

    private static final HttpServer GITHUB;
    /** OAuth code → GitHub user JSON. The token issued for a code is "tok-" + code. */
    private static final Map<String, String> USERS = Map.of(
            "alice", "{\"id\": 1001, \"login\": \"alice\", \"name\": \"Alice\", \"avatar_url\": \"https://a/1\"}",
            "bob", "{\"id\": 1002, \"login\": \"bob\", \"name\": \"Bob\"}",
            "carol", "{\"id\": 1003, \"login\": \"carol\"}",
            "dave", "{\"id\": 1004, \"login\": \"dave\"}",
            "erin", "{\"id\": 1005, \"login\": \"erin\"}");
    /** Last code_verifier received per code: proves PKCE is used end to end. */
    private static final Map<String, String> VERIFIERS = new ConcurrentHashMap<>();
    /** Users whose token GitHub now rejects (expired or revoked). */
    private static final java.util.Set<String> REVOKED = ConcurrentHashMap.newKeySet();

    static {
        try {
            GITHUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        GITHUB.createContext("/login/oauth/access_token", ex -> {
            Map<String, String> form = form(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String code = form.get("code");
            if (code == null || !USERS.containsKey(code)) {
                send(ex, 400, "{\"error\": \"bad_verification_code\"}");
                return;
            }
            VERIFIERS.put(code, form.getOrDefault("code_verifier", ""));
            send(ex, 200, "{\"access_token\": \"tok-" + code + "\", \"token_type\": \"bearer\", \"scope\": \"\"}");
        });
        GITHUB.createContext("/user", ex -> {
            String who = bearer(ex);
            String path = ex.getRequestURI().getPath();
            if (REVOKED.contains(who)) {
                send(ex, 401, "{\"message\": \"Bad credentials\"}");
            } else if (path.equals("/user") && USERS.containsKey(who)) {
                send(ex, 200, USERS.get(who));
            } else if (path.equals("/user/installations/77/repositories") && "erin".equals(who)) {
                send(ex, 200, "{\"total_count\": 1, \"repositories\": [{\"id\": 555, \"name\": \"Payments\","
                        + " \"owner\": {\"login\": \"Acme\"}}]}");
            } else if (path.startsWith("/user/installations/")) {
                send(ex, 404, "{\"message\": \"Not Found\"}");
            } else {
                send(ex, 401, "{\"message\": \"Bad credentials\"}");
            }
        });
        GITHUB.start();
    }

    @DynamicPropertySource
    static void github(DynamicPropertyRegistry registry) {
        String url = "http://127.0.0.1:" + GITHUB.getAddress().getPort();
        registry.add("guardian.auth.github.client-id", () -> "test-client");
        registry.add("guardian.auth.github.client-secret", () -> "test-secret");
        registry.add("guardian.auth.github.web-url", () -> url);
        registry.add("guardian.github.api-url", () -> url);
    }

    @AfterAll
    static void stop() {
        GITHUB.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    @Test
    void signsInWithGitHubUsingPkceAndKeepsTokensServerSide() throws Exception {
        Browser dave = signIn("dave");

        JsonNode session = dave.json(get("/api/v1/auth/session"), 200);
        assertThat(session.path("authenticated").asBoolean()).isTrue();
        assertThat(session.path("user").path("login").asText()).isEqualTo("dave");
        assertThat(session.path("memberships")).isEmpty();
        assertThat(session.toString()).doesNotContain("tok-dave");
        assertThat(VERIFIERS.get("dave")).as("PKCE code_verifier sent to the token endpoint").hasSizeGreaterThan(40);

        // The provider's numeric ID is the identity; signing in again does not create a second user.
        signIn("dave");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user WHERE external_user_id = '1004'", Long.class))
                .isEqualTo(1);
    }

    @Test
    void anonymousRequestsGetProblemJsonAndCreateNoSession() throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/api/v1/repositories")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(json.readTree(response.getContentAsString()).path("code").asText()).isEqualTo("UNAUTHENTICATED");
        assertThat(response.getCookie("GUARDIAN_SESSION")).isNull();

        JsonNode session = json.readTree(mvc.perform(get("/api/v1/auth/session")).andReturn().getResponse()
                .getContentAsString());
        assertThat(session.path("authenticated").asBoolean()).isFalse();
        assertThat(session.path("signInUrl").asText()).isEqualTo("/oauth2/authorization/github");
    }

    @Test
    void organizationRolesAreEnforcedAndTakeEffectImmediately() throws Exception {
        Browser alice = signIn("alice");
        signIn("bob");
        Browser bob = signIn("bob");

        // Changes need the CSRF token that the session cookie carries.
        assertThat(alice.perform(post("/api/v1/organizations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"Acme\"}"), false).getStatus()).isEqualTo(403);
        UUID acme = UUID.fromString(alice.json(post("/api/v1/organizations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"Acme\"}"), 201).path("id").asText());

        // Sole membership: the organization header may be omitted.
        alice.json(get("/api/v1/repositories"), 200);

        assertThat(alice.json(post("/api/v1/members").header("X-Organization-Id", acme)
                .contentType(MediaType.APPLICATION_JSON).content("{\"login\": \"BOB\", \"role\": \"VIEWER\"}"), 201)
                .path("login").asText()).isEqualTo("bob");
        assertThat(code(alice.perform(post("/api/v1/members").header("X-Organization-Id", acme)
                .contentType(MediaType.APPLICATION_JSON).content("{\"login\": \"nobody\", \"role\": \"VIEWER\"}"), true)))
                .isEqualTo("NOT_FOUND");

        // Viewer can read, cannot change.
        bob.json(get("/api/v1/repositories").header("X-Organization-Id", acme), 200);
        MockHttpServletResponse denied = bob.perform(post("/api/v1/repositories").header("X-Organization-Id", acme)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\": \"GITHUB\", \"owner\": \"acme\", \"name\": \"x\", \"defaultBranch\": \"main\"}"),
                true);
        assertThat(denied.getStatus()).isEqualTo(403);
        assertThat(code(denied)).isEqualTo("INSUFFICIENT_ROLE");

        // Another organization is not reachable, not even with the dev header enabled in tests.
        UUID other = createOrganization("Other");
        MockHttpServletResponse foreign = bob.perform(get("/api/v1/repositories").header("X-Organization-Id", other),
                false);
        assertThat(foreign.getStatus()).isEqualTo(403);
        assertThat(code(foreign)).isEqualTo("NOT_A_MEMBER");

        // The last admin cannot be demoted.
        UUID aliceId = UUID.fromString(alice.json(get("/api/v1/auth/session"), 200).path("user").path("id").asText());
        assertThat(code(alice.perform(patch("/api/v1/members/" + aliceId).header("X-Organization-Id", acme)
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\": \"VIEWER\"}"), true)))
                .isEqualTo("LAST_ADMIN");

        // Removing a member revokes access on the next request of an existing session.
        UUID bobId = UUID.fromString(bob.json(get("/api/v1/auth/session"), 200).path("user").path("id").asText());
        assertThat(alice.perform(delete("/api/v1/members/" + bobId).header("X-Organization-Id", acme), true)
                .getStatus()).isEqualTo(204);
        assertThat(bob.perform(get("/api/v1/repositories").header("X-Organization-Id", acme), false).getStatus())
                .isEqualTo(403);
    }

    @Test
    void bindingAnInstallationRequiresGitHubToConfirmAccess() throws Exception {
        Browser erin = signIn("erin");
        // GitHub sent no expires_in; the token must still be usable after Spring's synthetic 1s expiry.
        Thread.sleep(1_100);
        UUID org = UUID.fromString(erin.json(post("/api/v1/organizations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"Install Co\"}"), 201).path("id").asText());

        JsonNode repo = erin.json(post("/api/v1/repositories").header("X-Organization-Id", org)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"provider": "GITHUB", "owner": "acme", "name": "payments", "defaultBranch": "main",
                         "installationId": "77"}"""), 201);
        assertThat(repo.path("externalRepositoryId").asText()).as("taken from GitHub").isEqualTo("555");

        for (String body : List.of(
                // Not in the installation.
                "{\"provider\": \"GITHUB\", \"owner\": \"acme\", \"name\": \"other\", \"defaultBranch\": \"main\", \"installationId\": \"77\"}",
                // Claims another repository's ID.
                "{\"provider\": \"GITHUB\", \"owner\": \"acme\", \"name\": \"payments\", \"defaultBranch\": \"main\", \"installationId\": \"77\", \"externalRepositoryId\": \"999\"}",
                // Installation the user cannot access.
                "{\"provider\": \"GITHUB\", \"owner\": \"acme\", \"name\": \"payments\", \"defaultBranch\": \"main\", \"installationId\": \"78\"}")) {
            MockHttpServletResponse denied = erin.perform(post("/api/v1/repositories").header("X-Organization-Id", org)
                    .contentType(MediaType.APPLICATION_JSON).content(body), true);
            assertThat(denied.getStatus()).as(body).isEqualTo(403);
            assertThat(code(denied)).isEqualTo("INSTALLATION_ACCESS_DENIED");
        }

        // A GitHub repository routes its webhooks to one organization only: a clear 409, never a 500.
        UUID other = createOrganization("Other Install Co");
        MockHttpServletResponse taken = mvc.perform(post("/api/v1/repositories").header("X-Organization-Id", other)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"provider": "GITHUB", "owner": "acme", "name": "payments", "defaultBranch": "main",
                         "externalRepositoryId": "555", "installationId": "77"}""")).andReturn().getResponse();
        assertThat(taken.getStatus()).isEqualTo(409);
        assertThat(code(taken)).isEqualTo("REPOSITORY_ALREADY_CONNECTED");
        assertThat(taken.getContentAsString()).doesNotContain(org.toString());

        // A token GitHub no longer accepts means "sign in again", not a server error.
        REVOKED.add("erin");
        MockHttpServletResponse expired = erin.perform(post("/api/v1/repositories").header("X-Organization-Id", org)
                .contentType(MediaType.APPLICATION_JSON).content(
                        "{\"provider\": \"GITHUB\", \"owner\": \"acme\", \"name\": \"payments2\", \"defaultBranch\": \"main\", \"installationId\": \"77\"}"),
                true);
        assertThat(expired.getStatus()).isEqualTo(401);
        REVOKED.remove("erin");

        JsonNode audit = erin.json(get("/api/v1/audit-events").header("X-Organization-Id", org), 200);
        List<String> events = new java.util.ArrayList<>();
        audit.path("items").forEach(e -> events.add(e.path("action").asText() + ":" + e.path("outcome").asText()));
        assertThat(events).contains("organization.created:SUCCESS", "installation.bound:SUCCESS",
                "repository.registered:SUCCESS", "installation.bound:DENIED");
        assertThat(audit.path("items").get(0).path("actorLabel").asText()).isEqualTo("erin");
    }

    @Test
    void signOutEndsTheSession() throws Exception {
        Browser carol = signIn("carol");
        assertThat(carol.perform(post("/api/v1/auth/logout"), true).getStatus()).isEqualTo(204);
        assertThat(carol.json(get("/api/v1/auth/session"), 200).path("authenticated").asBoolean()).isFalse();
    }

    @Test
    void auditLogIsAppendOnly() {
        UUID org = createOrganization("Audit Co");
        jdbc.update("INSERT INTO audit_event (id, organization_id, actor_type, actor_label, action, outcome) "
                + "VALUES (?, ?, 'SYSTEM', 'system', 'test', 'SUCCESS')", UUID.randomUUID(), org);
        assertThatThrownBy(() -> jdbc.update("UPDATE audit_event SET action = 'x' WHERE organization_id = ?", org))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_event WHERE organization_id = ?", org))
                .hasMessageContaining("append-only");
    }

    // ---------------------------------------------------------------------------------------------

    /** Runs the OAuth redirect dance the way a browser would, keeping cookies. */
    private Browser signIn(String code) throws Exception {
        Browser browser = new Browser();
        MockHttpServletResponse redirect = browser.perform(get("/oauth2/authorization/github"), false);
        assertThat(redirect.getStatus()).isEqualTo(302);
        URI authorize = URI.create(redirect.getRedirectedUrl());
        Map<String, String> query = form(authorize.getRawQuery());
        assertThat(authorize.getPath()).isEqualTo("/login/oauth/authorize");
        assertThat(query).containsKeys("state", "code_challenge").containsEntry("code_challenge_method", "S256");

        MockHttpServletResponse callback = browser.perform(get("/login/oauth2/code/github")
                .param("code", code).param("state", query.get("state")), false);
        assertThat(callback.getStatus()).isEqualTo(302);
        assertThat(callback.getRedirectedUrl()).as("signed in, not sent to the error page").doesNotContain("signInError");
        return browser;
    }

    private String code(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString()).path("code").asText();
    }

    private final class Browser {
        private final Map<String, Cookie> cookies = new HashMap<>();

        MockHttpServletResponse perform(MockHttpServletRequestBuilder request, boolean withCsrf) throws Exception {
            if (!cookies.isEmpty()) {
                request.cookie(cookies.values().toArray(Cookie[]::new));
            }
            if (withCsrf && cookies.containsKey("XSRF-TOKEN")) {
                request.header("X-XSRF-TOKEN", cookies.get("XSRF-TOKEN").getValue());
            }
            MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
            for (Cookie c : response.getCookies()) {
                if (c.getMaxAge() == 0 || c.getValue().isEmpty()) {
                    cookies.remove(c.getName());
                } else {
                    cookies.put(c.getName(), c);
                }
            }
            return response;
        }

        JsonNode json(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
            MockHttpServletResponse response = perform(request, true);
            assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
            String body = response.getContentAsString();
            return body.isEmpty() ? json.createObjectNode() : json.readTree(body);
        }
    }

    private static Map<String, String> form(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return Map.of();
        }
        return Arrays.stream(encoded.split("&")).map(p -> p.split("=", 2)).collect(Collectors.toMap(
                p -> URLDecoder.decode(p[0], StandardCharsets.UTF_8),
                p -> p.length > 1 ? URLDecoder.decode(p[1], StandardCharsets.UTF_8) : "", (a, b) -> b));
    }

    private static String bearer(HttpExchange ex) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        return auth != null && auth.startsWith("Bearer tok-") ? auth.substring("Bearer tok-".length()) : "";
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
