package io.github.joeyzhou.hermes.ledger;

/**
 * 预算原子计数存储抽象（以微美元整数存储，杜绝浮点并发漂移）。
 */
public interface BudgetCounterStore {

    ReservationResult tryReserve(
            String dailyKey,
            String monthlyKey,
            long reserveMicroUsd,
            long dailyLimitMicroUsd,
            long monthlyLimitMicroUsd,
            long dailyTtlSeconds,
            long monthlyTtlSeconds
    );

    SpendSnapshot settle(
            String dailyKey,
            String monthlyKey,
            long deltaMicroUsd,
            long dailyTtlSeconds,
            long monthlyTtlSeconds
    );

    SpendSnapshot currentSpend(String dailyKey, String monthlyKey);

    void reset(String dailyKey, String monthlyKey);

    record ReservationResult(
            boolean allowed,
            long dailySpentMicroUsd,
            long monthlySpentMicroUsd,
            String rejectedScope
    ) {
    }

    record SpendSnapshot(long dailySpentMicroUsd, long monthlySpentMicroUsd) {
    }
}
