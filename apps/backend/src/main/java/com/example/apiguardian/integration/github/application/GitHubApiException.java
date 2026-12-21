package com.example.apiguardian.integration.github.application;

/**
 * Failure talking to GitHub.
 *
 * @param permanent true when retrying cannot help (bad credentials, missing permission, invalid
 *                  request); false for rate limits, timeouts and 5xx responses
 */
public class GitHubApiException extends RuntimeException {

    private final String code;
    private final boolean permanent;

    public GitHubApiException(String code, String message, boolean permanent) {
        super(message);
        this.code = code;
        this.permanent = permanent;
    }

    public GitHubApiException(String code, String message, boolean permanent, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.permanent = permanent;
    }

    public String code() {
        return code;
    }

    public boolean permanent() {
        return permanent;
    }
}
