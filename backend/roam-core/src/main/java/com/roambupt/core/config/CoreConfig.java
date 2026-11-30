package com.roambupt.core.config;

import com.roambupt.core.jwt.JwtProperties;
import com.roambupt.core.jwt.JwtSupport;
import com.roambupt.core.limit.InMemoryWriteRateLimiter;
import com.roambupt.core.limit.RedisWriteRateLimiter;
import com.roambupt.core.limit.WriteRateLimiter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * core 层的装配：JWT 与认证配置。
 */
@Configuration
@EnableConfigurationProperties({JwtProperties.class, AuthProperties.class, SecurityProperties.class})
public class CoreConfig {

    @Bean
    public JwtSupport jwtSupport(JwtProperties properties) {
        return new JwtSupport(properties);
    }

    /**
     * 写限流：默认走 Redis 计数（多实例共享），Redis 异常时自动退回进程内计数。
     * 想强制单机实现时把 roam.security.rate-limit-store 设为 memory。
     */
    @Bean
    @Primary
    public WriteRateLimiter writeRateLimiter(StringRedisTemplate redis,
                                            SecurityProperties properties,
                                            InMemoryWriteRateLimiter memoryLimiter) {
        if (!properties.redisRateLimit()) {
            return memoryLimiter;
        }
        return new RedisWriteRateLimiter(redis, properties, memoryLimiter);
    }
}
