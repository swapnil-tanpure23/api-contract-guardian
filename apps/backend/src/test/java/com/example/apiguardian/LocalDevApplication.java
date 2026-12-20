package com.example.apiguardian;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.file.Path;
import org.springframework.boot.SpringApplication;

/**
 * LOCAL DEVELOPMENT LAUNCHER for machines without Docker or PostgreSQL.
 * Starts real PostgreSQL binaries (Zonky) and runs the app with the {@code local} profile.
 *
 * <pre>./mvnw spring-boot:test-run</pre>
 *
 * Data lives under {@code .data/embedded-pg} and survives restarts. Not for production use.
 */
public final class LocalDevApplication {

    private LocalDevApplication() {
    }

    public static void main(String[] args) throws Exception {
        Path dataDir = Path.of(".data", "embedded-pg").toAbsolutePath();
        EmbeddedPostgres pg = EmbeddedPostgres.builder()
                .setDataDirectory(dataDir)
                .setCleanDataDirectory(false)
                .setPort(54329)
                .start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                pg.close();
            } catch (Exception ignored) {
                // exiting
            }
        }));
        System.setProperty("spring.datasource.url", pg.getJdbcUrl("postgres", "postgres"));
        System.setProperty("spring.datasource.username", "postgres");
        System.setProperty("spring.datasource.password", "postgres");

        SpringApplication app = new SpringApplication(ApiGuardianApplication.class);
        app.setAdditionalProfiles("local");
        app.run(args);
    }
}
