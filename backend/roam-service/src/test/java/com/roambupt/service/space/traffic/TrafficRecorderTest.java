package com.roambupt.service.space.traffic;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 拥挤度：纯公式 + 记录器（用内存计数器替身，不依赖 Redis）。 */
class TrafficRecorderTest {

    @Test
    void 没有计数_系数为1() {
        assertThat(CongestionModel.factor(0, 0, 1.0)).isEqualTo(1.0);
    }

    @Test
    void 计数越多_系数越大且单调() {
        double none = CongestionModel.factor(1, 10, 1.0);
        double busy = CongestionModel.factor(5, 10, 1.0);
        double busiest = CongestionModel.factor(10, 10, 1.0);

        assertThat(none).isGreaterThan(1.0);
        assertThat(busy).isGreaterThan(none);
        assertThat(busiest).isGreaterThan(busy);
        assertThat(busiest).isLessThan(20.0);
    }

    @Test
    void 记录之后_系数上升且未记录的边不受影响() {
        InMemoryCounterStore store = new InMemoryCounterStore();
        TrafficRecorder recorder = new TrafficRecorderImpl(store, 1.0, 5);

        recorder.record(List.of(10L, 10L, 10L));
        recorder.record(List.of(11L));

        Map<Long, Double> factors = recorder.factors(List.of(10L, 11L));

        assertThat(factors.get(10L)).isGreaterThan(factors.get(11L));
        assertThat(factors.get(11L)).isGreaterThanOrEqualTo(1.0);
    }

    @Test
    void 一次记录_只发一次批量写_边id做field_整桶一个TTL() {
        InMemoryCounterStore store = new InMemoryCounterStore();
        TrafficRecorder recorder = new TrafficRecorderImpl(store, 1.0, 5);

        recorder.record(List.of(10L, 11L, 12L));

        assertThat(store.incrementAllCalls).isEqualTo(1);
        assertThat(store.lastBucket).matches("roam:traffic:\\d{12}");
        assertThat(store.lastFields).containsExactly("10", "11", "12");
        assertThat(store.lastTtl).isEqualTo(Duration.ofMinutes(6));
    }

    @Test
    void 一次读取_只发一次批量读_边id做field() {
        InMemoryCounterStore store = new InMemoryCounterStore();
        TrafficRecorder recorder = new TrafficRecorderImpl(store, 1.0, 5);
        recorder.record(List.of(10L, 11L));

        recorder.factors(List.of(10L, 11L));

        assertThat(store.multiGetCalls).isEqualTo(1);
        assertThat(store.lastBucket).matches("roam:traffic:\\d{12}");
        assertThat(store.lastFields).containsExactly("10", "11");
    }

    @Test
    void 同一分钟两次记录_累加到同一个field() {
        InMemoryCounterStore store = new InMemoryCounterStore();
        TrafficRecorder recorder = new TrafficRecorderImpl(store, 1.0, 5);

        recorder.record(List.of(10L));
        recorder.record(List.of(10L));
        recorder.record(List.of(11L));

        assertThat(store.countOf("10")).isEqualTo(2);
        assertThat(recorder.factors(List.of(10L, 11L)).get(10L))
                .isGreaterThan(recorder.factors(List.of(10L, 11L)).get(11L));
    }

    @Test
    void 空边集_不发Redis命令() {
        InMemoryCounterStore store = new InMemoryCounterStore();
        TrafficRecorder recorder = new TrafficRecorderImpl(store, 1.0, 5);

        recorder.record(List.of());
        assertThat(recorder.factors(List.of())).isEmpty();

        assertThat(store.incrementAllCalls).isZero();
        assertThat(store.multiGetCalls).isZero();
    }

    /** 计数器替身：放在外部依赖的接缝上，不是被测对象本身。单桶场景，按 field 记账。 */
    static class InMemoryCounterStore implements com.roambupt.core.counter.CounterStore {

        private final Map<String, Long> counts = new HashMap<>();
        int incrementAllCalls;
        int multiGetCalls;
        String lastBucket;
        List<String> lastFields;
        Duration lastTtl;

        long countOf(String field) {
            return counts.getOrDefault(field, 0L);
        }

        @Override
        public void incrementAll(String bucket, Collection<String> fields, Duration ttl) {
            incrementAllCalls++;
            lastBucket = bucket;
            lastFields = List.copyOf(fields);
            lastTtl = ttl;
            for (String field : fields) {
                counts.merge(field, 1L, Long::sum);
            }
        }

        @Override
        public long get(String bucket, String field) {
            return countOf(field);
        }

        @Override
        public Map<String, Long> multiGet(String bucket, Collection<String> fields) {
            multiGetCalls++;
            lastBucket = bucket;
            lastFields = List.copyOf(fields);
            Map<String, Long> result = new HashMap<>();
            for (String field : fields) {
                if (counts.containsKey(field)) {
                    result.put(field, counts.get(field));
                }
            }
            return result;
        }

        @Override
        public long increment(String key, Duration ttl) {
            throw new UnsupportedOperationException("拥挤度不走单键计数");
        }

        @Override
        public Map<String, Long> multiGet(List<String> keys) {
            throw new UnsupportedOperationException("拥挤度不走单键计数");
        }
    }
}
