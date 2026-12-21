package com.example.apiguardian.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertySource;

/** Base class: full application context against a real PostgreSQL. */
@SpringBootTest(properties = {
        "guardian.security.dev-tenant-header-enabled=true",
        // The scheduler runs once at startup then effectively never; tests drive the worker explicitly.
        "guardian.analysis.worker.poll-interval=1h",
        "guardian.analysis.worker.retry-base-delay=0s",
        "guardian.github.worker.poll-interval=1h",
        "guardian.github.worker.retry-base-delay=0s",
        "guardian.github.webhook-secret=" + IntegrationTest.WEBHOOK_SECRET
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTest.TestGitHub.class)
public abstract class IntegrationTest {

    protected static final String WEBHOOK_SECRET = "test-webhook-secret";
    protected static final Path ARTIFACT_ROOT;

    @TestConfiguration
    static class TestGitHub {
        @Bean
        @Primary
        FakeGitHubClient fakeGitHubClient() {
            return new FakeGitHubClient();
        }
    }

    static {
        try {
            ARTIFACT_ROOT = Files.createTempDirectory("guardian-artifacts");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        registry.add("guardian.artifacts.root", ARTIFACT_ROOT::toString);
    }

    @Autowired
    protected JdbcTemplate jdbc;

    protected UUID createOrganization(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO organization (id, name) VALUES (?, ?)", id, name);
        return id;
    }
}
