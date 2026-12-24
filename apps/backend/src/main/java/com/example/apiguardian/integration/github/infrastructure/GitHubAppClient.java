package com.example.apiguardian.integration.github.infrastructure;

import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubClient;
import com.example.apiguardian.integration.github.domain.CheckRun;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * GitHub App REST client (production mode). Authenticates as the app with a short-lived JWT,
 * exchanges it for an installation access token (cached until shortly before expiry) and uses
 * that token for repository calls.
 *
 * <p>Required app permissions (least privilege): Contents: read, Checks: write,
 * Pull requests: read, Metadata: read. Subscribed events: Pull request.
 */
public class GitHubAppClient implements GitHubClient {

    private static final String API_VERSION = "2022-11-28";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration TOKEN_REFRESH_MARGIN = Duration.ofMinutes(5);
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern ID = Pattern.compile("\\d{1,20}");

    private record Token(String value, Instant expiresAt) {
    }

    private final URI apiUrl;
    private final GitHubAppJwt jwt;
    private final HttpClient http;
    private final ObjectMapper json;
    private final Clock clock;
    private final int maxFileBytes;
    private final Map<String, Token> tokens = new ConcurrentHashMap<>();

    public GitHubAppClient(String apiUrl, GitHubAppJwt jwt, ObjectMapper json, Clock clock, int maxFileBytes) {
        this.apiUrl = URI.create(apiUrl.endsWith("/") ? apiUrl : apiUrl + "/");
        this.jwt = jwt;
        this.json = json;
        this.clock = clock;
        this.maxFileBytes = maxFileBytes;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    // ------------------------------------------------------------------ files

    @Override
    public Optional<String> readFile(RepoRef repo, String path, String commitSha) {
        if (!SHA.matcher(commitSha).matches()) {
            throw new GitHubApiException("GITHUB_INVALID_SHA", "Invalid commit SHA", true);
        }
        URI uri = repoUri(repo, "contents/" + encodePath(path) + "?ref=" + commitSha);
        HttpRequest request = authorized(repo, uri).header("Accept", "application/vnd.github.raw+json").GET().build();
        HttpResponse<InputStream> response = send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            if (response.statusCode() == 404) {
                return Optional.empty();
            }
            byte[] bytes = body.readNBytes(maxFileBytes + 1);
            if (response.statusCode() != 200) {
                throw failure(response.statusCode(), response.headers(), new String(bytes, StandardCharsets.UTF_8));
            }
            if (bytes.length > maxFileBytes) {
                throw new GitHubApiException("GITHUB_FILE_TOO_LARGE", "File exceeds " + maxFileBytes + " bytes", true);
            }
            return Optional.of(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new GitHubApiException("GITHUB_IO", "Reading file failed: " + e.getMessage(), false, e);
        }
    }

    // ------------------------------------------------------------------ check runs

    @Override
    public long createCheckRun(RepoRef repo, CheckRun checkRun) {
        ObjectNode body = checkRunBody(checkRun);
        body.put("name", checkRun.name());
        body.put("head_sha", checkRun.headSha());
        JsonNode created = sendJson(repo, "POST", repoUri(repo, "check-runs"), body);
        return created.path("id").asLong();
    }

    @Override
    public long createIssueComment(RepoRef repo, int pullRequestNumber, String body) {
        ObjectNode payload = json.createObjectNode();
        payload.put("body", body);
        return sendJson(repo, "POST", repoUri(repo, "issues/" + pullRequestNumber + "/comments"), payload)
                .path("id").asLong();
    }

    @Override
    public void updateCheckRun(RepoRef repo, long checkRunId, CheckRun checkRun) {
        sendJson(repo, "PATCH", repoUri(repo, "check-runs/" + checkRunId), checkRunBody(checkRun));
    }

    private ObjectNode checkRunBody(CheckRun c) {
        ObjectNode body = json.createObjectNode();
        body.put("status", c.status());
        if (c.completed()) {
            body.put("conclusion", c.conclusion());
            body.put("completed_at", Instant.now(clock).toString());
        }
        if (c.detailsUrl() != null) {
            body.put("details_url", c.detailsUrl());
        }
        ObjectNode output = body.putObject("output");
        output.put("title", c.title());
        output.put("summary", c.summary());
        if (c.text() != null && !c.text().isEmpty()) {
            output.put("text", c.text());
        }
        return body;
    }

    @Override
    public String blobUrlBase(RepoRef repo) {
        String api = apiUrl.toString();
        String web = api.startsWith("https://api.github.com") ? "https://github.com/"
                : api.replaceFirst("api/v3/?$", "");
        return web + repo.owner() + "/" + repo.name() + "/blob";
    }

    // ------------------------------------------------------------------ auth

    private HttpRequest.Builder authorized(RepoRef repo, URI uri) {
        return base(uri).header("Authorization", "Bearer " + installationToken(repo.installationId()));
    }

    private HttpRequest.Builder base(URI uri) {
        return HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", "api-contract-guardian");
    }

    private String installationToken(String installationId) {
        if (installationId == null || !ID.matcher(installationId).matches()) {
            throw new GitHubApiException("GITHUB_NO_INSTALLATION", "Repository has no GitHub App installation", true);
        }
        Token cached = tokens.get(installationId);
        if (cached != null && cached.expiresAt().isAfter(Instant.now(clock).plus(TOKEN_REFRESH_MARGIN))) {
            return cached.value();
        }
        HttpRequest request = base(apiUrl.resolve("app/installations/" + installationId + "/access_tokens"))
                .header("Authorization", "Bearer " + jwt.create())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw failure(response.statusCode(), response.headers(), response.body());
        }
        try {
            JsonNode node = json.readTree(response.body());
            Token token = new Token(node.path("token").asText(), Instant.parse(node.path("expires_at").asText()));
            tokens.put(installationId, token);
            return token.value();
        } catch (IOException | RuntimeException e) {
            throw new GitHubApiException("GITHUB_BAD_RESPONSE", "Unexpected access token response", false, e);
        }
    }

    // ------------------------------------------------------------------ transport

    private JsonNode sendJson(RepoRef repo, String method, URI uri, ObjectNode body) {
        try {
            HttpRequest request = authorized(repo, uri)
                    .header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw failure(response.statusCode(), response.headers(), response.body());
            }
            return json.readTree(response.body());
        } catch (IOException e) {
            throw new GitHubApiException("GITHUB_BAD_RESPONSE", "Unexpected response: " + e.getMessage(), false, e);
        }
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request, handler);
        } catch (IOException e) {
            throw new GitHubApiException("GITHUB_UNREACHABLE", "GitHub request failed: " + e.getClass().getSimpleName(), false, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitHubApiException("GITHUB_INTERRUPTED", "Interrupted", false, e);
        }
    }

    /** Maps an HTTP failure to retryable or permanent. Response bodies are not echoed (may be large). */
    static GitHubApiException failure(int status, java.net.http.HttpHeaders headers, String body) {
        boolean rateLimited = status == 429
                || (status == 403 && ("0".equals(headers.firstValue("x-ratelimit-remaining").orElse(null))
                || headers.firstValue("retry-after").isPresent()));
        if (rateLimited) {
            return new GitHubApiException("GITHUB_RATE_LIMITED", "GitHub rate limit reached (HTTP " + status + ")", false);
        }
        if (status >= 500) {
            return new GitHubApiException("GITHUB_UNAVAILABLE", "GitHub returned HTTP " + status, false);
        }
        String code = switch (status) {
            case 401 -> "GITHUB_UNAUTHORIZED";
            case 403 -> "GITHUB_FORBIDDEN";
            case 404 -> "GITHUB_NOT_FOUND";
            case 422 -> "GITHUB_UNPROCESSABLE";
            default -> "GITHUB_HTTP_" + status;
        };
        return new GitHubApiException(code, "GitHub returned HTTP " + status
                + (status == 403 ? " (check the app's permissions)" : ""), true);
    }

    private URI repoUri(RepoRef repo, String suffix) {
        return apiUrl.resolve("repos/" + segment(repo.owner()) + "/" + segment(repo.name()) + "/" + suffix);
    }

    private static String encodePath(String path) {
        if (path.startsWith("/") || Arrays.asList(path.split("/")).contains("..")) {
            throw new GitHubApiException("GITHUB_INVALID_PATH", "Invalid specification path", true);
        }
        return Arrays.stream(path.split("/")).map(GitHubAppClient::segment).collect(Collectors.joining("/"));
    }

    private static String segment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
