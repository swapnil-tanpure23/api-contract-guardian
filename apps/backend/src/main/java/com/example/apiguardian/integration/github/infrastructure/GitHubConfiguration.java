package com.example.apiguardian.integration.github.infrastructure;

import com.example.apiguardian.integration.github.application.GitHubClient;
import com.example.apiguardian.integration.github.application.GitHubProperties;
import com.example.apiguardian.specification.infrastructure.openapi.ParserLimits;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GitHubConfiguration {

    /** Fails fast at startup when the selected mode is misconfigured. */
    @Bean
    GitHubClient gitHubClient(GitHubProperties properties, ObjectMapper json, ParserLimits limits) {
        return switch (properties.client()) {
            case APP -> new GitHubAppClient(properties.apiUrl(),
                    new GitHubAppJwt(properties.appId(), privateKey(properties), Clock.systemUTC()),
                    json, Clock.systemUTC(), limits.maxDocumentChars());
            case LOCAL_GIT -> {
                if (properties.localGitRoot() == null || properties.localGitRoot().isBlank()) {
                    throw new IllegalStateException("guardian.github.local-git-root is required for client LOCAL_GIT");
                }
                yield new LocalGitClient(Path.of(properties.localGitRoot()), limits.maxDocumentChars());
            }
            case DISABLED -> new DisabledGitHubClient();
        };
    }

    private static String privateKey(GitHubProperties properties) {
        if (properties.privateKey() != null && !properties.privateKey().isBlank()) {
            return properties.privateKey();
        }
        if (properties.privateKeyPath() == null || properties.privateKeyPath().isBlank()) {
            throw new IllegalStateException("Set guardian.github.private-key or guardian.github.private-key-path");
        }
        try {
            return Files.readString(Path.of(properties.privateKeyPath()), StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read GitHub App private key file", e);
        }
    }
}
