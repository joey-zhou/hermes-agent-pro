package io.github.joeyzhou.hermes.channel.im;

import io.github.joeyzhou.hermes.common.ApiResponse;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/im")
public class ImWebhookController {

    private final ImChannelService imChannelService;

    public ImWebhookController(ImChannelService imChannelService) {
        this.imChannelService = imChannelService;
    }

    @PostMapping("/feishu/events")
    public Map<String, Object> feishuEvents(@RequestBody String body) {
        return imChannelService.handleFeishuEvent(body);
    }

    @PostMapping("/feishu/card-action")
    public Map<String, Object> feishuCardAction(@RequestBody String body) {
        return imChannelService.handleFeishuCardAction(body);
    }

    @PostMapping("/wecom/events")
    public Map<String, Object> wecomEvents(
            @RequestParam(value = "msg_signature", required = false) String signature,
            @RequestParam(value = "timestamp", required = false) String timestamp,
            @RequestParam(value = "nonce", required = false) String nonce,
            @RequestBody String body
    ) {
        return imChannelService.handleWeComEvent(signature, timestamp, nonce, body);
    }

    @GetMapping("/status")
    public ApiResponse<ImChannelService.ImIntegrationStatus> status() {
        return ApiResponse.ok(imChannelService.status());
    }
}
