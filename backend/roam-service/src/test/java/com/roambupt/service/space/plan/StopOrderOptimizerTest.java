package com.roambupt.service.space.plan;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 多目的地顺序优化：固定起点，其余关键点按最短路代价重排（Held-Karp）。
 *
 * <p>小图 A=1 / B=2 / C=3：A-B 100、B-C 100、A-C 10（距离与时间同值，WALK 口径）。
 * 给定 A→B→C 要 100+100=200，重排成 A→C→B 只要 10+100=110。</p>
 */
class StopOrderOptimizerTest {

    private final DijkstraRoutePlanner planner = new DijkstraRoutePlanner();
    private final StopOrderOptimizer optimizer = new StopOrderOptimizer();

    private RouteGraph graph() {
        return RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C"),
                List.of(edge(10, 1, 2, 100, 100),
                        edge(11, 2, 3, 100, 100),
                        edge(12, 1, 3, 10, 10)));
    }

    private RouteGraph fourNodeGraph() {
        return RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C", 4L, "D"),
                List.of(edge(20, 1, 2, 10, 10),
                        edge(21, 2, 3, 10, 10),
                        edge(22, 3, 4, 10, 10),
                        edge(23, 4, 1, 10, 10)));
    }

    private RouteEdge edge(long id, long from, long to, int meters, int seconds) {
        return new RouteEdge(id, from, to, meters, seconds, "ROAD", 1.0, true);
    }

    private List<RouteStop> stops(long... ids) {
        return java.util.Arrays.stream(ids)
                .mapToObj(id -> new RouteStop(id, "n" + id))
                .toList();
    }

    private Optional<OptimizedRoute> optimize(RouteGraph graph, List<RouteStop> stops) {
        return planner.planOptimized(graph, stops, TravelMode.DISTANCE, TransportMode.WALK, Map.of());
    }

    @Test
    void 三个点_重排后顺序更优且代价下降_起点不变() {
        RouteGraph graph = graph();
        RoutePlan given = planner.plan(graph, stops(1, 2, 3), TravelMode.DISTANCE,
                TransportMode.WALK, Map.of()).orElseThrow();
        OptimizedRoute optimized = optimize(graph, stops(1, 2, 3)).orElseThrow();

        assertThat(given.distanceMeters()).isEqualTo(200);
        assertThat(optimized.order()).containsExactly(0, 2, 1);
        assertThat(optimized.plan().distanceMeters()).isEqualTo(110);
        assertThat(optimized.plan().distanceMeters()).isLessThan(given.distanceMeters());
        assertThat(optimized.plan().edges()).extracting(RouteEdge::edgeId)
                .containsExactly(12L, 11L);

        // 起点固定为 stops[0]：访问顺序从 0 开始，第一段边从 A 出发
        assertThat(optimized.order().get(0)).isZero();
        assertThat(optimized.plan().steps().get(0).edge().from()).isEqualTo(1L);
    }

    @Test
    void 两个点_重排与给定顺序一致() {
        RouteGraph graph = graph();
        RoutePlan given = planner.plan(graph, stops(1, 3), TravelMode.DISTANCE,
                TransportMode.WALK, Map.of()).orElseThrow();
        OptimizedRoute optimized = optimize(graph, stops(1, 3)).orElseThrow();

        assertThat(optimized.order()).containsExactly(0, 1);
        assertThat(optimized.plan().distanceMeters()).isEqualTo(given.distanceMeters());
        assertThat(optimized.plan().timeSeconds()).isEqualTo(given.timeSeconds());
        assertThat(optimized.plan().edges()).extracting(RouteEdge::edgeId)
                .containsExactlyElementsOf(given.edges().stream().map(RouteEdge::edgeId).toList());
    }

    @Test
    void 某对关键点不可达_整体失败而不是部分结果() {
        // 9 号节点是孤岛：任何一对含它的关键点都不可达，整条路线必须失败
        RouteGraph withIsland = RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C", 9L, "孤岛"),
                List.of(edge(10, 1, 2, 100, 100), edge(11, 2, 3, 100, 100)));
        RouteGraph reachable = RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C"),
                List.of(edge(10, 1, 2, 100, 100), edge(11, 2, 3, 100, 100)));

        assertThat(planner.plan(withIsland, stops(1, 2, 9), TravelMode.DISTANCE,
                TransportMode.WALK, Map.of())).isEmpty();
        assertThat(optimize(withIsland, stops(1, 2, 9))).isEmpty();
        // 对照：图本身可达时能出结果，避免上面的空结果只是图构造错了
        assertThat(optimize(reachable, stops(1, 2, 3))).isPresent();
    }

    @Test
    void 复用两两最短路_每对只求一次_重建不再调用() {
        RouteGraph graph = fourNodeGraph();
        int[] calls = {0};
        Set<String> pairs = new HashSet<>();
        StopOrderOptimizer.LegSource source = (from, to) -> {
            calls[0]++;
            pairs.add(Math.min(from, to) + "-" + Math.max(from, to));
            return planner.plan(graph, stops(from, to), TravelMode.DISTANCE,
                            TransportMode.WALK, Map.of())
                    .map(plan -> new StopOrderOptimizer.Leg(plan.steps(), plan.distanceMeters()));
        };

        Optional<StopOrderOptimizer.OptimizedOrder> result = optimizer.optimize(stops(1, 2, 3, 4), source);

        assertThat(result).isPresent();
        assertThat(result.get().order()).startsWith(0);
        assertThat(result.get().steps()).isNotEmpty();
        // 4 个关键点两两 6 对，各求一次最短路；DP 与重建都只读缓存
        assertThat(calls[0]).isEqualTo(6);
        assertThat(pairs).hasSize(6);
    }
}
