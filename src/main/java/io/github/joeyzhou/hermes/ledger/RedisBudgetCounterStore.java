package io.github.joeyzhou.hermes.ledger;

import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 基于 Redis Lua 的原子预算预占与差额结算，保证高并发下硬上限绝不击穿。
 */
@Component
@Profile("!standalone-demo")
public class RedisBudgetCounterStore implements BudgetCounterStore {

    private static final String RESERVE_LUA = """
            local dCur = tonumber(redis.call('GET', KEYS[1]) or '0')
            local mCur = tonumber(redis.call('GET', KEYS[2]) or '0')
            local reserve = tonumber(ARGV[1])
            local dLimit = tonumber(ARGV[2])
            local mLimit = tonumber(ARGV[3])
            if dLimit >= 0 and (dCur >= dLimit or (dCur + reserve) > dLimit) then
              return {0, dCur, mCur, 1}
            end
            if mLimit >= 0 and (mCur >= mLimit or (mCur + reserve) > mLimit) then
              return {0, dCur, mCur, 2}
            end
            local dNew = redis.call('INCRBY', KEYS[1], reserve)
            if dNew == reserve then redis.call('EXPIRE', KEYS[1], tonumber(ARGV[4])) end
            local mNew = redis.call('INCRBY', KEYS[2], reserve)
            if mNew == reserve then redis.call('EXPIRE', KEYS[2], tonumber(ARGV[5])) end
            return {1, dNew, mNew, 0}
            """;

    private static final String SETTLE_LUA = """
            local delta = tonumber(ARGV[1])
            local dCur = tonumber(redis.call('GET', KEYS[1]) or '0')
            local mCur = tonumber(redis.call('GET', KEYS[2]) or '0')
            local dNext = dCur + delta
            local mNext = mCur + delta
            if dNext < 0 then dNext = 0 end
            if mNext < 0 then mNext = 0 end
            redis.call('SET', KEYS[1], tostring(dNext), 'EX', tonumber(ARGV[2]))
            redis.call('SET', KEYS[2], tostring(mNext), 'EX', tonumber(ARGV[3]))
            return {dNext, mNext}
            """;

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<List> reserveScript;
    private final DefaultRedisScript<List> settleScript;

    public RedisBudgetCounterStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.reserveScript = new DefaultRedisScript<>(RESERVE_LUA, List.class);
        this.settleScript = new DefaultRedisScript<>(SETTLE_LUA, List.class);
    }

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
        List<?> res = redisTemplate.execute(
                reserveScript,
                List.of(dailyKey, monthlyKey),
                String.valueOf(reserveMicroUsd),
                String.valueOf(dailyLimitMicroUsd),
                String.valueOf(monthlyLimitMicroUsd),
                String.valueOf(dailyTtlSeconds),
                String.valueOf(monthlyTtlSeconds)
        );
        if (res == null || res.size() < 4) {
            throw new IllegalStateException("Redis budget reserve script returned empty result");
        }
        boolean allowed = asLong(res.get(0)) == 1L;
        long dSpent = asLong(res.get(1));
        long mSpent = asLong(res.get(2));
        long scopeCode = asLong(res.get(3));
        String rejectedScope = scopeCode == 1L ? "DAILY" : (scopeCode == 2L ? "MONTHLY" : "NONE");
        return new ReservationResult(allowed, dSpent, mSpent, rejectedScope);
    }

    @Override
    public SpendSnapshot settle(
            String dailyKey,
            String monthlyKey,
            long deltaMicroUsd,
            long dailyTtlSeconds,
            long monthlyTtlSeconds
    ) {
        List<?> res = redisTemplate.execute(
                settleScript,
                List.of(dailyKey, monthlyKey),
                String.valueOf(deltaMicroUsd),
                String.valueOf(dailyTtlSeconds),
                String.valueOf(monthlyTtlSeconds)
        );
        if (res == null || res.size() < 2) {
            return new SpendSnapshot(0L, 0L);
        }
        return new SpendSnapshot(asLong(res.get(0)), asLong(res.get(1)));
    }

    @Override
    public SpendSnapshot currentSpend(String dailyKey, String monthlyKey) {
        String dVal = redisTemplate.opsForValue().get(dailyKey);
        String mVal = redisTemplate.opsForValue().get(monthlyKey);
        return new SpendSnapshot(parseLong(dVal), parseLong(mVal));
    }

    @Override
    public void reset(String dailyKey, String monthlyKey) {
        redisTemplate.delete(List.of(dailyKey, monthlyKey));
    }

    private static long asLong(Object raw) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        return parseLong(raw == null ? null : raw.toString());
    }

    private static long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }
}
