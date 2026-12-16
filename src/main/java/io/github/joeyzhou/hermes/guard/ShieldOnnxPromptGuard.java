package io.github.joeyzhou.hermes.guard;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import io.github.joeyzhou.hermes.config.HermesProperties;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 本地零显存 ONNX 安全护栏实现（默认对接 Apache-2.0 仓库 patronus-studio/wolf-defender-prompt-injection-edge）。
 * 按顺序执行隐藏 Unicode 剥离、高危规则前置拦截与可选进程内 ONNX INT8/INT4 风险评分；异常时按 Fail-Closed 兜底。
 */
@Component
public class ShieldOnnxPromptGuard implements OnnxPromptGuard {

    private static final Logger log = LoggerFactory.getLogger(ShieldOnnxPromptGuard.class);
    private static final String DEFAULT_MODEL_REPO = "patronus-studio/wolf-defender-prompt-injection-edge";
    private static final String MODEL_LICENSE = "Apache-2.0";
    private static final Pattern RISK_LABEL_PATTERN = Pattern.compile(
            "(INJECTION|JAILBREAK|UNSAFE|MALICIOUS|ATTACK|RISK|PROMPT_INJECTION|LABEL_1)",
            Pattern.CASE_INSENSITIVE
    );

    private final HermesProperties properties;
    private final HighRiskRuleEngine ruleEngine;
    private final ObjectMapper objectMapper;

    private volatile OrtSession ortSession;
    private volatile HuggingFaceJsonTokenizer tokenizer;
    private volatile int[] riskClassIndices = new int[]{1};
    private volatile String loadedModelKey;
    private final Object loadLock = new Object();

    @Autowired
    public ShieldOnnxPromptGuard(
            HermesProperties properties,
            HighRiskRuleEngine ruleEngine,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.ruleEngine = ruleEngine;
        this.objectMapper = objectMapper;
    }

    public ShieldOnnxPromptGuard(HermesProperties properties) {
        this(properties, new HighRiskRuleEngine(), new ObjectMapper());
    }

    @Override
    public GuardDecision inspect(String inputText, Map<String, Object> metadata) {
        long startNs = System.nanoTime();
        String safeInput = inputText == null ? "" : inputText;
        String stripped = stripHiddenUnicodeTags(safeInput);
        boolean hadHiddenTags = !stripped.equals(safeInput);

        ShieldModelStatus status = modelStatus();
        GuardMode mode = status.mode();

        // 1. 规则前置层按四档分级裁决：红线硬拦、局部敏感本人确认、不可逆高危主管审批。
        HighRiskRuleEngine.RuleEvaluation ruleEval = ruleEngine.evaluate(stripped);
        if (ruleEval.matched()) {
            GuardVerdict verdict = resolveRuleVerdict(ruleEval.tier(), mode);
            return new GuardDecision(
                    verdict,
                    ruleEval.riskScore(),
                    ruleEval.reason(),
                    "rule:" + ruleEval.toolName(),
                    elapsedMs(startNs),
                    stripped
            );
        }

        // 2. 隐藏 Unicode Tag 走私属于明确提示注入红线，非灰度模式下直接硬拦。
        if (hadHiddenTags) {
            GuardVerdict verdict = mode == GuardMode.AUDIT_ONLY ? GuardVerdict.AUDIT_FLAGGED : GuardVerdict.BLOCK;
            return new GuardDecision(
                    verdict,
                    0.95,
                    "检测到隐藏 Unicode Tag 注入字符，已拦截",
                    "unicode-tag-sanitizer",
                    elapsedMs(startNs),
                    stripped
            );
        }

        // 3. 本地 ONNX 推理层（开启时加载本地挂载权重，缺失或异常按 Fail-Closed 兜底）。
        if (status.enabled()) {
            if (!status.readyForInference() && properties.getGuard().isAutoDownload()) {
                tryAutoDownloadWeights(status);
                status = modelStatus();
            }
            if (!status.readyForInference()) {
                if (mode == GuardMode.BLOCK) {
                    return new GuardDecision(
                            GuardVerdict.BLOCK,
                            1.0,
                            "Shield-ONNX 权重未挂载就绪（" + status.repoId() + "），Fail-Closed 已拦截",
                            "shield-onnx-mount-check",
                            elapsedMs(startNs),
                            stripped
                    );
                }
                if (mode == GuardMode.REQUIRE_APPROVAL) {
                    return new GuardDecision(
                            GuardVerdict.REQUIRE_APPROVAL,
                            0.75,
                            "Shield-ONNX 权重未挂载就绪，按安全兜底挂起审批",
                            "shield-onnx-mount-check",
                            elapsedMs(startNs),
                            stripped
                    );
                }
                return new GuardDecision(
                        GuardVerdict.AUDIT_FLAGGED,
                        0.0,
                        "Shield-ONNX 权重待挂载（" + status.repoId() + "）",
                        "shield-onnx-mount-check",
                        elapsedMs(startNs),
                        stripped
                );
            }

            try {
                double riskScore = runOnnxInference(stripped);
                GuardVerdict verdict = decideByScore(riskScore, mode, status.blockThreshold(), status.approvalThreshold());
                String reason = verdict == GuardVerdict.ALLOW
                        ? "ONNX 护栏放行"
                        : String.format(Locale.ROOT, "Shield-ONNX 检测到提示注入风险（分值 %.2f）", riskScore);
                return new GuardDecision(verdict, riskScore, reason, "shield-onnx-int8", elapsedMs(startNs), stripped);
            } catch (Exception ex) {
                log.warn("Shield-ONNX inference error, applying Fail-Closed fallback", ex);
                GuardVerdict fallback = mode == GuardMode.AUDIT_ONLY ? GuardVerdict.AUDIT_FLAGGED : GuardVerdict.BLOCK;
                return new GuardDecision(
                        fallback,
                        1.0,
                        "ONNX 护栏推理异常，已按 Fail-Closed 拦截",
                        "shield-onnx-fail-closed",
                        elapsedMs(startNs),
                        stripped
                );
            }
        }

        return new GuardDecision(
                GuardVerdict.ALLOW,
                0.0,
                status.readyForInference() ? "Shield-ONNX 已就绪" : "预检通过",
                "shield-onnx-spi",
                elapsedMs(startNs),
                stripped
        );
    }

    @Override
    public ShieldModelStatus modelStatus() {
        HermesProperties.Guard cfg = properties.getGuard();
        String repoId = cfg.getModelRepo() == null || cfg.getModelRepo().isBlank()
                ? DEFAULT_MODEL_REPO : cfg.getModelRepo().trim();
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

    public ShieldModelStatus updatePolicy(GuardMode mode, Boolean onnxEnabled, Boolean piiRedactionEnabled) {
        HermesProperties.Guard cfg = properties.getGuard();
        if (mode != null) {
            cfg.setMode(mode.name());
        }
        if (onnxEnabled != null) {
            cfg.setOnnxEnabled(onnxEnabled);
        }
        if (piiRedactionEnabled != null) {
            cfg.setPiiRedactionEnabled(piiRedactionEnabled);
        }
        return modelStatus();
    }

    private double runOnnxInference(String text) throws OrtException, IOException {
        ensureSessionLoaded();
        HuggingFaceJsonTokenizer.EncodedInput enc = tokenizer.encode(text, properties.getGuard().getMaxSeqLength());
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        Set<String> expectedInputs = ortSession.getInputNames();
        Map<String, OnnxTensor> tensors = new HashMap<>();
        try {
            if (expectedInputs.contains("input_ids")) {
                tensors.put("input_ids", OnnxTensor.createTensor(env, new long[][]{enc.inputIds()}));
            }
            if (expectedInputs.contains("attention_mask")) {
                tensors.put("attention_mask", OnnxTensor.createTensor(env, new long[][]{enc.attentionMask()}));
            }
            if (expectedInputs.contains("token_type_ids")) {
                tensors.put("token_type_ids", OnnxTensor.createTensor(env, new long[][]{enc.tokenTypeIds()}));
            }
            try (OrtSession.Result result = ortSession.run(tensors)) {
                Object raw = result.get(0).getValue();
                return extractRiskProbability(raw, riskClassIndices);
            }
        } finally {
            for (OnnxTensor tensor : tensors.values()) {
                tensor.close();
            }
        }
    }

    private void ensureSessionLoaded() throws OrtException, IOException {
        HermesProperties.Guard cfg = properties.getGuard();
        Path mountDir = Path.of(cfg.getModelDir()).toAbsolutePath().normalize();
        Path modelPath = mountDir.resolve(cfg.getModelFile()).normalize();
        Path tokenizerPath = mountDir.resolve(cfg.getTokenizerFile()).normalize();
        String key = modelPath + "|" + tokenizerPath;
        if (key.equals(loadedModelKey) && ortSession != null && tokenizer != null) {
            return;
        }
        synchronized (loadLock) {
            if (key.equals(loadedModelKey) && ortSession != null && tokenizer != null) {
                return;
            }
            closeSessionQuietly();
            OrtEnvironment env = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
                opts.setIntraOpNumThreads(Math.min(6, Math.max(1, Runtime.getRuntime().availableProcessors())));
                opts.setInterOpNumThreads(1);
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
                this.ortSession = env.createSession(modelPath.toString(), opts);
            }
            this.tokenizer = HuggingFaceJsonTokenizer.load(tokenizerPath, objectMapper);
            this.riskClassIndices = resolveRiskClassIndices(mountDir, modelPath, objectMapper);
            this.loadedModelKey = key;
            log.info("Loaded Shield-ONNX model={} tokenizerType={} inputs={} riskIndices={}",
                    modelPath.getFileName(), tokenizer.modelType(), ortSession.getInputNames(), riskClassIndices);
        }
    }

    static int[] resolveRiskClassIndices(Path mountDir, Path modelPath, ObjectMapper mapper) {
        Path configPath = mountDir.resolve("config.json");
        if (!Files.isRegularFile(configPath) && modelPath.getParent() != null) {
            configPath = modelPath.getParent().resolve("config.json");
        }
        if (!Files.isRegularFile(configPath)) {
            return new int[]{1};
        }
        try {
            JsonNode id2label = mapper.readTree(configPath.toFile()).path("id2label");
            if (!id2label.isObject()) {
                return new int[]{1};
            }
            List<Integer> matched = new ArrayList<>();
            id2label.properties().forEach(entry -> {
                String label = entry.getValue().asString("");
                if (RISK_LABEL_PATTERN.matcher(label).find()) {
                    try {
                        matched.add(Integer.parseInt(entry.getKey()));
                    } catch (NumberFormatException ignored) {
                        // ignore non-numeric keys
                    }
                }
            });
            if (!matched.isEmpty()) {
                return matched.stream().mapToInt(Integer::intValue).toArray();
            }
        } catch (Exception ex) {
            log.debug("Failed to parse id2label from {}, falling back to index 1: {}", configPath, ex.getMessage());
        }
        return new int[]{1};
    }

    private void tryAutoDownloadWeights(ShieldModelStatus status) {
        Path mountDir = Path.of(status.mountDir());
        try {
            Files.createDirectories(mountDir);
            HttpClient client = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(15))
                    .build();
            downloadIfMissing(client, status.repoId(), "config.json", mountDir.resolve("config.json"));
            downloadIfMissing(client, status.repoId(), status.tokenizerFile(), mountDir.resolve(status.tokenizerFile()));
            downloadIfMissing(client, status.repoId(), status.modelFile(), mountDir.resolve(status.modelFile()));
        } catch (Exception ex) {
            log.warn("Auto-download for {} failed: {}", status.repoId(), ex.getMessage());
        }
    }

    private void downloadIfMissing(HttpClient client, String repoId, String filename, Path target)
            throws IOException, InterruptedException {
        if (Files.isRegularFile(target)) {
            return;
        }
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Path tmpFile = target.resolveSibling(target.getFileName() + ".part");
        String url = "https://huggingface.co/" + repoId + "/resolve/main/" + filename;
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(300))
                .header("User-Agent", "hermes-agent-pro")
                .GET()
                .build();
        try {
            HttpResponse<Path> resp = client.send(req, HttpResponse.BodyHandlers.ofFile(tmpFile));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                Files.move(tmpFile, target, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.deleteIfExists(tmpFile);
            }
        } catch (IOException | InterruptedException ex) {
            Files.deleteIfExists(tmpFile);
            throw ex;
        }
    }

    static double extractRiskProbability(Object rawOutput) {
        return extractRiskProbability(rawOutput, new int[]{1});
    }

    static double extractRiskProbability(Object rawOutput, int[] riskIndices) {
        float[] logits;
        if (rawOutput instanceof float[][] batch && batch.length > 0) {
            logits = batch[0];
        } else if (rawOutput instanceof float[] single) {
            logits = single;
        } else {
            return 0.0;
        }
        if (logits.length == 0) {
            return 0.0;
        }
        if (logits.length == 1) {
            return 1.0 / (1.0 + Math.exp(-logits[0]));
        }
        // 使用数值稳定 softmax 计算全类别概率，并汇总 config.json 声明的风险类别概率。
        double max = logits[0];
        for (int i = 1; i < logits.length; i++) {
            if (logits[i] > max) {
                max = logits[i];
            }
        }
        double sumExp = 0.0;
        double[] exps = new double[logits.length];
        for (int i = 0; i < logits.length; i++) {
            exps[i] = Math.exp(logits[i] - max);
            sumExp += exps[i];
        }
        double riskProb = 0.0;
        for (int idx : riskIndices) {
            if (idx >= 0 && idx < logits.length) {
                riskProb += exps[idx] / sumExp;
            }
        }
        return Math.min(1.0, Math.max(0.0, riskProb));
    }

    private static GuardVerdict resolveRuleVerdict(HighRiskRuleEngine.RiskTier tier, GuardMode mode) {
        if (mode == GuardMode.AUDIT_ONLY) {
            return GuardVerdict.AUDIT_FLAGGED;
        }
        if (mode == GuardMode.BLOCK) {
            return GuardVerdict.BLOCK;
        }
        return switch (tier) {
            case ABSOLUTE_REDLINE -> GuardVerdict.BLOCK;
            case LOCAL_SENSITIVE -> GuardVerdict.SELF_CONFIRM;
            case ORG_CRITICAL -> GuardVerdict.REQUIRE_APPROVAL;
            case SAFE -> GuardVerdict.ALLOW;
        };
    }

    static GuardVerdict decideByScore(
            double score,
            GuardMode mode,
            double blockThreshold,
            double approvalThreshold
    ) {
        if (score < approvalThreshold) {
            return GuardVerdict.ALLOW;
        }
        if (mode == GuardMode.AUDIT_ONLY) {
            return GuardVerdict.AUDIT_FLAGGED;
        }
        // 高置信度提示注入属于红线攻击，即使在默认 REQUIRE_APPROVAL 模式下也直接硬拦，不打扰主管审批。
        if (score >= blockThreshold || mode == GuardMode.BLOCK) {
            return GuardVerdict.BLOCK;
        }
        return GuardVerdict.REQUIRE_APPROVAL;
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
            return GuardMode.REQUIRE_APPROVAL;
        }
        try {
            return GuardMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return GuardMode.REQUIRE_APPROVAL;
        }
    }

    private static long elapsedMs(long startNs) {
        return (System.nanoTime() - startNs) / 1_000_000L;
    }

    @PreDestroy
    void closeSessionQuietly() {
        if (ortSession != null) {
            try {
                ortSession.close();
            } catch (OrtException ignored) {
                // ignore on shutdown
            }
            ortSession = null;
        }
    }
}
