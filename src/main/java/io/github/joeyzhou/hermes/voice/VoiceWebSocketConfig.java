package io.github.joeyzhou.hermes.voice;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * ESP32-S3 语音节点与浏览器 WebRTC 信令轻量 WebSocket 入口（仅 hermes.voice.enabled=true 时启用）。
 */
@Configuration
@EnableWebSocket
@ConditionalOnProperty(prefix = "hermes.voice", name = "enabled", havingValue = "true")
public class VoiceWebSocketConfig implements WebSocketConfigurer {

    private final VoiceBridgeWebSocketHandler handler;

    public VoiceWebSocketConfig(VoiceBridgeWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/voice").setAllowedOriginPatterns("*");
    }

    @Component
    @ConditionalOnProperty(prefix = "hermes.voice", name = "enabled", havingValue = "true")
    public static class VoiceBridgeWebSocketHandler extends TextWebSocketHandler {

        private final ObjectMapper objectMapper;

        public VoiceBridgeWebSocketHandler(ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
        }

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
            JsonNode frame = objectMapper.readTree(message.getPayload());
            String type = frame.path("type").asString("ping");
            Map<String, Object> reply = switch (type) {
                case "hello" -> Map.of(
                        "type", "hello_ack",
                        "protocol", "hermes-voice-v1",
                        "deviceId", frame.path("device_id").asString("esp32-s3"),
                        "speakerGate", "Apache-2.0"
                );
                case "webrtc_offer" -> Map.of(
                        "type", "webrtc_ack",
                        "status", "ready",
                        "iceServers", List.of()
                );
                default -> Map.of("type", "pong", "ts", System.currentTimeMillis());
            };
            session.sendMessage(new TextMessage(objectMapper.writeValueAsString(reply)));
        }
    }
}
