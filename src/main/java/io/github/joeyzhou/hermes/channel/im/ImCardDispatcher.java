package io.github.joeyzhou.hermes.channel.im;

import io.github.joeyzhou.hermes.approval.ImApprovalCardSender;
import io.github.joeyzhou.hermes.approval.entity.HmsApprovalTicket;
import io.github.joeyzhou.hermes.config.HermesProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 飞书 / 企业微信交互式审批卡片推送器，基于 JDK 25 虚拟线程异步派发。
 */
@Component
public class ImCardDispatcher implements ImApprovalCardSender {

    private static final Logger log = LoggerFactory.getLogger(ImCardDispatcher.class);

    private final HermesProperties properties;
    private final ObjectMapper objectMapper;
    private final AsyncTaskExecutor virtualThreadExecutor;
    private final HttpClient httpClient;

    public ImCardDispatcher(
            HermesProperties properties,
            ObjectMapper objectMapper,
            @Qualifier("virtualThreadExecutor") AsyncTaskExecutor virtualThreadExecutor
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.virtualThreadExecutor = virtualThreadExecutor;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }

    @Override
    public void notifyApprovalRequested(HmsApprovalTicket ticket, String profileCode, String deptName) {
        HermesProperties.Im im = properties.getIm();
        if (im.getFeishuWebhookUrl() != null && !im.getFeishuWebhookUrl().isBlank()) {
            Map<String, Object> feishuCard = buildFeishuApprovalCard(ticket, profileCode, deptName);
            postJsonAsync("feishu", im.getFeishuWebhookUrl(), feishuCard);
        }
        if (im.getWecomWebhookUrl() != null && !im.getWecomWebhookUrl().isBlank()) {
            Map<String, Object> wecomCard = buildWeComApprovalCard(ticket, profileCode, deptName);
            postJsonAsync("wecom", im.getWecomWebhookUrl(), wecomCard);
        }
    }

    public Map<String, Object> buildFeishuApprovalCard(
            HmsApprovalTicket ticket,
            String profileCode,
            String deptName
    ) {
        String consoleUrl = stripSlash(properties.getIm().getControlPlanePublicUrl()) + "/approvals";
        String taskCtx = extractJsonField(ticket.getArgsJson(), "taskContext");
        String cmdText = extractJsonField(ticket.getArgsJson(), "message");
        int timeoutMin = Math.max(1, properties.getGuard().getApprovalTimeoutMinutes());
        String detailMd = "**审批单号**: `" + ticket.getTicketId() + "`\n"
                + "**目标实例**: " + deptName + " (`" + profileCode + "`)\n"
                + "**风险原因**: " + ticket.getRiskReason() + "\n"
                + (taskCtx.isBlank() ? "" : "**任务背景**: " + truncate(taskCtx, 180) + "\n")
                + "**拟执行内容**: `" + truncate(cmdText.isBlank() ? ticket.getArgsJson() : cmdText, 240) + "`\n"
                + "**有效时间**: " + timeoutMin + " 分钟内未处理将自动取消";

        Map<String, Object> approveBtn = Map.of(
                "tag", "button",
                "text", Map.of("tag", "plain_text", "content", "批准放行"),
                "type", "primary",
                "value", Map.of("ticket_id", ticket.getTicketId(), "decision", "approve")
        );
        Map<String, Object> rejectBtn = Map.of(
                "tag", "button",
                "text", Map.of("tag", "plain_text", "content", "驳回中止"),
                "type", "danger",
                "value", Map.of("ticket_id", ticket.getTicketId(), "decision", "reject")
        );
        Map<String, Object> viewBtn = Map.of(
                "tag", "button",
                "text", Map.of("tag", "plain_text", "content", "打开控制台"),
                "type", "default",
                "url", consoleUrl
        );

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("config", Map.of("wide_screen_mode", true));
        card.put("header", Map.of(
                "template", "red",
                "title", Map.of("tag", "plain_text", "content", "高危操作审批 · " + profileCode)
        ));
        card.put("elements", List.of(
                Map.of("tag", "markdown", "content", detailMd),
                Map.of("tag", "action", "actions", List.of(approveBtn, rejectBtn, viewBtn))
        ));

        return Map.of("msg_type", "interactive", "card", card);
    }

    public Map<String, Object> buildWeComApprovalCard(
            HmsApprovalTicket ticket,
            String profileCode,
            String deptName
    ) {
        String consoleUrl = stripSlash(properties.getIm().getControlPlanePublicUrl()) + "/approvals";
        Map<String, Object> templateCard = new LinkedHashMap<>();
        templateCard.put("card_type", "text_notice");
        templateCard.put("main_title", Map.of(
                "title", "高危操作待审批",
                "desc", deptName + " · " + profileCode
        ));
        templateCard.put("sub_title_text", ticket.getRiskReason());
        String taskCtx = extractJsonField(ticket.getArgsJson(), "taskContext");
        String cmdText = extractJsonField(ticket.getArgsJson(), "message");
        int timeoutMin = Math.max(1, properties.getGuard().getApprovalTimeoutMinutes());
        List<Map<String, String>> items = taskCtx.isBlank()
                ? List.of(
                        Map.of("keyname", "审批单号", "value", ticket.getTicketId()),
                        Map.of("keyname", "拟执行内容", "value", truncate(cmdText.isBlank() ? ticket.getArgsJson() : cmdText, 120)),
                        Map.of("keyname", "有效时间", "value", timeoutMin + " 分钟内自动超时")
                )
                : List.of(
                        Map.of("keyname", "审批单号", "value", ticket.getTicketId()),
                        Map.of("keyname", "任务背景", "value", truncate(taskCtx, 120)),
                        Map.of("keyname", "拟执行内容", "value", truncate(cmdText.isBlank() ? ticket.getArgsJson() : cmdText, 120)),
                        Map.of("keyname", "有效时间", "value", timeoutMin + " 分钟内自动超时")
                );
        templateCard.put("horizontal_content_list", items);
        templateCard.put("jump_list", List.of(
                Map.of("type", 1, "url", consoleUrl, "title", "前往控制台审批")
        ));
        templateCard.put("card_action", Map.of("type", 1, "url", consoleUrl));

        return Map.of("msgtype", "template_card", "template_card", templateCard);
    }

    private void postJsonAsync(String channel, String webhookUrl, Map<String, Object> payload) {
        Runnable task = () -> {
            try {
                String json = objectMapper.writeValueAsString(payload);
                HttpRequest req = HttpRequest.newBuilder(URI.create(webhookUrl))
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    log.warn("IM approval card push failed channel={} status={}", channel, resp.statusCode());
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (Exception ex) {
                log.warn("IM approval card push error channel={}", channel, ex);
            }
        };
        if (virtualThreadExecutor != null) {
            virtualThreadExecutor.execute(task);
        } else {
            task.run();
        }
    }

    private String extractJsonField(String rawJson, String field) {
        if (rawJson == null || rawJson.isBlank()) {
            return "";
        }
        try {
            return objectMapper.readTree(rawJson).path(field).asString("");
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String stripSlash(String url) {
        if (url == null || url.isBlank()) {
            return "http://127.0.0.1:8080";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s == null ? "" : s;
        }
        return s.substring(0, max) + "...";
    }
}
