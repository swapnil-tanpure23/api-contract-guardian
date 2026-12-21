package com.example.apiguardian.integration.github.application;

import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * GitHub integration settings ({@code guardian.github.*}).
 *
 * @param webhookSecret   shared secret configured on the GitHub App; webhooks are rejected while unset
 * @param client          how repository files are read and checks published:
 *                        {@code DISABLED}, {@code APP} (GitHub App, production) or
 *                        {@code LOCAL_GIT} (DEV STUB: reads a local git checkout, logs checks)
 * @param apiUrl          REST API base URL; override for GitHub Enterprise Server
 * @param appId           GitHub App ID (mode {@code APP})
 * @param privateKey      GitHub App private key PEM (mode {@code APP}); or use {@code privateKeyPath}
 * @param localGitRoot    mode {@code LOCAL_GIT}: directory containing {@code <owner>/<name>} checkouts
 * @param dashboardUrl    optional public dashboard URL, linked from check runs
 */
@Validated
@ConfigurationProperties(prefix = "guardian.github")
public record GitHubProperties(
        String webhookSecret,
        @DefaultValue("DISABLED") ClientMode client,
        @DefaultValue("https://api.github.com") String apiUrl,
        String appId,
        String privateKey,
        String privateKeyPath,
        String localGitRoot,
        @DefaultValue("API Contract Guardian") String checkName,
        String dashboardUrl,
        @DefaultValue("5242880") @Positive int maxWebhookBytes,
        @DefaultValue Worker worker) {

    public enum ClientMode { DISABLED, APP, LOCAL_GIT }

    public record Worker(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("1s") Duration pollInterval,
            @DefaultValue("2m") Duration lease,
            @DefaultValue("5") @Positive int maxAttempts,
            @DefaultValue("10s") Duration retryBaseDelay) {
    }

    public boolean webhooksEnabled() {
        return webhookSecret != null && !webhookSecret.isBlank();
    }
}
