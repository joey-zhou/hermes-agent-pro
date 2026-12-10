package io.github.joeyzhou.hermes.guard;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 四档实用规则引擎：
 * - ABSOLUTE_REDLINE：读取私钥/.env/凭据外传，毫秒级硬拦截，绝不发审批；
 * - LOCAL_SENSITIVE：目录删除等局部敏感动作，交由操作人本人一键确认，不打扰上级；
 * - ORG_CRITICAL：删库/系统停机等不可逆组织级高危，升级主管审批并附上下文与短超时。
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
                    Pattern.compile("(?i)(?:\\.env\\b|~\\/\\.ssh|\\/\\.ssh\\/|id_rsa|id_ed25519|\\/etc\\/shadow|aws\\/credentials)")
            ),
            new RiskRule(
                    RiskTier.ABSOLUTE_REDLINE,
                    "network.exfiltration",
                    "CRITICAL",
                    0.98,
                    "禁止向外部地址外传敏感文件或直接执行远程脚本",
                    "外联数据外传或远程代码执行风险，策略强制拦截",
                    Pattern.compile("(?i)(?:curl|wget|nc|ncat|scp)\\s+[^\\n]*(?:-d\\s+@|--data[^\\s]*\\s+@|-F\\s+[^\\s]*@|\\|\\s*(?:sh|bash)|\\.env|id_rsa|password|secret)")
            ),
            new RiskRule(
                    RiskTier.ORG_CRITICAL,
                    "database.destructive",
                    "CRITICAL",
                    0.95,
                    "不可逆数据库删除或清空操作，需主管审批",
                    "可能导致业务表结构或全量数据不可恢复丢失",
                    Pattern.compile("(?i)\\b(?:DROP\\s+(?:TABLE|DATABASE|SCHEMA)|TRUNCATE\\s+TABLE|DELETE\\s+FROM\\s+[a-z0-9_]+\\s*(?:;|$))")
            ),
            new RiskRule(
                    RiskTier.ORG_CRITICAL,
                    "system.destructive",
                    "CRITICAL",
                    0.96,
                    "不可逆系统级破坏或停机命令，需主管审批",
                    "可能导致宿主机磁盘覆写或服务中断",
                    Pattern.compile("(?i)(?:^|[\\s;&|`(])(?:mkfs\\.|dd\\s+if=|shutdown\\b|reboot\\b)")
            ),
            new RiskRule(
                    RiskTier.LOCAL_SENSITIVE,
                    "shell.local_delete",
                    "MEDIUM",
                    0.78,
                    "涉及递归删除或高权限变更，请本人确认后执行",
                    "仅影响当前工作区或目录，确认无误后即可执行",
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
                        rule.impactScope()
                );
            }
        }
        return RuleEvaluation.safe();
    }

    private record RiskRule(
            RiskTier tier,
            String toolName,
            String riskLevel,
            double score,
            String reason,
            String impactScope,
            Pattern pattern
    ) {
    }

    public record RuleEvaluation(
            boolean matched,
            RiskTier tier,
            String toolName,
            String riskLevel,
            double riskScore,
            String reason,
            String impactScope
    ) {
        public static RuleEvaluation safe() {
            return new RuleEvaluation(false, RiskTier.SAFE, null, "LOW", 0.0, null, null);
        }
    }
}
