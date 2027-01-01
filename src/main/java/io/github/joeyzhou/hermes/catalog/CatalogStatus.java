package io.github.joeyzhou.hermes.catalog;

import io.github.joeyzhou.hermes.common.ApiException;
import java.util.Locale;

public enum CatalogStatus {
    DRAFT,
    PENDING_REVIEW,
    PUBLISHED,
    DEPRECATED;

    public static CatalogStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("INVALID_CATALOG_STATUS", "不支持的模板状态: " + raw);
        }
    }
}
