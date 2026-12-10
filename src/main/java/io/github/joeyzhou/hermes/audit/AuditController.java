package io.github.joeyzhou.hermes.audit;

import io.github.joeyzhou.hermes.audit.entity.HmsAuditEvent;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private final AuthContextService authContextService;
    private final AuditService auditService;

    public AuditController(AuthContextService authContextService, AuditService auditService) {
        this.authContextService = authContextService;
        this.auditService = auditService;
    }

    @GetMapping("/events")
    public ApiResponse<List<HmsAuditEvent>> listEvents(
            @RequestParam(required = false) String deptId,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) Long profileId,
            @RequestParam(defaultValue = "100") int limit
    ) {
        UserContext caller = authContextService.currentUser();
        if (deptId != null && !deptId.isBlank()) {
            authContextService.assertDepartmentAccess(caller, caller.tenantId(), deptId);
        }
        return ApiResponse.ok(auditService.queryEvents(caller, deptId, eventType, profileId, limit));
    }
}
