package io.github.joeyzhou.hermes.memory;

import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiResponse;
import io.github.joeyzhou.hermes.memory.entity.HmsMemoryRoutingPolicy;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/memory-routes")
public class MemoryRoutingController {

    private final AuthContextService authContextService;
    private final MemoryRoutingService memoryRoutingService;
    private final ProfilePoolManager profilePoolManager;

    public MemoryRoutingController(
            AuthContextService authContextService,
            MemoryRoutingService memoryRoutingService,
            ProfilePoolManager profilePoolManager
    ) {
        this.authContextService = authContextService;
        this.memoryRoutingService = memoryRoutingService;
        this.profilePoolManager = profilePoolManager;
    }

    @GetMapping
    public ApiResponse<List<HmsMemoryRoutingPolicy>> list() {
        return ApiResponse.ok(memoryRoutingService.listPolicies(authContextService.currentUser()));
    }

    @PostMapping
    public ApiResponse<HmsMemoryRoutingPolicy> create(@Valid @RequestBody CreatePolicyRequest req) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(memoryRoutingService.createPolicy(caller, new MemoryRoutingService.CreatePolicyCommand(
                req.policyCode(),
                req.deptId(),
                req.sensitivityLevel(),
                req.providerType(),
                req.endpointUrl(),
                req.namespace(),
                req.allowCrossZoneRead(),
                req.priority(),
                req.enabled(),
                req.description()
        )));
    }

    @PatchMapping("/{id}")
    public ApiResponse<HmsMemoryRoutingPolicy> update(
            @PathVariable Long id,
            @RequestBody UpdatePolicyRequest req
    ) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(memoryRoutingService.updatePolicy(caller, id, new MemoryRoutingService.UpdatePolicyCommand(
                req.sensitivityLevel(),
                req.providerType(),
                req.endpointUrl(),
                req.namespace(),
                req.allowCrossZoneRead(),
                req.priority(),
                req.enabled(),
                req.description()
        )));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable Long id) {
        UserContext caller = authContextService.currentUser();
        memoryRoutingService.deletePolicy(caller, id);
        return ApiResponse.ok(Map.of("deleted", true, "id", id));
    }

    @PostMapping("/simulate")
    public ApiResponse<SimulationResponse> simulate(@RequestBody SimulateRequest req) {
        UserContext caller = authContextService.currentUser();
        HmsTenantProfile profile = req.profileId() != null
                ? profilePoolManager.getAuthorizedProfile(caller, req.profileId())
                : profilePoolManager.resolveCallerDefaultProfile(caller);
        MemoryRoutingService.MemoryRouteDecision decision = memoryRoutingService.resolveForProfile(
                profile, caller.userId(), req.sensitivityLevel(), req.targetZone()
        );
        return ApiResponse.ok(new SimulationResponse(decision, decision.toHeaders()));
    }

    public record CreatePolicyRequest(
            @NotBlank String policyCode,
            @NotBlank String deptId,
            @NotBlank String sensitivityLevel,
            @NotBlank String providerType,
            String endpointUrl,
            @NotBlank String namespace,
            Boolean allowCrossZoneRead,
            Integer priority,
            Boolean enabled,
            String description
    ) {
    }

    public record UpdatePolicyRequest(
            String sensitivityLevel,
            String providerType,
            String endpointUrl,
            String namespace,
            Boolean allowCrossZoneRead,
            Integer priority,
            Boolean enabled,
            String description
    ) {
    }

    public record SimulateRequest(
            Long profileId,
            String sensitivityLevel,
            String targetZone
    ) {
    }

    public record SimulationResponse(
            MemoryRoutingService.MemoryRouteDecision decision,
            Map<String, String> injectedHeaders
    ) {
    }
}
