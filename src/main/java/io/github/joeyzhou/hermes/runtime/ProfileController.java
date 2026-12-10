package io.github.joeyzhou.hermes.runtime;

import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/profiles")
public class ProfileController {

    private final AuthContextService authContextService;
    private final ProfilePoolManager profilePoolManager;

    public ProfileController(AuthContextService authContextService, ProfilePoolManager profilePoolManager) {
        this.authContextService = authContextService;
        this.profilePoolManager = profilePoolManager;
    }

    @GetMapping
    public ApiResponse<List<ProfilePoolManager.ProfileView>> listProfiles() {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(profilePoolManager.listProfiles(caller));
    }

    @PostMapping
    public ApiResponse<ProfilePoolManager.ProfileView> createProfile(@Valid @RequestBody CreateProfileRequest req) {
        UserContext caller = authContextService.currentUser();
        ProfilePoolManager.CreateProfileCommand cmd = new ProfilePoolManager.CreateProfileCommand(
                req.deptId(),
                req.deptName(),
                req.profileCode(),
                req.runtimeMode(),
                req.endpointUrl(),
                req.hostPort(),
                req.allowedSkillsJson(),
                req.allowedMcpsJson(),
                req.defaultModel(),
                req.dailyBudgetUsd(),
                req.monthlyBudgetUsd()
        );
        return ApiResponse.ok(profilePoolManager.createProfile(caller, cmd));
    }

    @PostMapping("/{id}/start")
    public ApiResponse<ProfilePoolManager.ProfileView> startProfile(@PathVariable Long id) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(profilePoolManager.startProfile(caller, id));
    }

    @PostMapping("/{id}/stop")
    public ApiResponse<ProfilePoolManager.ProfileView> stopProfile(@PathVariable Long id) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(profilePoolManager.stopProfile(caller, id));
    }

    @GetMapping("/{id}/health")
    public ApiResponse<HermesRuntimeAdapter.RuntimeHealth> health(@PathVariable Long id) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(profilePoolManager.probeHealth(caller, id));
    }

    public record CreateProfileRequest(
            @NotBlank String deptId,
            @NotBlank String deptName,
            @NotBlank String profileCode,
            RuntimeMode runtimeMode,
            String endpointUrl,
            Integer hostPort,
            String allowedSkillsJson,
            String allowedMcpsJson,
            String defaultModel,
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd
    ) {
    }
}
