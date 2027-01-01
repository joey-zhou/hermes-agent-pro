package io.github.joeyzhou.hermes.catalog;

import io.github.joeyzhou.hermes.common.ApiException;
import java.util.Locale;

/**
 * Profile 工具权限档位由低到高排序，克隆模板时严禁私自提权。
 */
public enum ToolTier {
    RESTRICTED(1),
    STANDARD(2),
    ELEVATED(3);

    private final int rank;

    ToolTier(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    public static ToolTier parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return STANDARD;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("INVALID_TOOL_TIER", "不支持的工具权限档位: " + raw);
        }
    }
}
