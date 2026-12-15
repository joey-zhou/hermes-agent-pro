package io.github.joeyzhou.hermes.ledger;

import io.github.joeyzhou.hermes.config.HermesProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 模型定价目录，统一以 6 位小数精度（微美元）计算 USD 与 CNY 费用，消除浮点误差。
 */
@Component
public class ModelPricingCatalog {

    private static final BigDecimal ONE_MILLION = new BigDecimal("1000000");
    private static final Map<String, ModelRate> RATES = Map.ofEntries(
            Map.entry("gpt-4o", new ModelRate(new BigDecimal("2.50"), new BigDecimal("10.00"))),
            Map.entry("gpt-4o-mini", new ModelRate(new BigDecimal("0.15"), new BigDecimal("0.60"))),
            Map.entry("o3-mini", new ModelRate(new BigDecimal("1.10"), new BigDecimal("4.40"))),
            Map.entry("claude-sonnet-4-5", new ModelRate(new BigDecimal("3.00"), new BigDecimal("15.00"))),
            Map.entry("claude-3-5-sonnet", new ModelRate(new BigDecimal("3.00"), new BigDecimal("15.00"))),
            Map.entry("claude-3-5-haiku", new ModelRate(new BigDecimal("0.80"), new BigDecimal("4.00"))),
            Map.entry("qwen-max", new ModelRate(new BigDecimal("1.60"), new BigDecimal("6.40"))),
            Map.entry("qwen-plus", new ModelRate(new BigDecimal("0.40"), new BigDecimal("1.20"))),
            Map.entry("qwen-turbo", new ModelRate(new BigDecimal("0.08"), new BigDecimal("0.24"))),
            Map.entry("deepseek-chat", new ModelRate(new BigDecimal("0.27"), new BigDecimal("1.10"))),
            Map.entry("deepseek-reasoner", new ModelRate(new BigDecimal("0.55"), new BigDecimal("2.19")))
    );

    private final HermesProperties properties;

    public ModelPricingCatalog(HermesProperties properties) {
        this.properties = properties;
    }

    public CostBreakdown calculate(String model, int promptTokens, int completionTokens) {
        ModelRate rate = resolveRate(model);
        BigDecimal inputCost = rate.inputPer1mUsd()
                .multiply(BigDecimal.valueOf(Math.max(0, promptTokens)))
                .divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
        BigDecimal outputCost = rate.outputPer1mUsd()
                .multiply(BigDecimal.valueOf(Math.max(0, completionTokens)))
                .divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
        BigDecimal totalUsd = inputCost.add(outputCost).setScale(6, RoundingMode.HALF_UP);
        BigDecimal totalCny = totalUsd.multiply(properties.getProxy().getUsdToCnyRate())
                .setScale(6, RoundingMode.HALF_UP);
        return new CostBreakdown(totalUsd, totalCny);
    }

    public BigDecimal estimatePreFlightReserveUsd(String model, int estimatedInputTokens) {
        CostBreakdown est = calculate(model, Math.max(1, estimatedInputTokens), 256);
        BigDecimal minReserve = properties.getProxy().getMinReserveUsd();
        return est.costUsd().compareTo(minReserve) >= 0 ? est.costUsd() : minReserve;
    }

    public List<String> knownModels() {
        return RATES.keySet().stream().sorted().toList();
    }

    public BigDecimal toCny(BigDecimal usd) {
        if (usd == null) {
            return BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP);
        }
        return usd.multiply(properties.getProxy().getUsdToCnyRate()).setScale(6, RoundingMode.HALF_UP);
    }

    public static long toMicroUsd(BigDecimal usd) {
        if (usd == null) {
            return 0L;
        }
        return usd.multiply(ONE_MILLION).setScale(0, RoundingMode.HALF_UP).longValue();
    }

    public static BigDecimal fromMicroUsd(long microUsd) {
        return BigDecimal.valueOf(microUsd).divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
    }

    private ModelRate resolveRate(String model) {
        if (model != null) {
            String normalized = model.trim().toLowerCase();
            if (RATES.containsKey(normalized)) {
                return RATES.get(normalized);
            }
            for (Map.Entry<String, ModelRate> entry : RATES.entrySet()) {
                if (normalized.startsWith(entry.getKey())) {
                    return entry.getValue();
                }
            }
        }
        return new ModelRate(
                properties.getProxy().getDefaultInputPricePer1mUsd(),
                properties.getProxy().getDefaultOutputPricePer1mUsd()
        );
    }

    public record ModelRate(BigDecimal inputPer1mUsd, BigDecimal outputPer1mUsd) {
    }

    public record CostBreakdown(BigDecimal costUsd, BigDecimal costCny) {
    }
}
