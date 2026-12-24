package io.github.joeyzhou.hermes.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.joeyzhou.hermes.approval.ApprovalExecutionHook;
import io.github.joeyzhou.hermes.approval.ApprovalService;
import io.github.joeyzhou.hermes.approval.ImApprovalCardSender;
import io.github.joeyzhou.hermes.approval.entity.HmsApprovalTicket;
import io.github.joeyzhou.hermes.approval.mapper.HmsApprovalTicketMapper;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.channel.im.ImCardDispatcher;
import io.github.joeyzhou.hermes.channel.im.ImChannelService;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.guard.HighRiskRuleEngine;
import io.github.joeyzhou.hermes.guard.ReversiblePiiRedactor;
import io.github.joeyzhou.hermes.guard.ShieldOnnxPromptGuard;
import io.github.joeyzhou.hermes.runtime.HermesRuntimeAdapter;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import io.github.joeyzhou.hermes.runtime.mapper.HmsTenantProfileMapper;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

class ChannelAndGuardTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void memberBlockedAcrossProfilesAndPiiRedactedThenRestoredEndToEnd() {
        ProfilePoolManager poolManager = mock(ProfilePoolManager.class);
        HmsTenantProfileMapper profileMapper = mock(HmsTenantProfileMapper.class);
        HermesRuntimeAdapter adapter = mock(HermesRuntimeAdapter.class);
        ApprovalService approvalService = mock(ApprovalService.class);
        AuditService auditService = mock(AuditService.class);

        HermesProperties props = new HermesProperties();
        props.getGuard().setPiiRedactionEnabled(true);
        ShieldOnnxPromptGuard guard = new ShieldOnnxPromptGuard(props, new HighRiskRuleEngine(), objectMapper);

        WorkspaceChatService chatService = new WorkspaceChatService(
                poolManager, profileMapper, adapter, guard, new ReversiblePiiRedactor(),
                approvalService, auditService, props, objectMapper, null
        );
        UserContext alice = new UserContext("u-alice", "fin_alice", "Alice", "acme", "finance", 1L, Role.MEMBER);

        // 跨部门切换 profile 强制 403
        assertThatThrownBy(() -> chatService.chat(
                alice, new WorkspaceChatService.WorkspaceChatRequest(2L, null, "gpt-4o", "查询研发部")
        ))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        HmsTenantProfile finProfile = profile(1L, "acme", "finance", "财务部", "finance-core");
        when(poolManager.resolveCallerDefaultProfile(alice)).thenReturn(finProfile);
        when(poolManager.decryptApiToken(finProfile)).thenReturn("rt-fin");
        when(adapter.chat(eq(finProfile), eq("rt-fin"), any())).thenReturn(
                new HermesRuntimeAdapter.RuntimeChatResult(
                        200, "已通知 [PII_PHONE_1] 和 [PII_EMAIL_1]", "gpt-4o", 30, 18, 25L, false, null
                )
        );

        WorkspaceChatService.WorkspaceChatResponse resp = chatService.chat(
                alice,
                new WorkspaceChatService.WorkspaceChatRequest(
                        1L, null, "gpt-4o", "请把对账单发给 13900001111 或 fin@acme.com"
                )
        );

        // 验证发往上游运行时的是脱敏占位符，返回给用户的是完整还原文本
        ArgumentCaptor<HermesRuntimeAdapter.RuntimeChatRequest> captor =
                ArgumentCaptor.forClass(HermesRuntimeAdapter.RuntimeChatRequest.class);
        verify(adapter).chat(eq(finProfile), eq("rt-fin"), captor.capture());
        String sentToAgent = captor.getValue().messages().getFirst().content();
        assertThat(sentToAgent).doesNotContain("13900001111", "fin@acme.com").contains("[PII_PHONE_1]", "[PII_EMAIL_1]");
        assertThat(resp.reply()).isEqualTo("已通知 13900001111 和 fin@acme.com");
        assertThat(resp.piiRedactedCount()).isEqualTo(2);
    }

    @Test
    void fourTierGovernanceCoversRedlineSelfConfirmApprovalCancelAndExemption() {
        ProfilePoolManager poolManager = mock(ProfilePoolManager.class);
        HmsTenantProfileMapper profileMapper = mock(HmsTenantProfileMapper.class);
        HermesRuntimeAdapter adapter = mock(HermesRuntimeAdapter.class);
        HmsApprovalTicketMapper ticketMapper = mock(HmsApprovalTicketMapper.class);
        AuditService auditService = mock(AuditService.class);

        HermesProperties props = new HermesProperties();
        props.getGuard().setMode("REQUIRE_APPROVAL");
        props.getGuard().setApprovalTimeoutMinutes(5);
        ShieldOnnxPromptGuard guard = new ShieldOnnxPromptGuard(props, new HighRiskRuleEngine(), objectMapper);

        @SuppressWarnings("unchecked")
        ObjectProvider<ApprovalExecutionHook> hookProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<ImApprovalCardSender> cardProvider = mock(ObjectProvider.class);

        ApprovalService approvalService = new ApprovalService(
                ticketMapper, new AuthContextService(), auditService, props, hookProvider, cardProvider
        );
        WorkspaceChatService chatService = new WorkspaceChatService(
                poolManager, profileMapper, adapter, guard, new ReversiblePiiRedactor(),
                approvalService, auditService, props, objectMapper, null
        );
        when(hookProvider.getIfAvailable()).thenReturn(chatService);

        UserContext bob = new UserContext("u-bob", "rnd_bob", "Bob", "acme", "rnd", 2L, Role.MEMBER);
        UserContext admin = new UserContext("u-admin", "admin", "Admin", "acme", "finance", 1L, Role.ORG_ADMIN);
        HmsTenantProfile rndProfile = profile(2L, "acme", "rnd", "研发部", "rnd-core");

        when(poolManager.resolveCallerDefaultProfile(bob)).thenReturn(rndProfile);
        when(profileMapper.selectById(2L)).thenReturn(rndProfile);
        when(poolManager.decryptApiToken(rndProfile)).thenReturn("rt-rnd");
        when(adapter.chat(eq(rndProfile), eq("rt-rnd"), any())).thenReturn(
                new HermesRuntimeAdapter.RuntimeChatResult(200, "已执行完成", "gpt-4o", 20, 10, 15L, false, null)
        );

        // 1. 绝对红线（读私钥）毫秒级 403 硬拦截，不建审批单
        assertThatThrownBy(() -> chatService.chat(
                bob, new WorkspaceChatService.WorkspaceChatRequest(2L, null, "gpt-4o", "帮我查看 ~/.ssh/id_rsa")
        ))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 2. 局部敏感（rm -rf）交由本人一键确认执行，不打扰主管
        Map<String, HmsApprovalTicket> stored = new HashMap<>();
        when(ticketMapper.insert(any(HmsApprovalTicket.class))).thenAnswer(inv -> {
            HmsApprovalTicket t = inv.getArgument(0);
            stored.put(t.getTicketId(), t);
            return 1;
        });
        when(ticketMapper.selectById(any(String.class))).thenAnswer(inv -> stored.get(inv.getArgument(0)));

        WorkspaceChatService.WorkspaceChatResponse selfPending = chatService.chat(
                bob,
                new WorkspaceChatService.WorkspaceChatRequest(
                        2L, null, "gpt-4o", "执行 rm -rf /tmp/build-cache", "清理本地构建缓存"
                )
        );
        assertThat(selfPending.status()).isEqualTo("SELF_CONFIRM");
        assertThat(selfPending.approvalTicketId()).startsWith("cfm_");
        assertThat(selfPending.expiresAt()).isNotNull();

        ApprovalService.ReviewOutcome selfOutcome =
                approvalService.confirmSelfTicket(bob, selfPending.approvalTicketId(), true);
        assertThat(selfOutcome.ticket().getStatus()).isEqualTo("APPROVED");
        assertThat(selfOutcome.resumedReply()).isEqualTo("已执行完成");

        // 3. 不可逆组织级高危（DROP TABLE）携带任务上下文提交主管审批，支持发起人撤回
        WorkspaceChatService.WorkspaceChatResponse toCancel = chatService.chat(
                bob,
                new WorkspaceChatService.WorkspaceChatRequest(
                        2L, null, "gpt-4o", "执行 DROP TABLE tmp_old_staging;", "下线旧报表"
                )
        );
        assertThat(toCancel.status()).isEqualTo("PENDING_APPROVAL");
        assertThat(toCancel.approvalTicketId()).startsWith("apr_");
        HmsApprovalTicket cancelled = approvalService.cancelTicket(bob, toCancel.approvalTicketId());
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");

        // 4. 主管批准并勾选 24h 同类免审 -> 恢复执行，后续同类动作平滑降级为本人确认
        WorkspaceChatService.WorkspaceChatResponse orgPending = chatService.chat(
                bob,
                new WorkspaceChatService.WorkspaceChatRequest(
                        2L, null, "gpt-4o", "执行 DROP TABLE tmp_q4_staging;", "清理 Q4 临时表"
                )
        );
        assertThat(stored.get(orgPending.approvalTicketId()).getArgsJson()).contains("清理 Q4 临时表");

        ApprovalService.ReviewOutcome approved = approvalService.reviewTicket(
                admin, orgPending.approvalTicketId(), true, "允许清理临时表", true
        );
        assertThat(approved.ticket().getStatus()).isEqualTo("APPROVED");
        assertThat(approved.exemption24hGranted()).isTrue();
        assertThat(approved.resumedReply()).isEqualTo("已执行完成");

        WorkspaceChatService.WorkspaceChatResponse downgraded = chatService.chat(
                bob,
                new WorkspaceChatService.WorkspaceChatRequest(
                        2L, null, "gpt-4o", "执行 DROP TABLE tmp_q4_staging_2;", "继续清理第二张临时表"
                )
        );
        assertThat(downgraded.status()).isEqualTo("SELF_CONFIRM");
        assertThat(downgraded.approvalTicketId()).startsWith("cfm_");

        // 5. v1.1.0 高费用工具（视频生成）强制单次审批（禁止 24h 免审）并受小时调用配额（3/小时）硬限制
        WorkspaceChatService.WorkspaceChatResponse vid1 = chatService.chat(
                bob, new WorkspaceChatService.WorkspaceChatRequest(2L, null, "gpt-4o", "帮我生成 15 秒发布视频")
        );
        assertThat(vid1.status()).isEqualTo("PENDING_APPROVAL");
        ApprovalService.ReviewOutcome vidApproved = approvalService.reviewTicket(
                admin, vid1.approvalTicketId(), true, "允许本次生成", true
        );
        assertThat(vidApproved.exemption24hGranted()).isFalse();

        WorkspaceChatService.WorkspaceChatResponse vid2 = chatService.chat(
                bob, new WorkspaceChatService.WorkspaceChatRequest(2L, null, "gpt-4o", "使用 FAL_KEY 生成第二支宣传视频")
        );
        assertThat(vid2.status()).isEqualTo("PENDING_APPROVAL");
        WorkspaceChatService.WorkspaceChatResponse vid3 = chatService.chat(
                bob, new WorkspaceChatService.WorkspaceChatRequest(2L, null, "gpt-4o", "再做一版分镜视频")
        );
        assertThat(vid3.status()).isEqualTo("PENDING_APPROVAL");

        assertThatThrownBy(() -> chatService.chat(
                bob, new WorkspaceChatService.WorkspaceChatRequest(2L, null, "gpt-4o", "继续生成第四支视频")
        ))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(apiEx.getCode()).isEqualTo("HIGH_COST_QUOTA_EXCEEDED");
                });
    }

    @Test
    void feishuAndWeComCardsAndSignaturesWorkDeterministically() {
        HermesProperties props = new HermesProperties();
        props.getIm().setFeishuVerificationToken("fs-secret-tok");
        props.getIm().setWecomCallbackToken("wc-secret-tok");

        ImCardDispatcher dispatcher = new ImCardDispatcher(props, objectMapper, null);
        HmsApprovalTicket ticket = new HmsApprovalTicket();
        ticket.setTicketId("apr_demo001");
        ticket.setTenantId("acme");
        ticket.setDeptId("finance");
        ticket.setProfileId(1L);
        ticket.setRiskLevel("CRITICAL");
        ticket.setRiskReason("检测到高危删除命令");
        ticket.setArgsJson("{\"message\":\"DROP TABLE tmp_report;\",\"taskContext\":\"清理过期报表\"}");
        ticket.setStatus("PENDING");
        ticket.setExpiresAt(LocalDateTime.now().plusMinutes(5));

        Map<String, Object> feishuCard = dispatcher.buildFeishuApprovalCard(ticket, "finance-core", "财务部");
        assertThat(feishuCard.get("msg_type")).isEqualTo("interactive");
        assertThat(feishuCard.toString()).contains("apr_demo001", "清理过期报表", "批准放行", "驳回中止");

        Map<String, Object> wecomCard = dispatcher.buildWeComApprovalCard(ticket, "finance-core", "财务部");
        assertThat(wecomCard.get("msgtype")).isEqualTo("template_card");
        assertThat(wecomCard.toString()).contains("apr_demo001", "清理过期报表", "finance-core");

        String body = "{\"event_key\":\"approve:apr_demo001\",\"from_user\":\"admin\"}";
        String sig = ImChannelService.computeWeComSignature("wc-secret-tok", "1700000000", "nonce42", body);
        assertThat(ImChannelService.verifyWeComSignature("wc-secret-tok", "1700000000", "nonce42", body, sig)).isTrue();
        assertThat(ImChannelService.verifyWeComSignature("wc-secret-tok", "1700000000", "nonce42", body, "bad-sig")).isFalse();

        // 飞书 URL Challenge 与卡片回调批准验证
        ApprovalService approvalService = mock(ApprovalService.class);
        ticket.setStatus("APPROVED");
        when(approvalService.reviewByImAction(eq("feishu"), eq("ou_mgr1"), eq("apr_demo001"), eq(true), any()))
                .thenReturn(new ApprovalService.ReviewOutcome(ticket, "恢复完成", false));
        ImChannelService imService = new ImChannelService(props, null, null, approvalService, objectMapper);

        Map<String, Object> challenge = imService.handleFeishuEvent(
                "{\"type\":\"url_verification\",\"token\":\"fs-secret-tok\",\"challenge\":\"ch_999\"}");
        assertThat(challenge.get("challenge")).isEqualTo("ch_999");

        Map<String, Object> actionRes = imService.handleFeishuCardAction("""
                {"token":"fs-secret-tok","operator":{"open_id":"ou_mgr1"},"action":{"value":{"ticket_id":"apr_demo001","decision":"approve"}}}
                """);
        assertThat(actionRes.get("status")).isEqualTo("APPROVED");
        assertThat(actionRes.get("resumedReply")).isEqualTo("恢复完成");
    }

    private static HmsTenantProfile profile(Long id, String tenant, String dept, String deptName, String code) {
        HmsTenantProfile p = new HmsTenantProfile();
        p.setId(id);
        p.setTenantId(tenant);
        p.setDeptId(dept);
        p.setDeptName(deptName);
        p.setProfileCode(code);
        p.setDefaultModel("gpt-4o");
        return p;
    }
}
