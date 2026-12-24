package com.example.apiguardian.integration.github.infrastructure;

import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubClient;
import com.example.apiguardian.integration.github.domain.CheckRun;
import java.util.Optional;

/** Used when no GitHub client is configured: every call fails permanently and visibly. */
public class DisabledGitHubClient implements GitHubClient {

    private static GitHubApiException disabled() {
        return new GitHubApiException("GITHUB_CLIENT_DISABLED",
                "GitHub access is not configured (set guardian.github.client to APP or LOCAL_GIT)", true);
    }

    @Override
    public Optional<String> readFile(RepoRef repo, String path, String commitSha) {
        throw disabled();
    }

    @Override
    public long createCheckRun(RepoRef repo, CheckRun checkRun) {
        throw disabled();
    }

    @Override
    public long createIssueComment(RepoRef repo, int pullRequestNumber, String body) {
        throw disabled();
    }

    @Override
    public void updateCheckRun(RepoRef repo, long checkRunId, CheckRun checkRun) {
        throw disabled();
    }

    @Override
    public String blobUrlBase(RepoRef repo) {
        return null;
    }
}
