package io.github.joeyzhou.hermes.runtime;

import java.math.BigDecimal;

/**
 * 解耦 runtime 与 ledger 的受限代理密钥签发接口，避免包间循环依赖。
 */
public interface VirtualKeyProvisioner {

    ProvisionedVirtualKey ensureProfileKey(
            String tenantId,
            String deptId,
            Long profileId,
            String profileCode,
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd
    );

    String resolvePlainKeyForProfile(Long profileId);

    record ProvisionedVirtualKey(Long id, String keyPrefix, String plaintextKey) {
    }
}
