package io.github.joeyzhou.hermes.guard;

import io.github.joeyzhou.hermes.config.HermesProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 预留公开 HuggingFace 模型 joey-zhou/shield-onnx-bi 挂载实现。
 * 始终剥离隐藏 Unicode Tag 走私字符；开启 BLOCK 模式但权重缺失时按 Fail-Closed 拒绝放行。
 */
@Component
public class ShieldOnnxPromptGuard implements OnnxPromptGuard {

    private static final String MODEL_LICENSE = "Apache-2.0";

    private final HermesProperties properties;

    public ShieldOnnxPromptGuard(HermesProperties properties) {
        this.properties = properties;
    }

    @Override
    public GuardDecision inspect(String inputText, Map<String, Object> metadata) {
        long startNs = System.nanoTime();
        String safeInput = inputText == null ? "" : inputText;
        String stripped = stripHiddenUnicodeTags(safeInput);
        boolean hadHiddenTags = !stripped.equals(safeInput);

        ShieldModelStatus status = modelStatus();
        long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;

        if (status.enabled() && !status.readyForInference()) {
            // 启用 ONNX 护栏但权重未就绪时，BLOCK 模式强制 Fail-Closed，AUDIT_ONLY 模式放行并打标。
            if (status.mode() == GuardMode.BLOCK) {
                return new GuardDecision(
                        GuardVerdict.BLOCK,
                        1.0,
                        "Shield-ONNX 权重未挂载就绪（" + status.repoId() + "），Fail-Closed 已拦截",
                        "shield-onnx-mount-check",
                        latencyMs,
                        stripped
                );
            }
            return new GuardDecision(
                    GuardVerdict.AUDIT_FLAGGED,
                    0.0,
                    "Shield-ONNX 处于灰度审计模式，待挂载 " + status.repoId() + " 权重文件",
                    "shield-onnx-mount-check",
                    latencyMs,
                    stripped
            );
        }

        if (hadHiddenTags) {
            GuardVerdict verdict = status.mode() == GuardMode.BLOCK ? GuardVerdict.BLOCK : GuardVerdict.AUDIT_FLAGGED;
            return new GuardDecision(
                    verdict,
                    0.90,
                    "检测到隐藏 Unicode Tag 字符并已剥离",
                    "unicode-tag-sanitizer",
                    latencyMs,
                    stripped
            );
        }

        return new GuardDecision(
                GuardVerdict.ALLOW,
                0.0,
                status.readyForInference() ? "Shield-ONNX 挂载就绪" : "预检通过（ONNX 未启用）",
                "shield-onnx-spi",
                latencyMs,
                stripped
        );
    }

    @Override
    public ShieldModelStatus modelStatus() {
        HermesProperties.Guard cfg = properties.getGuard();
        String repoId = cfg.getModelRepo() == null || cfg.getModelRepo().isBlank()
                ? "joey-zhou/shield-onnx-bi" : cfg.getModelRepo().trim();
        Path mountDir = Path.of(cfg.getModelDir()).toAbsolutePath().normalize();
        Path modelPath = mountDir.resolve(cfg.getModelFile()).normalize();
        Path tokenizerPath = mountDir.resolve(cfg.getTokenizerFile()).normalize();

        boolean modelPresent = modelPath.startsWith(mountDir) && Files.isRegularFile(modelPath);
        boolean tokenizerPresent = tokenizerPath.startsWith(mountDir) && Files.isRegularFile(tokenizerPath);
        GuardMode mode = parseMode(cfg.getMode());

        return new ShieldModelStatus(
                repoId,
                "https://huggingface.co/" + repoId,
                MODEL_LICENSE,
                mountDir.toString(),
                cfg.getModelFile(),
                cfg.getTokenizerFile(),
                modelPresent,
                tokenizerPresent,
                cfg.isOnnxEnabled(),
                mode,
                modelPresent && tokenizerPresent,
                cfg.getBlockThreshold(),
                cfg.getApprovalThreshold()
        );
    }

    public static String stripHiddenUnicodeTags(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (cp < 0xE0000 || cp > 0xE007F) {
                sb.appendCodePoint(cp);
            }
            i += charCount;
        }
        return sb.toString();
    }

    private static GuardMode parseMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return GuardMode.AUDIT_ONLY;
        }
        try {
            return GuardMode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return GuardMode.AUDIT_ONLY;
        }
    }
}
