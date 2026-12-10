package io.github.joeyzhou.hermes.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class RuntimeIsolationTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    void profileEnvironmentSpecIsolatesPathsAndNeverExposesUpstreamKeys(@TempDir Path tempDir) throws Exception {
        HermesProperties props = new HermesProperties();
        props.getRuntime().setProfileRootDir(tempDir.toString());
        props.getRuntime().setControlPlaneProxyUrl("http://hermes-agent-pro:8080/proxy/v1");
        props.getProxy().setOpenaiApiKey("sk-real-upstream-secret-do-not-leak");
        props.getProxy().setAnthropicApiKey("sk-ant-real-secret-do-not-leak");

        ProfilePoolManager poolManager = new ProfilePoolManager(
                null,
                new HttpHermesRuntimeAdapter(props, objectMapper),
                new AuthContextService(),
                null,
                new SecretCrypto("unit-test-secret"),
                props,
                null
        );

        HmsTenantProfile finance = new HmsTenantProfile();
        finance.setTenantId("acme");
        finance.setDeptId("finance");
        finance.setProfileCode("finance-core");
        finance.setRuntimeMode(RuntimeMode.DOCKER_CONTAINER.name());
        finance.setHostPort(8701);
        finance.setDefaultModel("gpt-4o-mini");

        ProfileEnvironmentSpec spec = poolManager.buildEnvironmentSpec(
                finance, "hms_vk_scoped_finance_123", "hp_rt_token_1");
        poolManager.materializeProfileDirectory(spec);

        assertThat(spec.environment().get("OPENAI_BASE_URL")).isEqualTo("http://hermes-agent-pro:8080/proxy/v1");
        assertThat(spec.environment().get("OPENAI_API_KEY")).isEqualTo("hms_vk_scoped_finance_123");
        assertThat(spec.environment().values())
                .doesNotContain("sk-real-upstream-secret-do-not-leak", "sk-ant-real-secret-do-not-leak");
        assertThat(spec.dockerRunCommand())
                .noneMatch(arg -> arg.contains("sk-real-upstream-secret") || arg.contains("sk-ant-real-secret"));

        String envContent = Files.readString(spec.profileDir().resolve(".env"), StandardCharsets.UTF_8);
        assertThat(envContent).contains("OPENAI_API_KEY=hms_vk_scoped_finance_123");
        assertThat(envContent).doesNotContain("sk-real-upstream-secret");
        assertThat(Files.isDirectory(spec.profileDir().resolve("memories"))).isTrue();
        assertThat(Files.isDirectory(spec.profileDir().resolve("workspace"))).isTrue();

        assertThatThrownBy(() -> poolManager.resolveIsolatedDir("acme", "../escape"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> poolManager.resolveIsolatedDir("../etc", "finance"))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void httpRuntimeAdapterHandlesHealthChatSseJsonRpcAndBudget429() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", exchange -> {
            byte[] bytes = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.createContext("/v1/chat/completions", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("trigger_429")) {
                byte[] err = "{\"error\":{\"message\":\"Daily budget exceeded\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            if (reqBody.contains("\"stream\":true")) {
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Hello \"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"Hermes\"}}]}\n\n"
                        + "data: [DONE]\n\n";
                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }
            byte[] ok = """
                    {"id":"cmpl-1","model":"gpt-4o-mini","choices":[{"message":{"role":"assistant","content":"Q4 budget locked"}}],"usage":{"prompt_tokens":12,"completion_tokens":8}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.createContext("/rpc", exchange -> {
            byte[] ok = "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"isolated\":true}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();
        try {
            HermesProperties props = new HermesProperties();
            HttpHermesRuntimeAdapter adapter = new HttpHermesRuntimeAdapter(props, objectMapper);
            HmsTenantProfile profile = new HmsTenantProfile();
            profile.setTenantId("acme");
            profile.setDeptId("finance");
            profile.setProfileCode("finance-core");
            profile.setDefaultModel("gpt-4o-mini");
            profile.setEndpointUrl("http://127.0.0.1:" + server.getAddress().getPort());

            HermesRuntimeAdapter.RuntimeHealth health = adapter.healthCheck(profile, "rt-token");
            assertThat(health.healthy()).isTrue();

            HermesRuntimeAdapter.RuntimeChatResult chatRes = adapter.chat(
                    profile, "rt-token",
                    new HermesRuntimeAdapter.RuntimeChatRequest(
                            "gpt-4o-mini", "s1", "u1",
                            List.of(new HermesRuntimeAdapter.ChatMessage("user", "ping"))
                    ));
            assertThat(chatRes.httpStatus()).isEqualTo(200);
            assertThat(chatRes.reply()).isEqualTo("Q4 budget locked");
            assertThat(chatRes.promptTokens()).isEqualTo(12);

            HermesRuntimeAdapter.RuntimeChatResult limited = adapter.chat(
                    profile, "rt-token",
                    new HermesRuntimeAdapter.RuntimeChatRequest(
                            "gpt-4o-mini", "s1", "u1",
                            List.of(new HermesRuntimeAdapter.ChatMessage("user", "trigger_429"))
                    ));
            assertThat(limited.httpStatus()).isEqualTo(429);
            assertThat(limited.budgetExceeded()).isTrue();

            List<String> chunks = new ArrayList<>();
            adapter.streamChat(
                    profile, "rt-token",
                    new HermesRuntimeAdapter.RuntimeChatRequest(
                            "gpt-4o-mini", "s1", "u1",
                            List.of(new HermesRuntimeAdapter.ChatMessage("user", "stream"))
                    ), chunks::add);
            assertThat(chunks).hasSize(3);
            assertThat(chunks.getLast()).isEqualTo("[DONE]");

            JsonNode rpcRes = adapter.invokeJsonRpc(profile, "rt-token", "memory.stats", Map.of());
            assertThat(rpcRes.path("result").path("isolated").asBoolean()).isTrue();
        } finally {
            server.stop(0);
        }
    }
}
