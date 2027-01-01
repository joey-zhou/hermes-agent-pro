package io.github.joeyzhou.hermes.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.memory.entity.HmsMemoryRoutingPolicy;
import io.github.joeyzhou.hermes.memory.mapper.HmsMemoryRoutingPolicyMapper;
import io.github.joeyzhou.hermes.runtime.HermesRuntimeAdapter;
import io.github.joeyzhou.hermes.runtime.HttpHermesRuntimeAdapter;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class MemoryRoutingTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    void routePrecedenceAndFailClosedCrossZoneInvariants() {
        HmsMemoryRoutingPolicyMapper mapper = mock(HmsMemoryRoutingPolicyMapper.class);
        AuditService audit = mock(AuditService.class);
        MemoryRoutingService service = new MemoryRoutingService(mapper, new AuthContextService(), audit);

        HmsMemoryRoutingPolicy finRestricted = policy(
                1L, "fin-restricted", "acme", "finance", "RESTRICTED", "PGVECTOR",
                "postgresql://pg.internal:5432/fin", "acme/finance/restricted", false, 10, true);
        HmsMemoryRoutingPolicy rndConf = policy(
                2L, "rnd-conf", "acme", "rnd", "CONFIDENTIAL", "QDRANT",
                "http://qdrant.internal:6333", "acme/rnd/confidential", false, 20, true);
        HmsMemoryRoutingPolicy wildcardInternal = policy(
                3L, "org-internal", "acme", "*", "INTERNAL", "HERMES_LOCAL",
                null, "acme/shared/internal", true, 100, true);
        HmsMemoryRoutingPolicy wildcardPublic = policy(
                4L, "org-public", "acme", "*", "PUBLIC", "MEM0",
                "http://mem0.internal:8000", "acme/shared/public", true, 200, true);
        HmsMemoryRoutingPolicy disabledTop = policy(
                5L, "fin-disabled", "acme", "finance", "RESTRICTED", "HONCHO",
                "http://honcho.internal:8000", "acme/finance/disabled", false, 1, false);

        when(mapper.selectList(any())).thenReturn(List.of(
                finRestricted, rndConf, wildcardInternal, wildcardPublic, disabledTop));

        // 禁用策略不参与匹配，财务高敏感命中专属 PGVECTOR 策略。
        MemoryRoutingService.MemoryRouteDecision finDecision = service.resolveRoute(
                "acme", "finance", 1L, "u-alice", "RESTRICTED", null);
        assertThat(finDecision.policyCode()).isEqualTo("fin-restricted");
        assertThat(finDecision.providerType()).isEqualTo("PGVECTOR");
        assertThat(finDecision.toHeaders())
                .containsEntry("X-Hermes-Memory-Provider", "PGVECTOR")
                .containsEntry("X-Hermes-Memory-Namespace", "acme/finance/restricted")
                .containsEntry("X-Hermes-Memory-Policy", "fin-restricted")
                .containsEntry("X-Hermes-Data-Sensitivity", "RESTRICTED");

        // 未知部门的 RESTRICTED 请求无满足等级的策略，必须 Fail-Closed 拒绝（不能降级到 INTERNAL）。
        assertThatThrownBy(() -> service.resolveRoute(
                "acme", "marketing", 9L, "u-mkt", "RESTRICTED", null))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 财务部禁止跨区读取研发部记忆。
        assertThatThrownBy(() -> service.resolveRoute(
                "acme", "finance", 1L, "u-alice", "RESTRICTED", "rnd"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 即便发起方允许跨区，若目标区策略关闭跨区读取（rnd），仍须 Fail-Closed 拒绝。
        assertThatThrownBy(() -> service.resolveRoute(
                "acme", "ops", 3L, "u-ops", "INTERNAL", "rnd"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 发起方允许跨区且目标公开区允许跨区、且不升敏感等级时，放行并写审计。
        MemoryRoutingService.MemoryRouteDecision crossAllowed = service.resolveRoute(
                "acme", "ops", 3L, "u-ops", "INTERNAL", "acme/shared/public");
        assertThat(crossAllowed.crossZoneApproved()).isTrue();

        ArgumentCaptor<AuditEventRecord> auditCaptor = ArgumentCaptor.forClass(AuditEventRecord.class);
        verify(audit, org.mockito.Mockito.atLeast(3)).record(auditCaptor.capture());
        assertThat(auditCaptor.getAllValues())
                .extracting(AuditEventRecord::eventType)
                .contains("MEMORY_ROUTE_DENIED", "MEMORY_CROSS_ZONE_DENIED", "MEMORY_CROSS_ZONE_ALLOWED");

        // 普通成员禁止创建记忆路由策略。
        UserContext member = new UserContext("u-alice", "fin_alice", "Alice", "acme", "finance", 1L, Role.MEMBER);
        assertThatThrownBy(() -> service.createPolicy(member, new MemoryRoutingService.CreatePolicyCommand(
                "self-open", "finance", "PUBLIC", "MEM0", null, "acme/fin/open", true, 1, true, null
        )))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void httpRuntimeAdapterForwardsMemoryRoutingHeaders() throws Exception {
        AtomicReference<String> seenProvider = new AtomicReference<>();
        AtomicReference<String> seenNamespace = new AtomicReference<>();
        AtomicReference<String> seenPolicy = new AtomicReference<>();
        AtomicReference<String> seenSensitivity = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            seenProvider.set(exchange.getRequestHeaders().getFirst("X-Hermes-Memory-Provider"));
            seenNamespace.set(exchange.getRequestHeaders().getFirst("X-Hermes-Memory-Namespace"));
            seenPolicy.set(exchange.getRequestHeaders().getFirst("X-Hermes-Memory-Policy"));
            seenSensitivity.set(exchange.getRequestHeaders().getFirst("X-Hermes-Data-Sensitivity"));
            byte[] ok = """
                    {"id":"cmpl-m","model":"gpt-4o","choices":[{"message":{"role":"assistant","content":"ok"}}],"usage":{"prompt_tokens":5,"completion_tokens":3}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();
        try {
            HttpHermesRuntimeAdapter adapter = new HttpHermesRuntimeAdapter(new HermesProperties(), objectMapper);
            HmsTenantProfile profile = new HmsTenantProfile();
            profile.setTenantId("acme");
            profile.setDeptId("finance");
            profile.setProfileCode("finance-core");
            profile.setEndpointUrl("http://127.0.0.1:" + server.getAddress().getPort());
            profile.setDefaultModel("gpt-4o");

            adapter.chat(profile, "rt-tok", new HermesRuntimeAdapter.RuntimeChatRequest(
                    "gpt-4o", "s-mem", "u1",
                    List.of(new HermesRuntimeAdapter.ChatMessage("user", "ping")),
                    Map.of(
                            "X-Hermes-Memory-Provider", "PGVECTOR",
                            "X-Hermes-Memory-Namespace", "acme/finance/restricted",
                            "X-Hermes-Memory-Policy", "fin-restricted",
                            "X-Hermes-Data-Sensitivity", "RESTRICTED"
                    )
            ));

            assertThat(seenProvider.get()).isEqualTo("PGVECTOR");
            assertThat(seenNamespace.get()).isEqualTo("acme/finance/restricted");
            assertThat(seenPolicy.get()).isEqualTo("fin-restricted");
            assertThat(seenSensitivity.get()).isEqualTo("RESTRICTED");
        } finally {
            server.stop(0);
        }
    }

    private static HmsMemoryRoutingPolicy policy(
            Long id,
            String code,
            String tenant,
            String dept,
            String sensitivity,
            String provider,
            String endpoint,
            String namespace,
            boolean crossZone,
            int priority,
            boolean enabled
    ) {
        HmsMemoryRoutingPolicy p = new HmsMemoryRoutingPolicy();
        p.setId(id);
        p.setPolicyCode(code);
        p.setTenantId(tenant);
        p.setDeptId(dept);
        p.setSensitivityLevel(sensitivity);
        p.setProviderType(provider);
        p.setEndpointUrl(endpoint);
        p.setNamespace(namespace);
        p.setAllowCrossZoneRead(crossZone);
        p.setPriority(priority);
        p.setEnabled(enabled);
        return p;
    }
}
