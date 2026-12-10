package io.github.joeyzhou.hermes.voice;

import io.github.joeyzhou.hermes.config.HermesProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(prefix = "hermes.voice", name = "enabled", havingValue = "true")
public class OpenClawGatewayAdapter implements ExternalAgentAdapter {

    private final HermesProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenClawGatewayAdapter(HermesProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }

    @Override
    public String adapterName() {
        return "openclaw-gateway";
    }

    @Override
    public boolean isConfigured() {
        String url = properties.getVoice().getExternalAgentBaseUrl();
        return url != null && !url.isBlank();
    }

    @Override
    public ExternalAgentReply sendMessage(String sessionId, String userId, String prompt) {
        if (!isConfigured()) {
            throw new IllegalStateException("External agent gateway URL is not configured");
        }
        long startNs = System.nanoTime();
        String base = properties.getVoice().getExternalAgentBaseUrl();
        String url = (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + "/v1/chat/completions";
        Map<String, Object> body = Map.of(
                "model", "default",
                "user", userId,
                "session_id", sessionId,
                "messages", List.of(Map.of("role", "user", "content", prompt))
        );
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
            String token = properties.getVoice().getExternalAgentToken();
            if (token != null && !token.isBlank()) {
                builder.header("Authorization", "Bearer " + token);
            }
            HttpResponse<String> resp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return new ExternalAgentReply(resp.statusCode(), "", latencyMs);
            }
            JsonNode root = objectMapper.readTree(resp.body());
            String text = root.path("choices").path(0).path("message").path("content").asString("");
            return new ExternalAgentReply(resp.statusCode(), text, latencyMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("External agent request interrupted", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("External agent gateway unreachable: " + ex.getMessage(), ex);
        }
    }
}
