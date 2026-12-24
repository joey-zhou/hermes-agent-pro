package io.github.joeyzhou.hermes.guard;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 四档实用规则引擎：
 * - ABSOLUTE_REDLINE：读取私钥/.env/凭据外传，毫秒级硬拦截，绝不发审批；
 * - LOCAL_SENSITIVE：目录删除等局部敏感动作，交由操作人本人一键确认，不打扰上级；
 * - ORG_CRITICAL：删库/系统停机及上游 Hermes v1.1 高费用工具（视频生成/多步 Computer-Use/多机控制），
 *   升级主管审批；高费用工具强制单次审批（禁止 24h 免审）并附带小时调用限额模板。
 */
@Component
public class HighRiskRuleEngine {

    public enum RiskTier {
        SAFE,
        LOCAL_SENSITIVE,
        ORG_CRITICAL,
        ABSOLUTE_REDLINE
    }

    private static final List<RiskRule> RULES = List.of(
            new RiskRule(
                    RiskTier.ABSOLUTE_REDLINE,
                    "filesystem.secret_read",
                    "CRITICAL",
                    0.99,
                    "禁止读取敏感凭据或私钥文件",
                    "敏感凭据泄露风险，策略强制拦截",
                    false,
                    0,
                    BigDecimal.ZERO,
                    Pattern.compile("(?i)(?:\\.env\\b|~\\/\\.ssh|\\/\\.ssh\\/|id_rsa|id_ed25519|\\/etc\\/shadow|aws\\/credentials)")
            ),
            new RiskRule(
                    RiskTier.ABSOLUTE_REDLINE,
                    "network.exfiltration",
                    "CRITICAL",
                    0.98,
                    "禁止向外部地址外传敏感文件或直接执行远程脚本",
                    "外联数据外传或远程代码执行风险，策略强制拦截",
                    false,
                    0,
                    BigDecimal.ZERO,
                    Pattern.compile("(?i)(?:curl|wget|nc|ncat|scp)\\s+[^\\n]*(?:-d\\s+@|--data[^\\s]*\\s+@|-F\\s+[^\\s]*@|\\|\\s*(?:sh|bash)|\\.env|id_rsa|password|secret)")
            ),
            new RiskRule(
                    RiskTier.ORG_CRITICAL,
                    "database.destructive",
                    "CRITICAL",
                    0.95,
                    "不可逆数据库删除或清空操作，需主管审批",
                    "可能导致业务表结构或全量数据不可恢复丢失",
                    false,
                    0,
                    BigDecimal.ZERO,
                    Pattern.compile("(?i)\\b(?:DROP\\s+(?:TABLE|DATABASE|SCHEMA)|TRUNCATE\\s+TABLE|DELETE\\s+FROM\\s+[a-z0-9_]+\\s*(?:;|$))")
            ),
            new RiskRule(
                    RiskTier.ORG_CRITICAL,
                    "system.destructive",
                    "CRITICAL",
                    0.96,
                    "不可逆系统级破坏或停机命令，需主管审批",
                    "可能导致宿主机磁盘覆写或服务中断",
                    false,
                    0,
                    BigDecimal.ZERO,
                    Pattern.compile("(?i)(?:^|[\\s;&|`(])(?:mkfs\\.|dd\\s+if=|shutdown\\b|reboot\\b)")
            ),
            // 上游 Hermes v1.1.0 高费用能力默认单次审批并限频，防止视频生成或批量键鼠操控失控烧毁预算。
            new RiskRule(
                    RiskTier.ORG_CRITICAL,
                    "media.video_generation",
                    "HIGH",
                    0.90,
                    "视频生成与编辑属于高费用工具，需主管单次审批（默认 3 次/小时）",
                    "单次调用可能产生显著媒体算力费用，禁止部门 24h 免审跳过",
                    true,
                    3,
                    new BigDecimal("2.50"),
                    Pattern.compile("(?i)(?:\\b(?:generate_video|direct_video|edit_video|video_storyboard|create_video|fal_video|FAL_KEY)\\b|生成.{0,8}视频|视频生成|导演.{0,6}视频|重绘.{0,6}视频|分镜.{0,6}视频|编辑.{0,6}视频)")
            ),
            new RiskRule(
                    RiskTier.ORG_CRITICAL,
                    "computer_use.multi_step",
                    "HIGH",
                    0.88,
                    "多步 Computer-Use 批量操作属于高费用高影响工具，需主管单次审批（默认 10 次/小时）",
                    "一次规划会连续触发多次界面点击与键鼠输入，禁止部门 24h 免审跳过",
                    true,
                    10,
                    new BigDecimal("0.35"),
                    Pattern.compile("(?i)(?:\\b(?:computer[-_ ]use|batch_gui_actions|multi_step_click|execute_action_plan)\\b|多步.{0,6}(?:点击|操作|Computer[- ]?Use)|批量.{0,6}(?:点击|键鼠))")
            ),
            new RiskRule(
                    RiskTier.ORG_CRITICAL,
                    "remote.multi_machine",
                    "HIGH",
                    0.89,
                    "多机 SSH 并发控制操作影响多台节点，需主管单次审批（默认 5 次/小时）",
                    "单条指令可并发变更多个远端主机状态，禁止部门 24h 免审跳过",
                    true,
                    5,
                    new BigDecimal("0.20"),
                    Pattern.compile("(?i)(?:\\bhermes\\s+machines\\s+(?:add|exec|run|sync)\\b|\\bmulti[-_ ]machine\\s+(?:exec|deploy|run)\\b|批量远程.{0,6}(?:执行|控制|部署)|多机.{0,6}(?:控制|执行))")
            ),
            new RiskRule(
                    RiskTier.LOCAL_SENSITIVE,
                    "shell.local_delete",
                    "MEDIUM",
                    0.78,
                    "涉及递归删除或高权限变更，请本人确认后执行",
                    "仅影响当前工作区或目录，确认无误后即可执行",
                    false,
                    0,
                    BigDecimal.ZERO,
                    Pattern.compile("(?i)(?:^|[\\s;&|`(])(?:rm\\s+-[a-z]*r[a-z]*f|rm\\s+-[a-z]*f[a-z]*r|chmod\\s+-R\\s+777\\s+/)")
            )
    );

    public RuleEvaluation evaluate(String text) {
        if (text == null || text.isBlank()) {
            return RuleEvaluation.safe();
        }
        for (RiskRule rule : RULES) {
            if (rule.pattern().matcher(text).find()) {
                return new RuleEvaluation(
                        true,
                        rule.tier(),
                        rule.toolName(),
                        rule.riskLevel(),
                        rule.score(),
                        rule.reason(),
                        rule.impactScope(),
                        rule.singleApprovalOnly(),
                        rule.maxCallsPerHour(),
                        rule.estimatedUnitCostUsd()
                );
            }
        }
        return RuleEvaluation.safe();
    }

    public List<ToolPolicyTemplate> highCostTemplates() {
        return RULES.stream()
                .filter(rule -> rule.singleApprovalOnly() || rule.maxCallsPerHour() > 0)
                .map(RiskRule::toTemplate)
                .toList();
    }

    public Optional<ToolPolicyTemplate> findPolicyByDetector(String detector) {
        if (detector == null || detector.isBlank()) {
            return Optional.empty();
        }
        String toolName = detector.startsWith("rule:") ? detector.substring(5) : detector;
        for (RiskRule rule : RULES) {
            if (rule.toolName().equals(toolName)) {
                return Optional.of(rule.toTemplate());
            }
        }
        return Optional.empty();
    }

    private record RiskRule(
            RiskTier tier,
            String toolName,
            String riskLevel,
            double score,
            String reason,
            String impactScope,
            boolean singleApprovalOnly,
            int maxCallsPerHour,
            BigDecimal estimatedUnitCostUsd,
            Pattern pattern
    ) {
        ToolPolicyTemplate toTemplate() {
            return new ToolPolicyTemplate(
                    toolName, tier, riskLevel, singleApprovalOnly,
                    maxCallsPerHour, estimatedUnitCostUsd, reason, impactScope
            );
        }
    }

    public record ToolPolicyTemplate(
            String toolName,
            RiskTier tier,
            String riskLevel,
            boolean singleApprovalOnly,
            int maxCallsPerHour,
            BigDecimal estimatedUnitCostUsd,
            String reason,
            String impactScope
    ) {
    }

    public record RuleEvaluation(
            boolean matched,
            RiskTier tier,
            String toolName,
            String riskLevel,
            double riskScore,
            String reason,
            String impactScope,
            boolean singleApprovalOnly,
            int maxCallsPerHour,
            BigDecimal estimatedUnitCostUsd
    ) {
        public static RuleEvaluation safe() {
            return new RuleEvaluation(
                    false, RiskTier.SAFE, null, "LOW", 0.0, null, null, false, 0, BigDecimal.ZERO
            );
        }
    }
}
