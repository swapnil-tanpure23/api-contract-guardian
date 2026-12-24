package com.example.apiguardian.testing.api;

import com.example.apiguardian.shared.tenant.RequireRole;
import com.example.apiguardian.shared.tenant.Role;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.testing.application.TestRunService;
import com.example.apiguardian.testing.application.TestSuiteService;
import com.example.apiguardian.testing.infrastructure.TestStore.Run;
import com.example.apiguardian.testing.infrastructure.TestStore.Suite;
import com.example.apiguardian.testing.infrastructure.TestStore.Target;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Generated contract tests, their targets and runs (ADR 0011). Registering targets requires ADMIN. */
@RestController
public class TestController {

    public record TargetRequest(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 500) String baseUrl,
                                boolean allowMutations, Map<String, String> parameterValues) {
    }

    public record RunRequest(@NotNull UUID testPlanId, @NotNull UUID targetId,
                             @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String contentSha256) {
    }

    /** {@code enabled}: whether this deployment accepts new runs. */
    public record RunList(boolean enabled, List<Run> runs) {
    }

    private final TestSuiteService suites;
    private final TestRunService runs;

    public TestController(TestSuiteService suites, TestRunService runs) {
        this.suites = suites;
        this.runs = runs;
    }

    @PostMapping("/api/v1/analyses/{analysisId}/test-plans")
    public Suite generate(TenantId tenant, @PathVariable UUID analysisId) {
        return suites.generate(tenant, analysisId);
    }

    @GetMapping("/api/v1/analyses/{analysisId}/test-plans")
    public List<Suite> plans(TenantId tenant, @PathVariable UUID analysisId) {
        return suites.suites(tenant, analysisId);
    }

    /** Import into Postman or run with Newman. The JSON definitions are part of the plan itself. */
    @GetMapping("/api/v1/test-plans/{id}/postman")
    public JsonNode postman(TenantId tenant, @PathVariable UUID id) {
        return suites.postman(tenant, id);
    }

    @RequireRole(Role.ADMIN)
    @PostMapping("/api/v1/repositories/{repositoryId}/test-targets")
    @ResponseStatus(HttpStatus.CREATED)
    public Target createTarget(TenantId tenant, @PathVariable UUID repositoryId,
                               @Valid @RequestBody TargetRequest body) {
        return suites.createTarget(tenant, repositoryId, body.name(), body.baseUrl(), body.allowMutations(),
                body.parameterValues());
    }

    @GetMapping("/api/v1/repositories/{repositoryId}/test-targets")
    public List<Target> targets(TenantId tenant, @PathVariable UUID repositoryId) {
        return suites.targets(tenant, repositoryId);
    }

    @RequireRole(Role.ADMIN)
    @DeleteMapping("/api/v1/test-targets/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTarget(TenantId tenant, @PathVariable UUID id) {
        suites.deleteTarget(tenant, id);
    }

    @PostMapping("/api/v1/test-runs")
    public ResponseEntity<Run> run(TenantId tenant, @Valid @RequestBody RunRequest body) {
        TestRunService.Started s = runs.request(tenant, body.testPlanId(), body.contentSha256(), body.targetId());
        return ResponseEntity.status(s.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(s.run());
    }

    @GetMapping("/api/v1/analyses/{analysisId}/test-runs")
    public RunList runs(TenantId tenant, @PathVariable UUID analysisId) {
        return new RunList(runs.enabled(), runs.runs(tenant, analysisId));
    }

    @GetMapping("/api/v1/test-runs/{id}")
    public TestRunService.Detail detail(TenantId tenant, @PathVariable UUID id) {
        return runs.get(tenant, id);
    }

    @GetMapping(value = "/api/v1/test-runs/{id}/report", produces = MediaType.APPLICATION_JSON_VALUE)
    public byte[] report(TenantId tenant, @PathVariable UUID id) {
        return runs.report(tenant, id);
    }

    @PostMapping("/api/v1/test-runs/{id}/cancel")
    public Run cancel(TenantId tenant, @PathVariable UUID id) {
        return runs.cancel(tenant, id);
    }
}
