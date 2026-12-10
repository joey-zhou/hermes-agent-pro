package io.github.joeyzhou.hermes.guard;

import io.github.joeyzhou.hermes.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/guard")
public class GuardController {

    private final OnnxPromptGuard onnxPromptGuard;

    public GuardController(OnnxPromptGuard onnxPromptGuard) {
        this.onnxPromptGuard = onnxPromptGuard;
    }

    @GetMapping("/status")
    public ApiResponse<OnnxPromptGuard.ShieldModelStatus> status() {
        return ApiResponse.ok(onnxPromptGuard.modelStatus());
    }
}
