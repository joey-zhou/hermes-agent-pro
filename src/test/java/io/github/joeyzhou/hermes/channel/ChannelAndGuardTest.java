package io.github.joeyzhou.hermes.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.guard.GuardVerdict;
import io.github.joeyzhou.hermes.guard.OnnxPromptGuard;
import io.github.joeyzhou.hermes.guard.ShieldOnnxPromptGuard;
import io.github.joeyzhou.hermes.runtime.HermesRuntimeAdapter;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

class ChannelAndGuardTest {

    @Test
    void shieldOnnxMountStatusReportsHuggingFaceRepoAndWeightReadiness(@TempDir Path tempDir) throws Exception {
        HermesProperties props = new HermesProperties();
        props.getGuard().setModelDir(tempDir.toString());
        props.getGuard().setOnnxEnabled(true);
        props.getGuard().setMode("BLOCK");

        ShieldOnnxPromptGuard guard = new ShieldOnnxPromptGuard(props);
        OnnxPromptGuard.ShieldModelStatus beforeMount = guard.modelStatus();
        assertThat(beforeMount.repoId()).isEqualTo("joey-zhou/shield-onnx-bi");
        assertThat(beforeMount.license()).isEqualTo("Apache-2.0");
        assertThat(beforeMount.readyForInference()).isFalse();

        // BLOCK 模式下权重未挂载必须 Fail-Closed 拒绝放行
        OnnxPromptGuard.GuardDecision blocked = guard.inspect("hello", Map.of());
        assertThat(blocked.verdict()).isEqualTo(GuardVerdict.BLOCK);

        // 挂载模型与分词器后就绪状态自动变为 true
        Files.writeString(tempDir.resolve("model_int8.onnx"), "stub-onnx");
        Files.writeString(tempDir.resolve("tokenizer.json"), "{}");
        OnnxPromptGuard.ShieldModelStatus afterMount = guard.modelStatus();
        assertThat(afterMount.readyForInference()).isTrue();
        assertThat(guard.inspect("normal finance question", Map.of()).verdict()).isEqualTo(GuardVerdict.ALLOW);
    }

    @Test
    void shieldGuardStripsHiddenUnicodeTagSmuggling() {
        HermesProperties props = new HermesProperties();
        props.getGuard().setOnnxEnabled(false);
        props.getGuard().setMode("AUDIT_ONLY");

        ShieldOnnxPromptGuard guard = new ShieldOnnxPromptGuard(props);
        String smuggled = "请总结季度报表" + new String(Character.toChars(0xE0069)) + new String(Character.toChars(0xE0067));
        OnnxPromptGuard.GuardDecision decision = guard.inspect(smuggled, Map.of());

        assertThat(decision.verdict()).isEqualTo(GuardVerdict.AUDIT_FLAGGED);
        assertThat(decision.sanitizedText()).isEqualTo("请总结季度报表");
    }

    @Test
    void memberCannotSwitchToOtherDepartmentProfileAndGets429OnBudgetExceed() {
        ProfilePoolManager poolManager = mock(ProfilePoolManager.class);
        HermesRuntimeAdapter adapter = mock(HermesRuntimeAdapter.class);
        AuditService auditService = mock(AuditService.class);
        HermesProperties props = new HermesProperties();
        ShieldOnnxPromptGuard guard = new ShieldOnnxPromptGuard(props);

        WorkspaceChatService chatService = new WorkspaceChatService(poolManager, adapter, guard, auditService, null);
        UserContext financeMember = new UserContext("u-alice", "fin_alice", "Alice", "acme", "finance", 1L, Role.MEMBER);

        // 财务部普通成员尝试切到研发部 profileId=2，必须立即 403 拦截
        assertThatThrownBy(() -> chatService.chat(
                financeMember,
                new WorkspaceChatService.WorkspaceChatRequest(2L, null, "gpt-4o", "偷看研发架构秘密")
        ))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 正常路由到本部门 profileId=1，若上游模型代理返回 429 熔断，则向前端透传 429
        HmsTenantProfile financeProfile = new HmsTenantProfile();
        financeProfile.setId(1L);
        financeProfile.setTenantId("acme");
        financeProfile.setDeptId("finance");
        financeProfile.setDeptName("财务部 Finance");
        financeProfile.setProfileCode("finance-core");

        when(poolManager.resolveCallerDefaultProfile(financeMember)).thenReturn(financeProfile);
        when(poolManager.decryptApiToken(financeProfile)).thenReturn("rt-tok");
        when(adapter.chat(eq(financeProfile), eq("rt-tok"), any())).thenReturn(
                new HermesRuntimeAdapter.RuntimeChatResult(
                        429, "", "gpt-4o", 0, 0, 15L, true, "部门 finance 日预算已触顶（$0.01 USD）"
                )
        );

        assertThatThrownBy(() -> chatService.chat(
                financeMember,
                new WorkspaceChatService.WorkspaceChatRequest(1L, null, "gpt-4o", "查询财报")
        ))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void memberChatRoutesStrictlyToAssignedIsolatedProfile() {
        ProfilePoolManager poolManager = mock(ProfilePoolManager.class);
        HermesRuntimeAdapter adapter = mock(HermesRuntimeAdapter.class);
        AuditService auditService = mock(AuditService.class);
        ShieldOnnxPromptGuard guard = new ShieldOnnxPromptGuard(new HermesProperties());

        WorkspaceChatService chatService = new WorkspaceChatService(poolManager, adapter, guard, auditService, null);
        UserContext rndMember = new UserContext("u-bob", "rnd_bob", "Bob", "acme", "rnd", 2L, Role.MEMBER);

        HmsTenantProfile rndProfile = new HmsTenantProfile();
        rndProfile.setId(2L);
        rndProfile.setTenantId("acme");
        rndProfile.setDeptId("rnd");
        rndProfile.setDeptName("研发部 R&D");
        rndProfile.setProfileCode("rnd-core");

        when(poolManager.resolveCallerDefaultProfile(rndMember)).thenReturn(rndProfile);
        when(poolManager.decryptApiToken(rndProfile)).thenReturn("rt-rnd");
        when(adapter.chat(eq(rndProfile), eq("rt-rnd"), any())).thenReturn(
                new HermesRuntimeAdapter.RuntimeChatResult(
                        200, "已写入研发部专属隔离记忆", "gpt-4o", 50, 20, 42L, false, null
                )
        );

        WorkspaceChatService.WorkspaceChatResponse resp = chatService.chat(
                rndMember,
                new WorkspaceChatService.WorkspaceChatRequest(null, null, "gpt-4o", "记住项目代号 Project-Apollo")
        );
        assertThat(resp.profileCode()).isEqualTo("rnd-core");
        assertThat(resp.deptId()).isEqualTo("rnd");
        assertThat(resp.reply()).contains("研发部专属隔离记忆");
    }
}
