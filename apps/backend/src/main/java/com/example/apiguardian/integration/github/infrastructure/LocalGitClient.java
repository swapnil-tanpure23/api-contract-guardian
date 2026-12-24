package com.example.apiguardian.integration.github.infrastructure;

import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubClient;
import com.example.apiguardian.integration.github.domain.CheckRun;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * DEV STUB (spec Phase 1: "GitHub App integration or a secure development stub"). Reads files from
 * a local checkout at {@code <root>/<owner>/<name>} with {@code git show <sha>:<path>} and only
 * logs check runs (their content is still stored on the pull_request_check row).
 *
 * <p>Inputs are validated before reaching {@code git}: the SHA must be hex, the path relative
 * without {@code ..}, and arguments are passed as an argv array (no shell).
 */
public class LocalGitClient implements GitHubClient {

    private static final Logger log = LoggerFactory.getLogger(LocalGitClient.class);
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,100}");

    private final Path root;
    private final int maxBytes;
    private final AtomicLong checkRunIds = new AtomicLong(System.currentTimeMillis());

    public LocalGitClient(Path root, int maxBytes) {
        this.root = root.toAbsolutePath().normalize();
        this.maxBytes = maxBytes;
        log.warn("GitHub client is LOCAL_GIT (development stub) reading checkouts under {}", this.root);
    }

    @Override
    public Optional<String> readFile(RepoRef repo, String path, String commitSha) {
        Path dir = checkout(repo);
        if (!SHA.matcher(commitSha).matches()) {
            throw new GitHubApiException("GITHUB_INVALID_SHA", "Invalid commit SHA", true);
        }
        if (path.startsWith("/") || path.startsWith("-") || List.of(path.split("/")).contains("..")) {
            throw new GitHubApiException("GITHUB_INVALID_PATH", "Invalid specification path", true);
        }
        try {
            Process process = new ProcessBuilder("git", "-C", dir.toString(), "show", commitSha + ":" + path)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            byte[] out;
            try (InputStream in = process.getInputStream()) {
                out = in.readNBytes(maxBytes + 1);
            }
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new GitHubApiException("GITHUB_TIMEOUT", "git show timed out", false);
            }
            if (out.length > maxBytes) {
                throw new GitHubApiException("GITHUB_FILE_TOO_LARGE", "File exceeds " + maxBytes + " bytes", true);
            }
            if (process.exitValue() != 0) {
                // git exits non-zero both for "path not in commit" and "unknown commit"; distinguish.
                if (!commitExists(dir, commitSha)) {
                    throw new GitHubApiException("GITHUB_COMMIT_NOT_FOUND", "Commit not found in local checkout", true);
                }
                return Optional.empty();
            }
            return Optional.of(new String(out, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new GitHubApiException("GITHUB_IO", "Could not run git: " + e.getMessage(), false, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitHubApiException("GITHUB_INTERRUPTED", "Interrupted", false, e);
        }
    }

    private static boolean commitExists(Path dir, String sha) throws IOException, InterruptedException {
        Process p = new ProcessBuilder("git", "-C", dir.toString(), "cat-file", "-e", sha + "^{commit}")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
    }

    private Path checkout(RepoRef repo) {
        if (!NAME.matcher(repo.owner()).matches() || !NAME.matcher(repo.name()).matches()
                || repo.owner().startsWith(".") || repo.name().startsWith(".")) {
            throw new GitHubApiException("GITHUB_INVALID_REPOSITORY", "Invalid repository name", true);
        }
        Path dir = root.resolve(repo.owner()).resolve(repo.name()).normalize();
        if (!dir.startsWith(root) || !Files.isDirectory(dir)) {
            throw new GitHubApiException("GITHUB_REPOSITORY_NOT_FOUND",
                    "No local checkout for " + repo.owner() + "/" + repo.name(), true);
        }
        return dir;
    }

    @Override
    public long createCheckRun(RepoRef repo, CheckRun checkRun) {
        long id = checkRunIds.incrementAndGet();
        log(repo, id, checkRun);
        return id;
    }

    @Override
    public long createIssueComment(RepoRef repo, int pullRequestNumber, String body) {
        long id = checkRunIds.incrementAndGet();
        log.info("[local-git] comment {} on {}/{}#{} ({} chars)", id, repo.owner(), repo.name(), pullRequestNumber,
                body.length());
        return id;
    }

    @Override
    public void updateCheckRun(RepoRef repo, long checkRunId, CheckRun checkRun) {
        log(repo, checkRunId, checkRun);
    }

    private static void log(RepoRef repo, long id, CheckRun c) {
        log.info("[local-git] check run {} on {}/{}@{}: {} {} - {}", id, repo.owner(), repo.name(),
                c.headSha().substring(0, 7), c.status(), c.conclusion() == null ? "" : c.conclusion(), c.title());
    }

    @Override
    public String blobUrlBase(RepoRef repo) {
        return null;
    }
}
