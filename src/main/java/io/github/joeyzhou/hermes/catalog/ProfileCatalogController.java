package io.github.joeyzhou.hermes.catalog;

import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.catalog.entity.HmsProfileCatalogItem;
import io.github.joeyzhou.hermes.common.ApiResponse;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/catalog/profiles")
public class ProfileCatalogController {

    private final AuthContextService authContextService;
    private final ProfileCatalogService catalogService;

    public ProfileCatalogController(
            AuthContextService authContextService,
            ProfileCatalogService catalogService
    ) {
        this.authContextService = authContextService;
        this.catalogService = catalogService;
    }

    @GetMapping
    public ApiResponse<List<HmsProfileCatalogItem>> list(@RequestParam(required = false) String status) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(catalogService.listTemplates(caller, status));
    }

    @PostMapping
    public ApiResponse<HmsProfileCatalogItem> createDraft(@Valid @RequestBody CreateTemplateRequest req) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(catalogService.createDraft(caller, new ProfileCatalogService.CreateTemplateCommand(
                req.templateCode(),
                req.displayName(),
                req.category(),
                req.description(),
                req.version(),
                req.runtimeMode(),
                req.defaultModel(),
                req.toolTier(),
                req.allowedSkillsJson(),
                req.allowedMcpsJson(),
                req.guardMode(),
                req.sensitivityLevel(),
                req.dailyBudgetUsd(),
                req.monthlyBudgetUsd(),
                req.memoryPolicyCode()
        )));
    }

    @PostMapping("/{id}/submit")
    public ApiResponse<HmsProfileCatalogItem> submit(@PathVariable Long id) {
        return ApiResponse.ok(catalogService.submitForReview(authContextService.currentUser(), id));
    }

    @PostMapping("/{id}/review")
    public ApiResponse<HmsProfileCatalogItem> review(
            @PathVariable Long id,
            @RequestBody ReviewTemplateRequest req
    ) {
        return ApiResponse.ok(catalogService.review(
                authContextService.currentUser(), id, req.approve(), req.comment()));
    }

    @PostMapping("/{id}/deprecate")
    public ApiResponse<HmsProfileCatalogItem> deprecate(
            @PathVariable Long id,
            @RequestBody(required = false) DeprecateRequest req
    ) {
        String reason = req != null ? req.reason() : null;
        return ApiResponse.ok(catalogService.deprecate(authContextService.currentUser(), id, reason));
    }

    @PostMapping("/{id}/clone")
    public ApiResponse<ProfilePoolManager.ProfileView> cloneTemplate(
            @PathVariable Long id,
            @Valid @RequestBody CloneTemplateRequest req
    ) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(catalogService.cloneToProfile(caller, id, new ProfileCatalogService.CloneTemplateCommand(
                req.profileCode(),
                req.deptId(),
                req.deptName(),
                req.requestedToolTier(),
                req.requestedDailyBudgetUsd(),
                req.requestedMonthlyBudgetUsd(),
                req.requestedGuardMode(),
                req.requestedSensitivityLevel(),
                req.requestedAllowedSkillsJson(),
                req.requestedAllowedMcpsJson()
        )));
    }

    public record CreateTemplateRequest(
            @NotBlank String templateCode,
            @NotBlank String displayName,
            String category,
            String description,
            String version,
            String runtimeMode,
            String defaultModel,
            String toolTier,
            String allowedSkillsJson,
            String allowedMcpsJson,
            String guardMode,
            String sensitivityLevel,
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd,
            String memoryPolicyCode
    ) {
    }

    public record ReviewTemplateRequest(
            boolean approve,
            String comment
    ) {
    }

    public record DeprecateRequest(
            String reason
    ) {
    }

    public record CloneTemplateRequest(
            @NotBlank String profileCode,
            String deptId,
            String deptName,
            String requestedToolTier,
            BigDecimal requestedDailyBudgetUsd,
            BigDecimal requestedMonthlyBudgetUsd,
            String requestedGuardMode,
            String requestedSensitivityLevel,
            String requestedAllowedSkillsJson,
            String requestedAllowedMcpsJson
    ) {
    }
}
