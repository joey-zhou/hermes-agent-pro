package io.github.joeyzhou.hermes.approval;

import io.github.joeyzhou.hermes.approval.entity.HmsApprovalTicket;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiResponse;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final AuthContextService authContextService;
    private final ApprovalService approvalService;

    public ApprovalController(AuthContextService authContextService, ApprovalService approvalService) {
        this.authContextService = authContextService;
        this.approvalService = approvalService;
    }

    @GetMapping
    public ApiResponse<List<HmsApprovalTicket>> list(@RequestParam(required = false) String status) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(approvalService.listTickets(caller, status));
    }

    @GetMapping("/pending-count")
    public ApiResponse<Map<String, Long>> pendingCount() {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(Map.of("pending", approvalService.countPending(caller)));
    }

    @PostMapping("/{ticketId}/confirm")
    public ApiResponse<ApprovalService.ReviewOutcome> confirmSelf(
            @PathVariable String ticketId,
            @RequestBody ConfirmRequest request
    ) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(approvalService.confirmSelfTicket(caller, ticketId, request.confirmed()));
    }

    @PostMapping("/{ticketId}/cancel")
    public ApiResponse<HmsApprovalTicket> cancel(@PathVariable String ticketId) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(approvalService.cancelTicket(caller, ticketId));
    }

    @PostMapping("/{ticketId}/review")
    public ApiResponse<ApprovalService.ReviewOutcome> review(
            @PathVariable String ticketId,
            @RequestBody ReviewRequest request
    ) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(approvalService.reviewTicket(
                caller, ticketId, request.approved(), request.comment(), Boolean.TRUE.equals(request.grantExemption24h())
        ));
    }

    public record ConfirmRequest(boolean confirmed) {
    }

    public record ReviewRequest(boolean approved, String comment, Boolean grantExemption24h) {
    }
}
