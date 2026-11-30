package com.roambupt.core.limit;

import com.roambupt.core.config.SecurityProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

/**
 * Redis 写操作限流：固定窗口计数，按 uid 或 IP 计数，多实例共享同一份额度。
 *
 * <p>计数与过期放在同一段 Lua 里，避免 INCR 成功、EXPIRE 失败导致窗口永不过期。
 * Redis 不可用时记录告警并放行——限流是保护手段，不该成为单点故障。</p>
 */
public class RedisWriteRateLimiter implements WriteRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisWriteRateLimiter.class);

    /** KEYS[1] 计数键；ARGV[1] 窗口秒数。首次写入时设过期，之后只自增。 */
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>(
            "local n = redis.call('INCR', KEYS[1]) "
                    + "if n == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end "
                    + "return n",
            Long.class);

    private static final String KEY_PREFIX = "roam:limit:write:";
    private static final int WINDOW_SECONDS = 60;

    private final StringRedisTemplate redis;
    private final int limit;
    private final WriteRateLimiter fallback;

    public RedisWriteRateLimiter(StringRedisTemplate redis, SecurityProperties properties,
                                 WriteRateLimiter fallback) {
        this.redis = redis;
        this.limit = properties.writePerMinute();
        this.fallback = fallback;
    }

    @Override
    public boolean tryAcquire(String key) {
        try {
            Long count = redis.execute(SCRIPT, List.of(KEY_PREFIX + key), String.valueOf(WINDOW_SECONDS));
            return count == null || count <= limit;
        } catch (RuntimeException e) {
            // Redis 挂了退回进程内计数，保证接口不被限流组件带崩
            log.warn("limit.redis.unavailable fallback=memory reason={}", e.getMessage());
            return fallback.tryAcquire(key);
        }
    }
}
