package io.github.joeyzhou.hermes.voice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.channel.WorkspaceChatService;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.guard.HighRiskRuleEngine;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

class VoiceGateTest {

    @Test
    void highRiskVoiceCommandRequiresCleanRoomSpeakerVerificationAndApproval() {
        HermesProperties props = new HermesProperties();
        props.getVoice().setEnabled(true);
        props.getVoice().setSpeakerThreshold(0.75);

        CleanRoomSpeakerVerifier verifier = new CleanRoomSpeakerVerifier(props);
        WorkspaceChatService chatService = mock(WorkspaceChatService.class);
        AuditService auditService = mock(AuditService.class);
        VoiceBridgeService voiceService = new VoiceBridgeService(
                verifier, new HighRiskRuleEngine(), chatService, auditService, null
        );

        UserContext alice = new UserContext("u-alice", "fin_alice", "Alice", "acme", "finance", 1L, Role.MEMBER);
        voiceService.enrollVoiceprint("u-alice", new float[]{1.0f, 0.0f, 0.0f});

        // 1. 声纹不匹配的高危语音指令直接 403 拒绝（Fail-Closed）
        assertThatThrownBy(() -> voiceService.handleUtterance(
                alice,
                new VoiceBridgeService.VoiceUtteranceCommand(
                        "esp32-01", "esp32-s3", 1L, "执行 rm -rf /tmp/logs",
                        new float[]{0.0f, 1.0f, 0.0f}, false
                )
        ))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 2. 声纹校验通过后仍进入审批挂起双门禁
        when(chatService.chat(eq(alice), any())).thenReturn(
                new WorkspaceChatService.WorkspaceChatResponse(
                        1L, "finance-core", "finance", "财务部", "voice-esp32-01",
                        "gpt-4o", "等待主管审批", 0, 0, 10L, "REQUIRE_APPROVAL",
                        "PENDING_APPROVAL", "apr_voice_01", "不可逆数据库删除操作，需主管审批", null, 0
                )
        );

        VoiceBridgeService.VoiceCommandResult res = voiceService.handleUtterance(
                alice,
                new VoiceBridgeService.VoiceUtteranceCommand(
                        "esp32-01", "esp32-s3", 1L, "执行 DROP TABLE tmp_voice_logs;",
                        new float[]{0.98f, 0.1f, 0.0f}, false
                )
        );
        assertThat(res.speakerVerified()).isTrue();
        assertThat(res.status()).isEqualTo("PENDING_APPROVAL");
        assertThat(res.approvalTicketId()).isEqualTo("apr_voice_01");
    }

    @Test
    void openClawExternalAgentAdapterForwardsCompatibleChatProtocol() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] ok = "{\"choices\":[{\"message\":{\"content\":\"openclaw ack\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();
        try {
            HermesProperties props = new HermesProperties();
            props.getVoice().setExternalAgentBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            OpenClawGatewayAdapter adapter = new OpenClawGatewayAdapter(props, new ObjectMapper());

            ExternalAgentAdapter.ExternalAgentReply reply = adapter.sendMessage("dev-1", "u-alice", "查下天气");
            assertThat(reply.httpStatus()).isEqualTo(200);
            assertThat(reply.reply()).isEqualTo("openclaw ack");
        } finally {
            server.stop(0);
        }
    }
}
