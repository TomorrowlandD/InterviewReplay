package com.interviewreplay.resilience;

import java.util.List;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Atomic Redis Hash + Lua token-bucket rate limiter backed by Redisson {@link RScript}.
 * Uses Redis server {@code TIME} to avoid clock skew across application nodes,
 * and applies Fail-Open degradation when Redis is unreachable or errors out.
 */
public class RedisLuaTokenBucketRateLimiter implements TokenBucketRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisLuaTokenBucketRateLimiter.class);

    static final String TOKEN_BUCKET_LUA = """
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local refill_rate = tonumber(ARGV[2])
            local requested = tonumber(ARGV[3])

            local now = redis.call('TIME')
            local now_ms = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)

            local data = redis.call('HMGET', key, 'tokens', 'last_refill_ms')
            local tokens = tonumber(data[1])
            local last_refill_ms = tonumber(data[2])

            if tokens == nil or last_refill_ms == nil then
                tokens = capacity
                last_refill_ms = now_ms
            else
                local elapsed = math.max(0, now_ms - last_refill_ms)
                tokens = math.min(capacity, tokens + (elapsed * refill_rate / 1000.0))
                last_refill_ms = now_ms
            end

            local allowed = 0
            if tokens >= requested then
                tokens = tokens - requested
                allowed = 1
            end

            local ttl_ms = 60000
            if refill_rate > 0 then
                ttl_ms = math.max(60000, math.ceil((capacity / refill_rate) * 1000 * 2))
            end

            redis.call('HSET', key, 'tokens', tostring(tokens), 'last_refill_ms', tostring(last_refill_ms))
            redis.call('PEXPIRE', key, ttl_ms)
            return allowed
            """;

    private final RedissonClient redissonClient;

    public RedisLuaTokenBucketRateLimiter(RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
    }

    @Override
    public boolean tryAcquire(String key, double capacity, double refillTokensPerSecond, double requested) {
        if (capacity <= 0 || requested <= 0) {
            return true;
        }
        try {
            Long result = redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_WRITE,
                    TOKEN_BUCKET_LUA,
                    RScript.ReturnType.INTEGER,
                    List.of(key),
                    String.valueOf(capacity),
                    String.valueOf(Math.max(0.0, refillTokensPerSecond)),
                    String.valueOf(requested));
            return result == null || result == 1L;
        } catch (RedisException ex) {
            log.warn("Redis rate limiter unavailable for key={}, Fail-Open allowing request: {}",
                    key, ex.getMessage());
            return true;
        } catch (RuntimeException ex) {
            log.warn("Unexpected rate limiter error for key={}, Fail-Open allowing request: {}",
                    key, ex.getMessage());
            return true;
        }
    }
}
