package com.roambupt.service.space.traffic;

import com.roambupt.core.counter.CounterStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 按分钟桶累加，读时归一化。Redis 不可用不抛异常，按无拥挤处理。 */
@Component
public class TrafficRecorderImpl implements TrafficRecorder {

    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyyMMddHHmm");
    private static final String BUCKET_PREFIX = "roam:traffic:";

    private final CounterStore counterStore;
    private final double k;
    private final int windowMinutes;

    public TrafficRecorderImpl(CounterStore counterStore,
                               @Value("${roam.space.congestion-k:1.0}") double k,
                               @Value("${roam.space.congestion-window-minutes:5}") int windowMinutes) {
        this.counterStore = counterStore;
        this.k = k;
        this.windowMinutes = windowMinutes;
    }

    @Override
    public void record(Collection<Long> edgeIds) {
        if (edgeIds == null || edgeIds.isEmpty()) {
            return;
        }
        String bucket = bucket(LocalDateTime.now());
        Duration ttl = Duration.ofMinutes(windowMinutes + 1L);
        try {
            // 一次 pipeline 写完这一分钟的所有边，并只给整桶设一次 TTL
            counterStore.incrementAll(bucket, fields(edgeIds), ttl);
        } catch (Exception ignored) {
            // 拥挤度是锦上添花，Redis 挂了不影响寻路
        }
    }

    @Override
    public Map<Long, Double> factors(Collection<Long> edgeIds) {
        Map<Long, Double> factors = new HashMap<>();
        if (edgeIds == null || edgeIds.isEmpty()) {
            return factors;
        }
        String bucket = bucket(LocalDateTime.now());
        Map<String, Long> counts;
        try {
            counts = counterStore.multiGet(bucket, fields(edgeIds));
        } catch (Exception ignored) {
            return factors;
        }
        long max = counts.values().stream().mapToLong(Long::longValue).max().orElse(0L);
        for (Long edgeId : edgeIds) {
            long count = counts.getOrDefault(String.valueOf(edgeId), 0L);
            factors.put(edgeId, CongestionModel.factor(count, max, k));
        }
        return factors;
    }

    private String bucket(LocalDateTime time) {
        return BUCKET_PREFIX + time.format(MINUTE);
    }

    private List<String> fields(Collection<Long> edgeIds) {
        return edgeIds.stream().map(String::valueOf).toList();
    }
}
