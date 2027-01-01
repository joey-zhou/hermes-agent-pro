package io.github.joeyzhou.hermes.memory;

import io.github.joeyzhou.hermes.common.ApiException;
import java.util.Locale;

/**
 * 数据敏感等级由低到高排序；路由仅允许同级或更高等级后端承接，严禁自动降级。
 */
public enum SensitivityLevel {
    PUBLIC(1),
    INTERNAL(2),
    CONFIDENTIAL(3),
    RESTRICTED(4);

    private final int rank;

    SensitivityLevel(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    public static SensitivityLevel parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return INTERNAL;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("INVALID_SENSITIVITY_LEVEL", "不支持的数据敏感等级: " + raw);
        }
    }
}
