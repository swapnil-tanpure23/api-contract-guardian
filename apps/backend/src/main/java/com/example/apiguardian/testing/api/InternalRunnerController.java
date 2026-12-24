package com.example.apiguardian.testing.api;

import com.example.apiguardian.shared.error.ApiExceptionHandler;
import com.example.apiguardian.shared.tenant.UnauthenticatedException;
import com.example.apiguardian.testing.application.ReportedResult;
import com.example.apiguardian.testing.application.TestRunService;
import com.example.apiguardian.testing.application.TestingProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The test runner's side of a run (ADR 0011): claim, heartbeat, report. Its token is separate from
 * the agents' internal token, so a compromised runner cannot call tools and an agent cannot report
 * test results.
 */
@RestController
public class InternalRunnerController {

    public record ClaimRequest(@NotBlank @Size(max = 100) String runnerId, @NotBlank @Size(max = 32) String version,
                               @NotNull @Pattern(regexp = "container|none") String isolation) {
    }

    public record ResultsRequest(@NotNull @Size(max = 100) List<@NotNull ReportedResult> results, Long durationMs) {
    }

    private static final class RunnerApiDisabledException extends RuntimeException {
    }

    private final TestRunService runs;
    private final TestingProperties properties;

    public InternalRunnerController(TestRunService runs, TestingProperties properties) {
        this.runs = runs;
        this.properties = properties;
    }

    @PostMapping("/internal/v1/test-runner/claim")
    public ResponseEntity<TestRunService.Job> claim(
            @RequestHeader(value = "X-Runner-Token", required = false) String token,
            @Valid @RequestBody ClaimRequest body) {
        requireRunner(token);
        return runs.claim(body.runnerId(), body.version(), body.isolation()).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/internal/v1/test-runner/runs/{id}/heartbeat")
    public Map<String, Boolean> heartbeat(@PathVariable UUID id,
                                          @RequestHeader(value = "X-Runner-Token", required = false) String token,
                                          @RequestHeader("X-Run-Lease") String lease) {
        requireRunner(token);
        return Map.of("active", runs.heartbeat(id, lease));
    }

    @PostMapping("/internal/v1/test-runner/runs/{id}/results")
    public ResponseEntity<Void> results(@PathVariable UUID id,
                                        @RequestHeader(value = "X-Runner-Token", required = false) String token,
                                        @RequestHeader("X-Run-Lease") String lease,
                                        @Valid @RequestBody ResultsRequest body) {
        requireRunner(token);
        runs.complete(id, lease, body.results(), body.durationMs());
        return ResponseEntity.noContent().build();
    }

    private void requireRunner(String token) {
        if (!properties.runnerApiEnabled()) {
            throw new RunnerApiDisabledException();
        }
        if (token == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                properties.runnerToken().getBytes(StandardCharsets.UTF_8))) {
            throw new UnauthenticatedException("Invalid runner token");
        }
    }

    @ExceptionHandler(RunnerApiDisabledException.class)
    ProblemDetail disabled() {
        return ApiExceptionHandler.problem(HttpStatus.SERVICE_UNAVAILABLE, "RUNNER_API_DISABLED",
                "The test runner API is not configured");
    }
}
