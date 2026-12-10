package io.github.joeyzhou.hermes.channel.im;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.approval.ApprovalService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.auth.entity.HmsUser;
import io.github.joeyzhou.hermes.auth.mapper.HmsUserMapper;
import io.github.joeyzhou.hermes.channel.WorkspaceChatService;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.config.HermesProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 飞书与企业微信双向事件桥接：负责签名校验、成员身份映射至专属隔离 Profile 及审批卡片回调恢复执行。
 */
@Service
public class ImChannelService {

    private final HermesProperties properties;
    private final HmsUserMapper userMapper;
    private final WorkspaceChatService workspaceChatService;
    private final ApprovalService approvalService;
    private final ObjectMapper objectMapper;

    public ImChannelService(
            HermesProperties properties,
            HmsUserMapper userMapper,
            WorkspaceChatService workspaceChatService,
            ApprovalService approvalService,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.userMapper = userMapper;
        this.workspaceChatService = workspaceChatService;
        this.approvalService = approvalService;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> handleFeishuEvent(String rawBody) {
        JsonNode root = objectMapper.readTree(rawBody);
        String expectedToken = properties.getIm().getFeishuVerificationToken();
        if (expectedToken != null && !expectedToken.isBlank()) {
            String incoming = root.path("token").asString(root.path("header").path("token").asString(""));
            if (!expectedToken.equals(incoming)) {
                throw ApiException.unauthorized("飞书事件校验 Token 不匹配");
            }
        }
        if ("url_verification".equals(root.path("type").asString(""))) {
            return Map.of("challenge", root.path("challenge").asString(""));
        }

        JsonNode event = root.path("event");
        String senderId = event.path("sender").path("sender_id").path("user_id")
                .asString(event.path("sender").path("sender_id").path("open_id").asString(""));
        String rawContent = event.path("message").path("content").asString("");
        String messageText = extractFeishuText(rawContent);
        if (messageText.isBlank()) {
            return Map.of("ok", true, "ignored", true);
        }

        UserContext user = resolveEmployeeContext(senderId);
        WorkspaceChatService.WorkspaceChatResponse resp = workspaceChatService.chat(
                user, new WorkspaceChatService.WorkspaceChatRequest(user.profileId(), null, null, messageText)
        );
        return buildImChatResponse("feishu", user, resp);
    }

    public Map<String, Object> handleFeishuCardAction(String rawBody) {
        JsonNode root = objectMapper.readTree(rawBody);
        String expectedToken = properties.getIm().getFeishuVerificationToken();
        if (expectedToken != null && !expectedToken.isBlank()) {
            String incoming = root.path("token").asString("");
            if (!expectedToken.equals(incoming)) {
                throw ApiException.unauthorized("飞书卡片回调 Token 校验失败");
            }
        }
        if ("url_verification".equals(root.path("type").asString(""))) {
            return Map.of("challenge", root.path("challenge").asString(""));
        }

        JsonNode val = root.path("action").path("value");
        String ticketId = val.path("ticket_id").asString("");
        String decision = val.path("decision").asString("");
        String reviewer = root.path("operator").path("open_id")
                .asString(root.path("open_id").asString("feishu-reviewer"));
        if (ticketId.isBlank() || decision.isBlank()) {
            throw ApiException.badRequest("INVALID_CARD_ACTION", "缺少 ticket_id 或 decision");
        }
        boolean approved = "approve".equalsIgnoreCase(decision);
        ApprovalService.ReviewOutcome outcome = approvalService.reviewByImAction(
                "feishu", reviewer, ticketId, approved, approved ? "飞书卡片批准" : "飞书卡片驳回"
        );

        Map<String, Object> toast = Map.of(
                "type", approved ? "success" : "info",
                "content", approved ? "已批准并恢复执行" : "已驳回操作"
        );
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("toast", toast);
        result.put("ticketId", outcome.ticket().getTicketId());
        result.put("status", outcome.ticket().getStatus());
        if (outcome.resumedReply() != null) {
            result.put("resumedReply", outcome.resumedReply());
        }
        return result;
    }

    public Map<String, Object> handleWeComEvent(
            String signature,
            String timestamp,
            String nonce,
            String rawBody
    ) {
        String token = properties.getIm().getWecomCallbackToken();
        if (token != null && !token.isBlank()) {
            if (!verifyWeComSignature(token, timestamp, nonce, rawBody, signature)) {
                throw ApiException.unauthorized("企业微信回调签名校验失败");
            }
        }
        JsonNode root = objectMapper.readTree(rawBody);
        String eventKey = root.path("event_key").asString("");
        String fromUser = root.path("from_user").asString(root.path("FromUserName").asString(""));

        if (eventKey.startsWith("approve:") || eventKey.startsWith("reject:")) {
            boolean approved = eventKey.startsWith("approve:");
            String ticketId = eventKey.substring(eventKey.indexOf(':') + 1).trim();
            ApprovalService.ReviewOutcome outcome = approvalService.reviewByImAction(
                    "wecom", fromUser.isBlank() ? "wecom-reviewer" : fromUser,
                    ticketId, approved, approved ? "企业微信批准" : "企业微信驳回"
            );
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("ok", true);
            res.put("ticketId", outcome.ticket().getTicketId());
            res.put("status", outcome.ticket().getStatus());
            if (outcome.resumedReply() != null) {
                res.put("resumedReply", outcome.resumedReply());
            }
            return res;
        }

        String text = root.path("content").asString(root.path("Content").asString("")).trim();
        if (text.isBlank()) {
            return Map.of("ok", true, "ignored", true);
        }
        UserContext user = resolveEmployeeContext(fromUser);
        WorkspaceChatService.WorkspaceChatResponse resp = workspaceChatService.chat(
                user, new WorkspaceChatService.WorkspaceChatRequest(user.profileId(), null, null, text)
        );
        return buildImChatResponse("wecom", user, resp);
    }

    public ImIntegrationStatus status() {
        HermesProperties.Im im = properties.getIm();
        boolean feishuConfigured = !isBlank(im.getFeishuAppId()) || !isBlank(im.getFeishuWebhookUrl());
        boolean wecomConfigured = !isBlank(im.getWecomCorpId()) || !isBlank(im.getWecomWebhookUrl());
        return new ImIntegrationStatus(feishuConfigured, wecomConfigured);
    }

    /**
     * 企业微信标准 SHA-1 回调签名算法：对 token、timestamp、nonce、payload 按字典序拼接后做 SHA-1。
     */
    public static boolean verifyWeComSignature(
            String token,
            String timestamp,
            String nonce,
            String payload,
            String expectedSignature
    ) {
        if (isBlank(expectedSignature)) {
            return false;
        }
        String computed = computeWeComSignature(token, timestamp, nonce, payload);
        return MessageDigest.isEqual(
                computed.getBytes(StandardCharsets.UTF_8),
                expectedSignature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8)
        );
    }

    public static String computeWeComSignature(String token, String timestamp, String nonce, String payload) {
        String[] parts = new String[]{
                token == null ? "" : token,
                timestamp == null ? "" : timestamp,
                nonce == null ? "" : nonce,
                payload == null ? "" : payload
        };
        Arrays.sort(parts);
        String joined = String.join("", parts);
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(sha1.digest(joined.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-1 unavailable", ex);
        }
    }

    private UserContext resolveEmployeeContext(String externalUserId) {
        if (isBlank(externalUserId)) {
            throw ApiException.unauthorized("IM 事件缺少企业成员身份标识");
        }
        HmsUser user = userMapper.selectOne(new LambdaQueryWrapper<HmsUser>()
                .eq(HmsUser::getUsername, externalUserId.trim())
                .or()
                .eq(HmsUser::getUserId, externalUserId.trim())
                .last("LIMIT 1"));
        if (user == null || !"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw ApiException.forbidden("未匹配到已授权的企业成员: " + externalUserId);
        }
        return new UserContext(
                user.getUserId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getTenantId(),
                user.getDeptId(),
                user.getProfileId(),
                Role.valueOf(user.getRole())
        );
    }

    private String extractFeishuText(String rawContent) {
        if (isBlank(rawContent)) {
            return "";
        }
        String trimmed = rawContent.trim();
        if (trimmed.startsWith("{")) {
            try {
                JsonNode node = objectMapper.readTree(trimmed);
                return node.path("text").asString("").trim();
            } catch (Exception ignored) {
                return trimmed;
            }
        }
        return trimmed;
    }

    private Map<String, Object> buildImChatResponse(
            String channel,
            UserContext user,
            WorkspaceChatService.WorkspaceChatResponse resp
    ) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", channel);
        out.put("userId", user.userId());
        out.put("deptId", resp.deptId());
        out.put("profileCode", resp.profileCode());
        out.put("status", resp.status());
        out.put("reply", resp.reply());
        if (resp.approvalTicketId() != null) {
            out.put("approvalTicketId", resp.approvalTicketId());
            out.put("riskReason", resp.riskReason());
        }
        return out;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    public record ImIntegrationStatus(boolean feishuEnabled, boolean wecomEnabled) {
    }
}
