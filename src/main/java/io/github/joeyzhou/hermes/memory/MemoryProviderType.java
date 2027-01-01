package io.github.joeyzhou.hermes.memory;

import io.github.joeyzhou.hermes.common.ApiException;
import java.util.Locale;

public enum MemoryProviderType {
    HERMES_LOCAL,
    PGVECTOR,
    QDRANT,
    REDIS_VEC,
    MEM0,
    HONCHO;

    public static MemoryProviderType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.badRequest("INVALID_MEMORY_PROVIDER", "必须指定记忆后端类型");
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("INVALID_MEMORY_PROVIDER", "不支持的记忆后端类型: " + raw);
        }
    }
}
