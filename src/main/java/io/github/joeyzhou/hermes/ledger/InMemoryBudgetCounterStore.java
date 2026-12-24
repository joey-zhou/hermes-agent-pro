package io.github.joeyzhou.hermes.ledger;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 零 Redis 试玩 Profile 专用的内存原子预算计数器（微美元整数存储，按键 TTL 过期）。
 */
@Component
@Profile("standalone-demo")
public class InMemoryBudgetCounterStore implements BudgetCounterStore {

    private final Map<String, CounterEntry> counters = new ConcurrentHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();

    @Override
    public ReservationResult tryReserve(
            String dailyKey,
            String monthlyKey,
            long reserveMicroUsd,
            long dailyLimitMicroUsd,
            long monthlyLimitMicroUsd,
            long dailyTtlSeconds,
            long monthlyTtlSeconds
    ) {
        lock.lock();
        try {
            Instant now = Instant.now();
            long dCur = readValid(dailyKey, now);
            long mCur = readValid(monthlyKey, now);
            if (dailyLimitMicroUsd >= 0 && (dCur >= dailyLimitMicroUsd || (dCur + reserveMicroUsd) > dailyLimitMicroUsd)) {
                return new ReservationResult(false, dCur, mCur, "DAILY");
            }
            if (monthlyLimitMicroUsd >= 0 && (mCur >= monthlyLimitMicroUsd || (mCur + reserveMicroUsd) > monthlyLimitMicroUsd)) {
                return new ReservationResult(false, dCur, mCur, "MONTHLY");
            }
            long dNext = dCur + reserveMicroUsd;
            long mNext = mCur + reserveMicroUsd;
            counters.put(dailyKey, new CounterEntry(dNext, expiryFrom(now, dailyTtlSeconds)));
            counters.put(monthlyKey, new CounterEntry(mNext, expiryFrom(now, monthlyTtlSeconds)));
            return new ReservationResult(true, dNext, mNext, "NONE");
        } finally {
            lock.unlock();
        }
    }

    @Override
    public SpendSnapshot settle(
            String dailyKey,
            String monthlyKey,
            long deltaMicroUsd,
            long dailyTtlSeconds,
            long monthlyTtlSeconds
    ) {
        lock.lock();
        try {
            Instant now = Instant.now();
            long dNext = Math.max(0L, readValid(dailyKey, now) + deltaMicroUsd);
            long mNext = Math.max(0L, readValid(monthlyKey, now) + deltaMicroUsd);
            counters.put(dailyKey, new CounterEntry(dNext, expiryFrom(now, dailyTtlSeconds)));
            counters.put(monthlyKey, new CounterEntry(mNext, expiryFrom(now, monthlyTtlSeconds)));
            return new SpendSnapshot(dNext, mNext);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public SpendSnapshot currentSpend(String dailyKey, String monthlyKey) {
        lock.lock();
        try {
            Instant now = Instant.now();
            return new SpendSnapshot(readValid(dailyKey, now), readValid(monthlyKey, now));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void reset(String dailyKey, String monthlyKey) {
        lock.lock();
        try {
            counters.remove(dailyKey);
            counters.remove(monthlyKey);
        } finally {
            lock.unlock();
        }
    }

    private long readValid(String key, Instant now) {
        CounterEntry entry = counters.get(key);
        if (entry == null) {
            return 0L;
        }
        if (now.isAfter(entry.expiresAt())) {
            counters.remove(key);
            return 0L;
        }
        return entry.value();
    }

    private static Instant expiryFrom(Instant now, long ttlSeconds) {
        return ttlSeconds > 0L ? now.plusSeconds(ttlSeconds) : now.plusSeconds(1L);
    }

    private record CounterEntry(long value, Instant expiresAt) {
    }
}
