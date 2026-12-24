package io.github.joeyzhou.hermes.guard;

import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiResponse;
import io.github.joeyzhou.hermes.config.HermesProperties;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/guard")
public class GuardController {

    private final ShieldOnnxPromptGuard promptGuard;
    private final HighRiskRuleEngine ruleEngine;
    private final AuthContextService authContextService;
    private final HermesProperties properties;

    public GuardController(
            ShieldOnnxPromptGuard promptGuard,
            HighRiskRuleEngine ruleEngine,
            AuthContextService authContextService,
            HermesProperties properties
    ) {
        this.promptGuard = promptGuard;
        this.ruleEngine = ruleEngine;
        this.authContextService = authContextService;
        this.properties = properties;
    }

    @GetMapping("/status")
    public ApiResponse<GuardStatusView> status() {
        OnnxPromptGuard.ShieldModelStatus model = promptGuard.modelStatus();
        return ApiResponse.ok(GuardStatusView.from(
                model, properties.getGuard().isPiiRedactionEnabled(), ruleEngine.highCostTemplates()));
    }

    @PatchMapping("/policy")
    public ApiResponse<GuardStatusView> updatePolicy(@RequestBody UpdateGuardPolicyRequest req) {
        UserContext caller = authContextService.currentUser();
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        OnnxPromptGuard.ShieldModelStatus updated = promptGuard.updatePolicy(
                req.mode(), req.onnxEnabled(), req.piiRedactionEnabled());
        return ApiResponse.ok(GuardStatusView.from(
                updated, properties.getGuard().isPiiRedactionEnabled(), ruleEngine.highCostTemplates()));
    }

    public record UpdateGuardPolicyRequest(
            GuardMode mode,
            Boolean onnxEnabled,
            Boolean piiRedactionEnabled
    ) {
    }

    public record GuardStatusView(
            String repoId,
            String huggingfaceUrl,
            String license,
            String mountDir,
            String modelFile,
            String tokenizerFile,
            boolean modelPresent,
            boolean tokenizerPresent,
            boolean enabled,
            GuardMode mode,
            boolean readyForInference,
            double blockThreshold,
            double approvalThreshold,
            boolean piiRedactionEnabled,
            List<HighRiskRuleEngine.ToolPolicyTemplate> highCostPolicies
    ) {
        static GuardStatusView from(
                OnnxPromptGuard.ShieldModelStatus m,
                boolean piiEnabled,
                List<HighRiskRuleEngine.ToolPolicyTemplate> highCostPolicies
        ) {
            return new GuardStatusView(
                    m.repoId(), m.huggingfaceUrl(), m.license(), m.mountDir(),
                    m.modelFile(), m.tokenizerFile(), m.modelPresent(), m.tokenizerPresent(),
                    m.enabled(), m.mode(), m.readyForInference(),
                    m.blockThreshold(), m.approvalThreshold(), piiEnabled, highCostPolicies
            );
        }
    }
}
