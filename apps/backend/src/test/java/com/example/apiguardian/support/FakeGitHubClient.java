package com.example.apiguardian.support;

import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubClient;
import com.example.apiguardian.integration.github.domain.CheckRun;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** In-memory stand-in for GitHub: serves files by commit and records published check runs. */
public class FakeGitHubClient implements GitHubClient {

    public record Published(String repository, long checkRunId, boolean created, CheckRun checkRun) {
    }

    private final Map<String, String> files = new ConcurrentHashMap<>();
    private final List<Published> published = Collections.synchronizedList(new ArrayList<>());
    private final Deque<GitHubApiException> failures = new ArrayDeque<>();
    private final AtomicLong ids = new AtomicLong(1000);

    public void putFile(String owner, String name, String path, String sha, String content) {
        files.put(key(owner, name, path, sha), content);
    }

    /** The next calls (any method) fail with these exceptions, in order. */
    public synchronized void failNext(GitHubApiException... exceptions) {
        failures.addAll(List.of(exceptions));
    }

    public List<Published> published(String owner, String name) {
        synchronized (published) {
            return published.stream().filter(p -> p.repository().equals(owner + "/" + name)).toList();
        }
    }

    @Override
    public Optional<String> readFile(RepoRef repo, String path, String commitSha) {
        maybeFail();
        return Optional.ofNullable(files.get(key(repo.owner(), repo.name(), path, commitSha)));
    }

    @Override
    public long createCheckRun(RepoRef repo, CheckRun checkRun) {
        maybeFail();
        long id = ids.incrementAndGet();
        published.add(new Published(repo.owner() + "/" + repo.name(), id, true, checkRun));
        return id;
    }

    @Override
    public void updateCheckRun(RepoRef repo, long checkRunId, CheckRun checkRun) {
        maybeFail();
        published.add(new Published(repo.owner() + "/" + repo.name(), checkRunId, false, checkRun));
    }

    @Override
    public String blobUrlBase(RepoRef repo) {
        return "https://github.example/" + repo.owner() + "/" + repo.name() + "/blob";
    }

    private synchronized void maybeFail() {
        GitHubApiException next = failures.poll();
        if (next != null) {
            throw next;
        }
    }

    private static String key(String owner, String name, String path, String sha) {
        return owner + "/" + name + "@" + sha + ":" + path;
    }
}
