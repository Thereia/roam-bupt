package com.roambupt.core.limit;

import com.roambupt.core.config.SecurityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RedisWriteRateLimiterTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final InMemoryWriteRateLimiter memory = new InMemoryWriteRateLimiter(
            new SecurityProperties(false, List.of(), 2, "memory"));
    private final RedisWriteRateLimiter limiter = new RedisWriteRateLimiter(
            redis, new SecurityProperties(false, List.of(), 2, "redis"), memory);

    @SuppressWarnings("unchecked")
    private void redisReturns(long count) {
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(count);
    }

    @Test
    void 未超阈值_放行() {
        redisReturns(2L);

        assertThat(limiter.tryAcquire("u:1")).isTrue();
    }

    @Test
    void 超过阈值_拒绝() {
        redisReturns(3L);

        assertThat(limiter.tryAcquire("u:1")).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void Redis异常_退回进程内计数() {
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));

        // 进程内阈值同样是 2：第三次应被本地计数拦住
        assertThat(limiter.tryAcquire("ip:1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquire("ip:1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquire("ip:1.1.1.1")).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void Redis返回空_按放行处理() {
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(null);

        assertThat(limiter.tryAcquire("u:2")).isTrue();
    }
}
