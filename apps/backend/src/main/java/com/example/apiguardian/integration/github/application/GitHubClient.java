package com.example.apiguardian.integration.github.application;

import com.example.apiguardian.integration.github.domain.CheckRun;
import java.util.Optional;

/** Outbound port to the code host. Implementations must be safe to call outside a DB transaction. */
public interface GitHubClient {

    /** Repository coordinates plus the installation whose token is used. */
    record RepoRef(String installationId, String owner, String name) {
    }

    /**
     * Reads a file at an exact commit. Empty if the file does not exist at that commit.
     *
     * @throws GitHubApiException on any other failure
     */
    Optional<String> readFile(RepoRef repo, String path, String commitSha);

    /** Creates a check run and returns its ID. */
    long createCheckRun(RepoRef repo, CheckRun checkRun);

    void updateCheckRun(RepoRef repo, long checkRunId, CheckRun checkRun);

    /**
     * Posts a comment on a pull request (an issue comment) and returns its ID. A write: callers must
     * hold an executed-once approval (ADR 0010); this port does no authorization of its own.
     */
    long createIssueComment(RepoRef repo, int pullRequestNumber, String body);

    /** Web URL prefix for blob links ({@code .../owner/name/blob}), or null if not linkable. */
    String blobUrlBase(RepoRef repo);
}
