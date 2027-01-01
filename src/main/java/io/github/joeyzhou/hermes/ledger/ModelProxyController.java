package io.github.joeyzhou.hermes.ledger;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/proxy/v1")
public class ModelProxyController {

    private final ModelProxyService modelProxyService;

    public ModelProxyController(ModelProxyService modelProxyService) {
        this.modelProxyService = modelProxyService;
    }

    @GetMapping("/models")
    public ResponseEntity<?> listModels(
            @RequestHeader(value = "Authorization", required = false) String authorization
    ) {
        return modelProxyService.listModels(authorization);
    }

    @PostMapping("/chat/completions")
    public ResponseEntity<StreamingResponseBody> chatCompletions(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Hermes-User", required = false) String userId,
            @RequestHeader(value = "X-Hermes-Data-Sensitivity", required = false) String sensitivityLevel,
            @RequestHeader(value = "X-Hermes-Memory-Zone", required = false) String memoryZone,
            @RequestBody String body
    ) {
        return modelProxyService.forwardOpenAiChat(authorization, userId, sensitivityLevel, memoryZone, body);
    }

    @PostMapping("/messages")
    public ResponseEntity<StreamingResponseBody> anthropicMessages(
            @RequestHeader(value = "x-api-key", required = false) String xApiKey,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "anthropic-version", required = false) String anthropicVersion,
            @RequestHeader(value = "X-Hermes-User", required = false) String userId,
            @RequestHeader(value = "X-Hermes-Data-Sensitivity", required = false) String sensitivityLevel,
            @RequestHeader(value = "X-Hermes-Memory-Zone", required = false) String memoryZone,
            @RequestBody String body
    ) {
        return modelProxyService.forwardAnthropicMessages(
                xApiKey, authorization, anthropicVersion, userId, sensitivityLevel, memoryZone, body);
    }
}
