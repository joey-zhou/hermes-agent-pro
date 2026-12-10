package io.github.joeyzhou.hermes.ledger;

import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiResponse;
import io.github.joeyzhou.hermes.ledger.entity.HmsUsageLedger;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/budgets")
public class BudgetController {

    private final AuthContextService authContextService;
    private final BudgetService budgetService;

    public BudgetController(AuthContextService authContextService, BudgetService budgetService) {
        this.authContextService = authContextService;
        this.budgetService = budgetService;
    }

    @GetMapping
    public ApiResponse<List<BudgetService.DepartmentBudgetView>> listBudgets() {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(budgetService.listBudgets(caller));
    }

    @PatchMapping("/{id}")
    public ApiResponse<BudgetService.DepartmentBudgetView> updateBudget(
            @PathVariable Long id,
            @RequestBody UpdateBudgetRequest req
    ) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(budgetService.updateBudget(
                caller, id,
                new BudgetService.UpdateBudgetCommand(
                        req.dailyBudgetUsd(), req.monthlyBudgetUsd(), req.softAlertRatio(), req.status()
                )
        ));
    }

    @PostMapping("/{id}/reset-spend")
    public ApiResponse<BudgetService.DepartmentBudgetView> resetSpend(@PathVariable Long id) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(budgetService.resetSpend(caller, id));
    }

    @GetMapping("/ledger")
    public ApiResponse<List<HmsUsageLedger>> listLedger(
            @RequestParam(required = false) String deptId,
            @RequestParam(defaultValue = "100") int limit
    ) {
        UserContext caller = authContextService.currentUser();
        if (deptId != null && !deptId.isBlank()) {
            authContextService.assertDepartmentAccess(caller, caller.tenantId(), deptId);
        }
        return ApiResponse.ok(budgetService.listLedger(caller, deptId, limit));
    }

    public record UpdateBudgetRequest(
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd,
            BigDecimal softAlertRatio,
            String status
    ) {
    }
}
