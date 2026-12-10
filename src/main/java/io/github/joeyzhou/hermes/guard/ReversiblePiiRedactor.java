package io.github.joeyzhou.hermes.guard;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 请求级可逆 PII 脱敏器：外发前将手机号、邮箱、身份证号、银行卡号与密钥替换为占位符，收到回复后原样还原。
 */
@Component
public class ReversiblePiiRedactor {

    private static final List<PiiPattern> PATTERNS = List.of(
            new PiiPattern("SECRET", Pattern.compile("\\b(?:sk-[A-Za-z0-9_-]{16,}|ghp_[A-Za-z0-9]{20,}|AKIA[0-9A-Z]{16})\\b")),
            new PiiPattern("EMAIL", Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b")),
            new PiiPattern("IDCARD", Pattern.compile("(?<!\\d)[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[0-9Xx](?!\\d)")),
            new PiiPattern("BANK", Pattern.compile("(?<!\\d)(?:62|4[0-9]|5[1-5])\\d{14,17}(?!\\d)")),
            new PiiPattern("PHONE", Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)"))
    );

    public RedactionSession redact(String input) {
        if (input == null || input.isEmpty()) {
            return new RedactionSession("", Map.of(), 0);
        }
        Map<String, String> originalToToken = new LinkedHashMap<>();
        Map<String, String> tokenToOriginal = new LinkedHashMap<>();
        Map<String, Integer> counters = new LinkedHashMap<>();
        String current = input;

        for (PiiPattern pii : PATTERNS) {
            Matcher matcher = pii.pattern().matcher(current);
            StringBuilder sb = new StringBuilder();
            while (matcher.find()) {
                String matched = matcher.group();
                String token = originalToToken.computeIfAbsent(matched, k -> {
                    int idx = counters.merge(pii.type(), 1, Integer::sum);
                    String placeholder = "[PII_" + pii.type() + "_" + idx + "]";
                    tokenToOriginal.put(placeholder, k);
                    return placeholder;
                });
                matcher.appendReplacement(sb, Matcher.quoteReplacement(token));
            }
            matcher.appendTail(sb);
            current = sb.toString();
        }
        return new RedactionSession(current, Map.copyOf(tokenToOriginal), tokenToOriginal.size());
    }

    private record PiiPattern(String type, Pattern pattern) {
    }

    public record RedactionSession(
            String maskedText,
            Map<String, String> tokenToOriginal,
            int redactedCount
    ) {
        public String restore(String responseText) {
            if (responseText == null || responseText.isEmpty() || tokenToOriginal.isEmpty()) {
                return responseText == null ? "" : responseText;
            }
            String restored = responseText;
            for (Map.Entry<String, String> entry : tokenToOriginal.entrySet()) {
                restored = restored.replace(entry.getKey(), entry.getValue());
            }
            return restored;
        }
    }
}
