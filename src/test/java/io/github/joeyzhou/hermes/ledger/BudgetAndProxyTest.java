package io.github.joeyzhou.hermes.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.ledger.entity.HmsVirtualKey;
import io.github.joeyzhou.hermes.ledger.mapper.HmsVirtualKeyMapper;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class BudgetAndProxyTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void concurrentVirtualThreadsNeverOverspendOneCentHardBudget() throws Exception {
        HermesProperties props = new HermesProperties();
        props.getProxy().setMinReserveUsd(new BigDecimal("0.002500"));
        InMemoryCounterStore counterStore = new InMemoryCounterStore();
        ModelPricingCatalog pricing = new ModelPricingCatalog(props);
        BudgetService budgetService = new BudgetService(
                null, null, counterStore, pricing,
                new SecretCrypto("budget-test-key"), new AuthContextService(), null, fixedClock
        );

        HmsVirtualKey financeKey = new HmsVirtualKey();
        financeKey.setId(1L);
        financeKey.setTenantId("acme");
        financeKey.setDeptId("finance");
        financeKey.setProfileId(1L);
        financeKey.setDailyBudgetUsd(new BigDecimal("0.010000"));
        financeKey.setMonthlyBudgetUsd(new BigDecimal("1.000000"));
        financeKey.setSoftAlertRatio(new BigDecimal("0.8000"));
        financeKey.setStatus("ACTIVE");

        int concurrency = 48;
        CountDownLatch ready = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();
        AtomicInteger rejected429 = new AtomicInteger();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                futures.add(pool.submit(() -> {
                    try {
                        ready.await();
                        budgetService.preCheckAndReserve(financeKey, "gpt-4o-mini", 10);
                        allowed.incrementAndGet();
                    } catch (ApiException ex) {
                        if (ex.getStatus() == HttpStatus.TOO_MANY_REQUESTS) {
                            rejected429.incrementAndGet();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            ready.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        }

        // $0.01 上限下每次预占 $0.0025，48 个并发虚拟线程只能严格放行 4 次、拦截 44 次。
        assertThat(allowed.get()).isEqualTo(4);
        assertThat(rejected429.get()).isEqualTo(44);
        BudgetCounterStore.SpendSnapshot spend = counterStore.currentSpend(
                budgetService.dailyKey("acme", "finance"),
                budgetService.monthlyKey("acme", "finance")
        );
        assertThat(spend.dailySpentMicroUsd()).isEqualTo(10_000L);
    }

    @Test
    void proxyStreamsSseInjectsRealUpstreamKeyAndTripsCircuitBreakerAtOneCent() throws Exception {
        AtomicReference<String> seenOpenAiAuth = new AtomicReference<>();
        AtomicReference<String> seenAnthropicKey = new AtomicReference<>();

        HttpServer upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/v1/chat/completions", exchange -> {
            seenOpenAiAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (req.contains("\"stream\":true")) {
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                String sse = "data: {\"id\":\"1\",\"choices\":[{\"delta\":{\"content\":\"Audit \"}}]}\n\n"
                        + "data: {\"id\":\"1\",\"choices\":[{\"delta\":{\"content\":\"passed\"}}],\"usage\":{\"prompt_tokens\":2000,\"completion_tokens\":500}}\n\n"
                        + "data: [DONE]\n\n";
                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }
            byte[] ok = """
                    {"id":"cmpl-1","model":"gpt-4o","choices":[{"message":{"role":"assistant","content":"ok"}}],"usage":{"prompt_tokens":2000,"completion_tokens":500}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        upstream.createContext("/v1/messages", exchange -> {
            seenAnthropicKey.set(exchange.getRequestHeaders().getFirst("x-api-key"));
            byte[] ok = """
                    {"id":"msg-1","model":"claude-3-5-haiku","content":[{"type":"text","text":"claude ok"}],"usage":{"input_tokens":100,"output_tokens":50}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        upstream.start();
        try {
            String base = "http://127.0.0.1:" + upstream.getAddress().getPort() + "/v1";
            HermesProperties props = new HermesProperties();
            props.getProxy().setOpenaiBaseUrl(base);
            props.getProxy().setOpenaiApiKey("sk-real-openai-key");
            props.getProxy().setAnthropicBaseUrl(base);
            props.getProxy().setAnthropicApiKey("sk-real-anthropic-key");

            SecretCrypto crypto = new SecretCrypto("proxy-test-secret");
            String rawVk = "hms_vk_finance_demo_token";
            HmsVirtualKey vk = new HmsVirtualKey();
            vk.setId(10L);
            vk.setTenantId("acme");
            vk.setDeptId("finance");
            vk.setProfileId(1L);
            vk.setKeyHash(crypto.sha256Hex(rawVk));
            vk.setDailyBudgetUsd(new BigDecimal("0.010000"));
            vk.setMonthlyBudgetUsd(new BigDecimal("5.000000"));
            vk.setSoftAlertRatio(new BigDecimal("0.8000"));
            vk.setStatus("ACTIVE");

            HmsVirtualKeyMapper vkMapper = mock(HmsVirtualKeyMapper.class);
            when(vkMapper.selectOne(any())).thenReturn(vk);

            InMemoryCounterStore counterStore = new InMemoryCounterStore();
            BudgetService budgetService = new BudgetService(
                    vkMapper, null, counterStore, new ModelPricingCatalog(props),
                    crypto, new AuthContextService(), null, fixedClock
            );
            ModelProxyService proxyService = new ModelProxyService(
                    budgetService, null, crypto, props, objectMapper
            );

            // 0. OpenAI 模型清单端点校验（上游 Hermes custom provider 启动探测）
            ResponseEntity<?> modelsRes = proxyService.listModels("Bearer " + rawVk);
            assertThat(modelsRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(modelsRes.getBody().toString()).contains("gpt-4o", "claude-sonnet-4-5");

            // 1. Anthropic 协议转发验证：真实上游 key 注入 + 扣费记账
            ResponseEntity<?> antRes = proxyService.forwardAnthropicMessages(
                    rawVk, null, "2023-06-01", "u-fin",
                    "{\"model\":\"claude-3-5-haiku\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"
            );
            assertThat(antRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(seenAnthropicKey.get()).isEqualTo("sk-real-anthropic-key");

            // 2. OpenAI 流式 SSE 透传：2000 prompt + 500 completion tokens on gpt-4o = $0.010000，恰好触顶 $0.01
            ResponseEntity<?> sseRes = proxyService.forwardOpenAiChat(
                    "Bearer " + rawVk, "u-fin",
                    "{\"model\":\"gpt-4o\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"summarize Q4\"}]}"
            );
            assertThat(sseRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(seenOpenAiAuth.get()).isEqualTo("Bearer sk-real-openai-key");
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            ((StreamingResponseBody) sseRes.getBody()).writeTo(captured);
            String sseText = captured.toString(StandardCharsets.UTF_8);
            assertThat(sseText).contains("Audit ").contains("passed").contains("[DONE]");

            // 3. 紧接着下一笔请求立即触发 HTTP 429 Budget Exceeded 硬熔断并附带 x-should-retry: false
            ResponseEntity<StreamingResponseBody> blocked = proxyService.forwardOpenAiChat(
                    "Bearer " + rawVk, "u-fin",
                    "{\"model\":\"gpt-4o\",\"stream\":false,\"messages\":[{\"role\":\"user\",\"content\":\"next turn\"}]}"
            );
            assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(blocked.getHeaders().getFirst("x-should-retry")).isEqualTo("false");
            ByteArrayOutputStream blockedOut = new ByteArrayOutputStream();
            blocked.getBody().writeTo(blockedOut);
            assertThat(blockedOut.toString(StandardCharsets.UTF_8)).contains("BUDGET_EXCEEDED");
        } finally {
            upstream.stop(0);
        }
    }

    private static final class InMemoryCounterStore implements BudgetCounterStore {

        private final Map<String, Long> counters = new ConcurrentHashMap<>();
        private final ReentrantLock lock = new ReentrantLock();

        @Override
        public ReservationResult tryReserve(
                String dailyKey,
                String monthlyKey,
                long reserveMicroUsd,
                long dailyLimitMicroUsd,
                long monthlyLimitMicroUsd,
                long dailyTtlSeconds,
                long monthlyTtlSeconds
        ) {
            lock.lock();
            try {
                long dCur = counters.getOrDefault(dailyKey, 0L);
                long mCur = counters.getOrDefault(monthlyKey, 0L);
                if (dailyLimitMicroUsd >= 0 && (dCur >= dailyLimitMicroUsd || dCur + reserveMicroUsd > dailyLimitMicroUsd)) {
                    return new ReservationResult(false, dCur, mCur, "DAILY");
                }
                if (monthlyLimitMicroUsd >= 0 && (mCur >= monthlyLimitMicroUsd || mCur + reserveMicroUsd > monthlyLimitMicroUsd)) {
                    return new ReservationResult(false, dCur, mCur, "MONTHLY");
                }
                long dNext = dCur + reserveMicroUsd;
                long mNext = mCur + reserveMicroUsd;
                counters.put(dailyKey, dNext);
                counters.put(monthlyKey, mNext);
                return new ReservationResult(true, dNext, mNext, "NONE");
            } finally {
                lock.unlock();
            }
        }

        @Override
        public SpendSnapshot settle(
                String dailyKey,
                String monthlyKey,
                long deltaMicroUsd,
                long dailyTtlSeconds,
                long monthlyTtlSeconds
        ) {
            lock.lock();
            try {
                long dNext = Math.max(0L, counters.getOrDefault(dailyKey, 0L) + deltaMicroUsd);
                long mNext = Math.max(0L, counters.getOrDefault(monthlyKey, 0L) + deltaMicroUsd);
                counters.put(dailyKey, dNext);
                counters.put(monthlyKey, mNext);
                return new SpendSnapshot(dNext, mNext);
            } finally {
                lock.unlock();
            }
        }

        @Override
        public SpendSnapshot currentSpend(String dailyKey, String monthlyKey) {
            lock.lock();
            try {
                return new SpendSnapshot(counters.getOrDefault(dailyKey, 0L), counters.getOrDefault(monthlyKey, 0L));
            } finally {
                lock.unlock();
            }
        }

        @Override
        public void reset(String dailyKey, String monthlyKey) {
            lock.lock();
            try {
                counters.remove(dailyKey);
                counters.remove(monthlyKey);
            } finally {
                lock.unlock();
            }
        }
    }
}
