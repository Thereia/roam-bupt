package com.roambupt.core.counter;

import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Redis 计数器。
 *
 * <p>拥挤度写 Hash 桶：一次 pipeline 发 HINCRBY × n + EXPIRE × 1，
 * 每条边不再各走一次往返，也不会出现 INCR 成功、EXPIRE 漏设的键。</p>
 */
@Component
public class RedisCounterStore implements CounterStore {

    private final StringRedisTemplate redis;

    public RedisCounterStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void incrementAll(String bucket, Collection<String> fields, Duration ttl) {
        if (fields == null || fields.isEmpty()) {
            return;
        }
        List<String> fieldList = new ArrayList<>(fields);
        redis.executePipelined(new SessionCallback<Object>() {
            @Override
            @SuppressWarnings("unchecked")
            public <K, V> Object execute(RedisOperations<K, V> operations) {
                RedisOperations<String, String> ops = (RedisOperations<String, String>) operations;
                HashOperations<String, String, String> hash = ops.opsForHash();
                for (String field : fieldList) {
                    hash.increment(bucket, field, 1L);
                }
                // 整桶过期：这一分钟没人再记，桶连同所有边一起消失
                ops.expire(bucket, ttl);
                return null;
            }
        });
    }

    @Override
    public long get(String bucket, String field) {
        String value = redis.<String, String>opsForHash().get(bucket, field);
        return value == null ? 0 : Long.parseLong(value);
    }

    @Override
    public Map<String, Long> multiGet(String bucket, Collection<String> fields) {
        Map<String, Long> result = new HashMap<>();
        if (fields == null || fields.isEmpty()) {
            return result;
        }
        List<String> fieldList = new ArrayList<>(fields);
        List<String> values = redis.<String, String>opsForHash().multiGet(bucket, fieldList);
        if (values == null) {
            return result;
        }
        for (int i = 0; i < fieldList.size(); i++) {
            String value = values.get(i);
            if (value != null) {
                result.put(fieldList.get(i), Long.parseLong(value));
            }
        }
        return result;
    }

    @Override
    public long increment(String key, Duration ttl) {
        Long value = redis.opsForValue().increment(key);
        redis.expire(key, ttl);
        return value == null ? 0 : value;
    }

    @Override
    public Map<String, Long> multiGet(List<String> keys) {
        Map<String, Long> result = new HashMap<>();
        if (keys == null || keys.isEmpty()) {
            return result;
        }
        List<String> values = redis.opsForValue().multiGet(keys);
        if (values == null) {
            return result;
        }
        for (int i = 0; i < keys.size(); i++) {
            String value = values.get(i);
            if (value != null) {
                result.put(keys.get(i), Long.parseLong(value));
            }
        }
        return result;
    }
}
