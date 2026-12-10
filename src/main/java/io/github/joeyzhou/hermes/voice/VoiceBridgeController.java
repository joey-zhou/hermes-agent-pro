package io.github.joeyzhou.hermes.voice;

import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiResponse;
import io.github.joeyzhou.hermes.config.HermesProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/voice")
@ConditionalOnProperty(prefix = "hermes.voice", name = "enabled", havingValue = "true")
public class VoiceBridgeController {

    private final AuthContextService authContextService;
    private final VoiceBridgeService voiceBridgeService;
    private final HermesProperties properties;

    public VoiceBridgeController(
            AuthContextService authContextService,
            VoiceBridgeService voiceBridgeService,
            HermesProperties properties
    ) {
        this.authContextService = authContextService;
        this.voiceBridgeService = voiceBridgeService;
        this.properties = properties;
    }

    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> status() {
        return ApiResponse.ok(Map.of(
                "enabled", true,
                "wsEndpoint", "/ws/voice",
                "speakerThreshold", properties.getVoice().getSpeakerThreshold(),
                "speakerLicense", "Apache-2.0",
                "externalAgentConfigured", !properties.getVoice().getExternalAgentBaseUrl().isBlank()
        ));
    }

    @PostMapping("/voiceprint/enroll")
    public ApiResponse<Void> enroll(@RequestBody EnrollRequest req) {
        UserContext caller = authContextService.currentUser();
        voiceBridgeService.enrollVoiceprint(caller.userId(), req.embedding());
        return ApiResponse.okMessage("声纹已登记");
    }

    @PostMapping("/utterance")
    public ApiResponse<VoiceBridgeService.VoiceCommandResult> utterance(@Valid @RequestBody UtteranceRequest req) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(voiceBridgeService.handleUtterance(
                caller,
                new VoiceBridgeService.VoiceUtteranceCommand(
                        req.deviceId(), req.source(), req.profileId(),
                        req.transcript(), req.speakerEmbedding(), req.useExternalAgent()
                )
        ));
    }

    public record EnrollRequest(float[] embedding) {
    }

    public record UtteranceRequest(
            String deviceId,
            String source,
            Long profileId,
            @NotBlank String transcript,
            float[] speakerEmbedding,
            boolean useExternalAgent
    ) {
    }
}
