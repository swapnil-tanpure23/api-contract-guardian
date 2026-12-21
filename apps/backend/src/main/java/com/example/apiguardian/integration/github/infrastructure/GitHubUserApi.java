package com.example.apiguardian.integration.github.infrastructure;

import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** GitHub REST calls made with a signed-in user's token (user-to-server), never stored or logged. */
@Component
public class GitHubUserApi {

    /** A repository as GitHub reports it. */
    public record RepositoryRef(String id, String owner, String name) {
    }

    static final int PAGE_SIZE = 100;
    static final int MAX_PAGES = 30;

    private final String apiUrl;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public GitHubUserApi(GitHubProperties properties, ObjectMapper json) {
        this.apiUrl = properties.apiUrl().endsWith("/")
                ? properties.apiUrl().substring(0, properties.apiUrl().length() - 1) : properties.apiUrl();
        this.json = json;
    }

    /**
     * Finds {@code owner/name} among the repositories of {@code installationId} that the user can
     * access ({@code GET /user/installations/{id}/repositories}).
     *
     * @return empty when the installation is not accessible to the user or does not include the repository
     */
    public Optional<RepositoryRef> findInstallationRepository(String userToken, String installationId, String owner,
                                                              String name) {
        if (!installationId.matches("\\d{1,20}")) {
            return Optional.empty();
        }
        for (int page = 1; page <= MAX_PAGES; page++) {
            URI uri = URI.create(apiUrl + "/user/installations/" + installationId + "/repositories?per_page="
                    + PAGE_SIZE + "&page=" + page);
            HttpResponse<String> response = get(uri, userToken);
            if (response.statusCode() == 404) {
                return Optional.empty();
            }
            if (response.statusCode() != 200) {
                GitHubApiException failure = GitHubAppClient.failure(response.statusCode(), response.headers(),
                        response.body());
                if ("GITHUB_FORBIDDEN".equals(failure.code())) {
                    return Optional.empty(); // no access to this installation (not a rate limit)
                }
                throw failure;
            }
            JsonNode repos = read(response.body()).path("repositories");
            for (JsonNode repo : repos) {
                String repoOwner = repo.path("owner").path("login").asText();
                String repoName = repo.path("name").asText();
                if (repoOwner.equalsIgnoreCase(owner) && repoName.equalsIgnoreCase(name)) {
                    return Optional.of(new RepositoryRef(repo.path("id").asText(), repoOwner, repoName));
                }
            }
            if (repos.size() < PAGE_SIZE) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private HttpResponse<String> get(URI uri, String token) {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .GET().build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new GitHubApiException("GITHUB_UNAVAILABLE", "GitHub could not be reached", false, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitHubApiException("GITHUB_UNAVAILABLE", "Interrupted while calling GitHub", false, e);
        }
    }

    private JsonNode read(String body) {
        try {
            return json.readTree(body);
        } catch (IOException e) {
            throw new GitHubApiException("GITHUB_BAD_RESPONSE", "GitHub returned an unreadable response", false, e);
        }
    }
}
