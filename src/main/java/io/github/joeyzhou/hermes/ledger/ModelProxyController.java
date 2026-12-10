package io.github.joeyzhou.hermes.ledger;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/proxy/v1")
public class ModelProxyController {

    private final ModelProxyService modelProxyService;

    public ModelProxyController(ModelProxyService modelProxyService) {
        this.modelProxyService = modelProxyService;
    }

    @PostMapping("/chat/completions")
    public ResponseEntity<?> chatCompletions(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Hermes-User", required = false) String userId,
            @RequestBody String body
    ) {
        return modelProxyService.forwardOpenAiChat(authorization, userId, body);
    }

    @PostMapping("/messages")
    public ResponseEntity<?> anthropicMessages(
            @RequestHeader(value = "x-api-key", required = false) String xApiKey,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "anthropic-version", required = false) String anthropicVersion,
            @RequestHeader(value = "X-Hermes-User", required = false) String userId,
            @RequestBody String body
    ) {
        return modelProxyService.forwardAnthropicMessages(
                xApiKey, authorization, anthropicVersion, userId, body);
    }
}
