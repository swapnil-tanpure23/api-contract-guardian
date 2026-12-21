package com.example.apiguardian.integration.github.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubClient.RepoRef;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalGitClientTest {

    @TempDir
    Path root;

    @Test
    void readsFilesAtACommitAndRejectsUnsafeInput() throws Exception {
        assumeTrue(gitAvailable(), "git is not installed");
        Path repo = Files.createDirectories(root.resolve("acme").resolve("payments"));
        git(repo, "init", "-q");
        Files.createDirectories(repo.resolve("api"));
        Files.writeString(repo.resolve("api/openapi.yaml"), "openapi: 3.0.3\n");
        git(repo, "add", ".");
        git(repo, "-c", "user.email=t@example.com", "-c", "user.name=t", "commit", "-q", "-m", "v1");
        String sha = output(repo, "rev-parse", "HEAD").trim();

        LocalGitClient client = new LocalGitClient(root, 1000);
        RepoRef ref = new RepoRef(null, "acme", "payments");
        assertThat(client.readFile(ref, "api/openapi.yaml", sha)).contains("openapi: 3.0.3\n");
        assertThat(client.readFile(ref, "api/missing.yaml", sha)).isEmpty();

        assertThatThrownBy(() -> client.readFile(ref, "api/openapi.yaml", "f".repeat(40)))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.code()).isEqualTo("GITHUB_COMMIT_NOT_FOUND"));
        assertThatThrownBy(() -> client.readFile(ref, "../../etc/passwd", sha)).isInstanceOf(GitHubApiException.class);
        assertThatThrownBy(() -> client.readFile(ref, "api/openapi.yaml", "HEAD")).isInstanceOf(GitHubApiException.class);
        assertThatThrownBy(() -> client.readFile(new RepoRef(null, "..", "x"), "a", sha)).isInstanceOf(GitHubApiException.class);
        assertThatThrownBy(() -> client.readFile(new RepoRef(null, "acme", "other"), "a", sha))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.code()).isEqualTo("GITHUB_REPOSITORY_NOT_FOUND"));
    }

    private static boolean gitAvailable() {
        try {
            return new ProcessBuilder("git", "--version").start().waitFor(10, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    private static void git(Path dir, String... args) throws Exception {
        output(dir, args);
    }

    private static String output(Path dir, String... args) throws Exception {
        String[] command = new String[args.length + 3];
        command[0] = "git";
        command[1] = "-C";
        command[2] = dir.toString();
        System.arraycopy(args, 0, command, 3, args.length);
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor()).as(out).isZero();
        return out;
    }
}
