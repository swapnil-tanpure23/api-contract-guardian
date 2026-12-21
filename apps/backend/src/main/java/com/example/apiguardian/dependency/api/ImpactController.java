package com.example.apiguardian.dependency.api;

import com.example.apiguardian.dependency.application.ImpactService;
import com.example.apiguardian.shared.tenant.TenantId;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Consumer impact of an analysis (UC-03). Computed from the current registry on every read. */
@RestController
public class ImpactController {

    private final ImpactService impact;

    public ImpactController(ImpactService impact) {
        this.impact = impact;
    }

    @GetMapping("/api/v1/analyses/{analysisId}/impact")
    public ImpactService.Impact impact(TenantId tenant, @PathVariable UUID analysisId) {
        return impact.forAnalysis(tenant, analysisId);
    }
}
