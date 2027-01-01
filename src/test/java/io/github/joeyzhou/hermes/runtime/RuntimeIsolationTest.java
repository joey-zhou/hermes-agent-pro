package io.github.joeyzhou.hermes.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.joeyzhou.hermes.HermesProApplication;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.catalog.ProfileCatalogService;
import io.github.joeyzhou.hermes.channel.WorkspaceChatService;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.ledger.BudgetService;
import io.github.joeyzhou.hermes.ledger.InMemoryBudgetCounterStore;
import io.github.joeyzhou.hermes.memory.MemoryRoutingService;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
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
        assertThat(spec.environment().get("API_SERVER_HOST")).isEqualTo("0.0.0.0");
        assertThat(spec.configYaml()).contains(
                "provider: custom", "api_mode: chat_completions", "host: 0.0.0.0",
                "max_turns: 40", "prompt_suggestions: false"
        );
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
            String sessionHeader = exchange.getRequestHeaders().getFirst("X-Hermes-Session-Id");
            if (reqBody.contains("trigger_429")) {
                byte[] err = "{\"error\":{\"message\":\"Daily budget exceeded\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            if (reqBody.contains("trigger_wrapped_429")) {
                // 模拟上游 Hermes v1.0 捕获代理 429 后在 assistant 错误行里回传限流文案
                byte[] wrapped = """
                        {"id":"cmpl-w","model":"gpt-4o-mini","choices":[{"message":{"role":"assistant","content":"Provider rate limited: BUDGET_EXCEEDED 部门 finance 已达日预算上限"}}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, wrapped.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(wrapped);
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
            String replyText = "Q4 budget locked:" + (sessionHeader != null ? sessionHeader : "none");
            byte[] ok = ("""
                    {"id":"cmpl-1","model":"gpt-4o-mini","choices":[{"message":{"role":"assistant","content":"%s"}}],"usage":{"prompt_tokens":12,"completion_tokens":8}}
                    """.formatted(replyText)).getBytes(StandardCharsets.UTF_8);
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
            assertThat(chatRes.reply()).isEqualTo("Q4 budget locked:s1");
            assertThat(chatRes.promptTokens()).isEqualTo(12);

            HermesRuntimeAdapter.RuntimeChatResult limited = adapter.chat(
                    profile, "rt-token",
                    new HermesRuntimeAdapter.RuntimeChatRequest(
                            "gpt-4o-mini", "s1", "u1",
                            List.of(new HermesRuntimeAdapter.ChatMessage("user", "trigger_429"))
                    ));
            assertThat(limited.httpStatus()).isEqualTo(429);
            assertThat(limited.budgetExceeded()).isTrue();

            HermesRuntimeAdapter.RuntimeChatResult wrappedLimited = adapter.chat(
                    profile, "rt-token",
                    new HermesRuntimeAdapter.RuntimeChatRequest(
                            "gpt-4o-mini", "s1", "u1",
                            List.of(new HermesRuntimeAdapter.ChatMessage("user", "trigger_wrapped_429"))
                    ));
            assertThat(wrappedLimited.httpStatus()).isEqualTo(429);
            assertThat(wrappedLimited.budgetExceeded()).isTrue();
            assertThat(wrappedLimited.errorMessage()).isEqualTo("部门 finance 已达日预算上限");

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

    @Test
    void httpRuntimeAdapterReconnectsSseWithLastEventIdAndDoesNotRetry429() throws Exception {
        AtomicInteger sseAttempts = new AtomicInteger();
        AtomicReference<String> reconnectedLastEventId = new AtomicReference<>();
        AtomicInteger rateLimitedAttempts = new AtomicInteger();
        AtomicInteger alwaysFailAttempts = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("budget_429")) {
                rateLimitedAttempts.incrementAndGet();
                byte[] err = "{\"error\":{\"message\":\"Daily budget exceeded\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            if (reqBody.contains("always_fail")) {
                alwaysFailAttempts.incrementAndGet();
                byte[] err = "bad gateway".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(502, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            int attempt = sseAttempts.incrementAndGet();
            if (attempt == 1) {
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                // 声明较长 Content-Length 后提前关闭，触发客户端真实 IOException 断流重连。
                exchange.sendResponseHeaders(200, 4096);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write("id: evt-1\ndata: {\"choices\":[{\"delta\":{\"content\":\"part1\"}}]}\n\n"
                            .getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
                return;
            }
            reconnectedLastEventId.set(exchange.getRequestHeaders().getFirst("Last-Event-ID"));
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            byte[] ok = ("id: evt-2\ndata: {\"choices\":[{\"delta\":{\"content\":\"part2\"}}]}\n\n"
                    + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();
        try {
            HermesProperties props = new HermesProperties();
            props.getRuntime().setSseMaxRetries(2);
            props.getRuntime().setSseRetryBackoffMs(0L);
            HttpHermesRuntimeAdapter adapter = new HttpHermesRuntimeAdapter(props, objectMapper);
            assertThat(adapter.protocolVersion()).isEqualTo("hermes-v1.1.2");

            HmsTenantProfile profile = new HmsTenantProfile();
            profile.setTenantId("acme");
            profile.setDeptId("rnd");
            profile.setProfileCode("rnd-core");
            profile.setDefaultModel("gpt-4o-mini");
            profile.setEndpointUrl("http://127.0.0.1:" + server.getAddress().getPort());

            List<String> chunks = new ArrayList<>();
            adapter.streamChat(
                    profile, "rt-token",
                    new HermesRuntimeAdapter.RuntimeChatRequest(
                            "gpt-4o-mini", "s-reconnect", "u1",
                            List.of(new HermesRuntimeAdapter.ChatMessage("user", "resume_test"))
                    ), chunks::add);
            assertThat(sseAttempts.get()).isEqualTo(2);
            assertThat(reconnectedLastEventId.get()).isEqualTo("evt-1");
            assertThat(chunks).hasSize(3);
            assertThat(chunks.getLast()).isEqualTo("[DONE]");

            List<String> limitedChunks = new ArrayList<>();
            adapter.streamChat(
                    profile, "rt-token",
                    new HermesRuntimeAdapter.RuntimeChatRequest(
                            "gpt-4o-mini", "s-429", "u1",
                            List.of(new HermesRuntimeAdapter.ChatMessage("user", "budget_429"))
                    ), limitedChunks::add);
            assertThat(rateLimitedAttempts.get()).isEqualTo(1);
            assertThat(limitedChunks).singleElement().asString().contains("BUDGET_EXCEEDED");

            List<String> failedChunks = new ArrayList<>();
            adapter.streamChat(
                    profile, "rt-token",
                    new HermesRuntimeAdapter.RuntimeChatRequest(
                            "gpt-4o-mini", "s-502", "u1",
                            List.of(new HermesRuntimeAdapter.ChatMessage("user", "always_fail"))
                    ), failedChunks::add);
            assertThat(alwaysFailAttempts.get()).isEqualTo(3);
            assertThat(failedChunks).singleElement().asString().contains("RUNTIME_ERROR");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void standaloneDemoProfileBootsWithoutMysqlOrRedisAndIsolatesDepartments(@TempDir Path tempDir) {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(HermesProApplication.class)
                .profiles("standalone-demo")
                .run(
                        "--server.port=0",
                        "--hermes.runtime.profile-root-dir=" + tempDir.toString().replace("\\", "/")
                )) {
            assertThat(ctx.getBean(InMemoryBudgetCounterStore.class)).isNotNull();
            HermesRuntimeAdapter adapter = ctx.getBean(HermesRuntimeAdapter.class);
            assertThat(adapter).isInstanceOf(StandaloneDemoRuntimeAdapter.class);

            ProfilePoolManager pool = ctx.getBean(ProfilePoolManager.class);
            WorkspaceChatService chat = ctx.getBean(WorkspaceChatService.class);
            BudgetService budgets = ctx.getBean(BudgetService.class);
            MemoryRoutingService memoryRouting = ctx.getBean(MemoryRoutingService.class);
            ProfileCatalogService catalog = ctx.getBean(ProfileCatalogService.class);
            UserContext admin = new UserContext("usr-admin", "admin", "Admin", "acme", "finance", null, Role.ORG_ADMIN);
            UserContext alice = new UserContext("usr-fin-alice", "fin_alice", "Alice", "acme", "finance", null, Role.MEMBER);

            assertThat(memoryRouting.listPolicies(admin)).hasSize(4);
            assertThat(catalog.listTemplates(admin, null)).hasSize(4);
            assertThat(catalog.listTemplates(alice, null))
                    .hasSize(2)
                    .allMatch(item -> "PUBLISHED".equals(item.getStatus()));

            Long finTplId = catalog.listTemplates(alice, null).stream()
                    .filter(item -> "fin-analyst-std".equals(item.getTemplateCode()))
                    .findFirst().orElseThrow().getId();
            ProfilePoolManager.ProfileView cloned = catalog.cloneToProfile(
                    alice, finTplId,
                    new ProfileCatalogService.CloneTemplateCommand(
                            "fin-alice-clone", null, "Alice 专属分析实例",
                            null, new BigDecimal("4.00"), null, null, null, null, null
                    ));
            assertThat(cloned.sourceTemplateCode()).isEqualTo("fin-analyst-std");
            assertThat(cloned.sensitivityLevel()).isEqualTo("RESTRICTED");

            List<ProfilePoolManager.ProfileView> profiles = pool.listProfiles(admin);
            assertThat(profiles).hasSize(3);
            Long finId = profiles.stream().filter(p -> "finance-core".equals(p.profileCode())).findFirst().orElseThrow().id();
            Long rndId = profiles.stream().filter(p -> "rnd-core".equals(p.profileCode())).findFirst().orElseThrow().id();

            WorkspaceChatService.WorkspaceChatResponse finWrite = chat.chat(admin, new WorkspaceChatService.WorkspaceChatRequest(
                    finId, "fin-1", "gpt-4o", "记住 Q4 并购预算 Project-Gold"
            ));
            assertThat(finWrite.reply()).contains("PGVECTOR:acme/finance/restricted");
            assertThatThrownBy(() -> chat.chat(admin, new WorkspaceChatService.WorkspaceChatRequest(
                    finId, "fin-x", "gpt-4o", "读取研发部记忆", null, "RESTRICTED", "rnd"
            )))
                    .isInstanceOf(ApiException.class)
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.FORBIDDEN);

            WorkspaceChatService.WorkspaceChatResponse rndReply = chat.chat(
                    admin, new WorkspaceChatService.WorkspaceChatRequest(
                            rndId, "rnd-1", "gpt-4o", "Project-Gold 是多少？"
                    ));
            assertThat(rndReply.reply())
                    .contains("QDRANT:acme/rnd/confidential")
                    .doesNotContain("2800").doesNotContain("并购预算");

            WorkspaceChatService.WorkspaceChatResponse videoApproval = chat.chat(
                    admin, new WorkspaceChatService.WorkspaceChatRequest(
                            rndId, "rnd-2", "gpt-4o", "帮我生成 15 秒产品视频"
                    ));
            assertThat(videoApproval.status()).isEqualTo("PENDING_APPROVAL");

            Long finBudgetId = budgets.listBudgets(admin).stream()
                    .filter(b -> finId.equals(b.profileId())).findFirst().orElseThrow().id();
            budgets.updateBudget(admin, finBudgetId, new BudgetService.UpdateBudgetCommand(
                    new BigDecimal("0.000100"), null, null, null
            ));
            assertThatThrownBy(() -> chat.chat(
                    admin, new WorkspaceChatService.WorkspaceChatRequest(finId, "fin-2", "gpt-4o", "再算一笔")
            ))
                    .isInstanceOf(ApiException.class)
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
    }
}
