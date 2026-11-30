package com.roambupt.core.counter;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 带 TTL 的计数器。接口在 core，Redis 实现在 core，测试替身放 test。
 *
 * <p>拥挤度按「分钟桶」记账：一个桶键，边 id 作 Hash field，整桶一起过期；
 * 帖子浏览量仍是「一个 key 一个计数」，保留字符串计数写法。</p>
 */
public interface CounterStore {

    /** 桶内每个 field 各加一，并给整个桶设一次 TTL。 */
    void incrementAll(String bucket, Collection<String> fields, Duration ttl);

    /** 单个 field 的计数，缺失按 0 返回。 */
    long get(String bucket, String field);

    /** 批量读同一个桶，缺失的 field 不返回。 */
    Map<String, Long> multiGet(String bucket, Collection<String> fields);

    /** 单键自增（帖子浏览量）。 */
    long increment(String key, Duration ttl);

    /** 批量读字符串键（帖子浏览量列表）。 */
    Map<String, Long> multiGet(List<String> keys);
}
