package com.example.apiguardian.integration.github.domain;

/**
 * A check run as published to GitHub.
 *
 * @param status     {@code in_progress} or {@code completed}
 * @param conclusion {@code success}, {@code neutral} or {@code failure} when completed, else null
 * @param detailsUrl optional link to the dashboard
 */
public record CheckRun(String name, String headSha, String status, String conclusion, String title, String summary,
                       String text, String detailsUrl) {

    public static final int MAX_TEXT = 65_000; // GitHub limit is 65,535 characters per field

    public boolean completed() {
        return "completed".equals(status);
    }
}
