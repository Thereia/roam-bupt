package com.roambupt.core.counter;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Redis 计数器：只验命令怎么发（HINCRBY 批量 + 整桶 EXPIRE），不连真 Redis。 */
class RedisCounterStoreTest {

    private static final String BUCKET = "roam:traffic:202611301614";
    private static final String OTHER_BUCKET = "roam:traffic:202611301615";

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RedisCounterStore store = new RedisCounterStore(redis);

    @Test
    @SuppressWarnings("unchecked")
    void incrementAll_一次pipeline_每条边一条HINCRBY_末尾一次EXPIRE() {
        HashOperations<String, String, String> hash = mock(HashOperations.class);
        RedisOperations<String, String> ops = mock(RedisOperations.class);
        doReturn(hash).when(ops).opsForHash();
        when(redis.executePipelined(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<Object> callback = invocation.getArgument(0);
            callback.execute(ops);
            return List.of();
        });

        store.incrementAll(BUCKET, List.of("10", "11"), Duration.ofMinutes(6));

        InOrder order = inOrder(hash, ops);
        order.verify(hash).increment(BUCKET, "10", 1L);
        order.verify(hash).increment(BUCKET, "11", 1L);
        order.verify(ops).expire(BUCKET, Duration.ofMinutes(6));
        verify(redis).executePipelined(any(SessionCallback.class));
    }

    @Test
    void incrementAll_空field集_不发命令() {
        store.incrementAll(BUCKET, List.of(), Duration.ofMinutes(6));

        verifyNoInteractions(redis);
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiGet_走HMGET_缺失的field不返回() {
        HashOperations<String, String, String> hash = mock(HashOperations.class);
        doReturn(hash).when(redis).opsForHash();
        when(hash.multiGet(BUCKET, List.of("10", "11"))).thenReturn(Arrays.asList("3", null));

        Map<String, Long> counts = store.multiGet(BUCKET, List.of("10", "11"));

        assertThat(counts).containsEntry("10", 3L).doesNotContainKey("11");
    }

    @Test
    @SuppressWarnings("unchecked")
    void get_缺失按0返回() {
        HashOperations<String, String, String> hash = mock(HashOperations.class);
        doReturn(hash).when(redis).opsForHash();
        when(hash.get(OTHER_BUCKET, "10")).thenReturn("7");

        assertThat(store.get(OTHER_BUCKET, "10")).isEqualTo(7);
        assertThat(store.get(OTHER_BUCKET, "99")).isZero();
    }
}
