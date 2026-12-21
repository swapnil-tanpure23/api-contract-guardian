package com.example.apiguardian.audit.api;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.shared.tenant.RequireRole;
import com.example.apiguardian.shared.tenant.Role;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.shared.web.PageResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The organization's audit log, newest first. ADMIN only. */
@RestController
public class AuditController {

    private static final int MAX_PAGE_SIZE = 200;

    private final AuditLog audit;

    public AuditController(AuditLog audit) {
        this.audit = audit;
    }

    @GetMapping("/api/v1/audit-events")
    @RequireRole(Role.ADMIN)
    public PageResponse<AuditLog.Entry> list(TenantId tenant,
                                             @RequestParam(required = false) String action,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "50") int size) {
        if (size < 1 || size > MAX_PAGE_SIZE || page < 0 || page > 10_000) {
            throw new IllegalArgumentException("page must be 0-10000 and size 1-" + MAX_PAGE_SIZE);
        }
        List<AuditLog.Entry> items = audit.list(tenant, action, page, size);
        long total = audit.count(tenant, action);
        return new PageResponse<>(items, page, size, total, (int) ((total + size - 1) / size));
    }
}
