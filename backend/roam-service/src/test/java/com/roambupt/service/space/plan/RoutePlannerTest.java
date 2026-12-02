package com.roambupt.service.space.plan;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RoutePlanner 的行为规格：纯函数，只吃图和数据。
 *
 * <p>小图（A=1, B=2, C=3, D=4）：
 * A-B 100m/100s，B-D 100m/100s，A-C 300m/300s，C-D 300m/300s，B-C 50m/500s（近但慢）</p>
 */
class RoutePlannerTest {

    private final RoutePlanner planner = new DijkstraRoutePlanner();

    private RouteGraph graph() {
        return RouteGraph.of(
                Map.of(1L, "A", 2L, "B", 3L, "C", 4L, "D", 5L, "孤岛"),
                List.of(
                        edge(10, 1, 2, 100, 100),
                        edge(11, 2, 4, 100, 100),
                        edge(12, 1, 3, 300, 300),
                        edge(13, 3, 4, 300, 300),
                        edge(14, 2, 3, 50, 500)));
    }

    private RouteEdge edge(long id, long from, long to, int meters, int seconds) {
        return edge(id, from, to, meters, seconds, true);
    }

    private RouteEdge edge(long id, long from, long to, int meters, int seconds, boolean bikeAllowed) {
        return edge(id, from, to, meters, seconds, bikeAllowed, "ROAD");
    }

    private RouteEdge edge(long id, long from, long to, int meters, int seconds,
                           boolean bikeAllowed, String edgeType) {
        return new RouteEdge(id, from, to, meters, seconds, edgeType, 1.0, bikeAllowed);
    }

    private List<RouteStop> stops(long... ids) {
        return java.util.Arrays.stream(ids)
                .mapToObj(id -> new RouteStop(id, "n" + id))
                .toList();
    }

    @Test
    void 按距离_选总距离最短的路() {
        Optional<RoutePlan> plan = planner.plan(graph(), stops(1, 4), TravelMode.DISTANCE,
                TransportMode.WALK, Map.of());

        assertThat(plan).isPresent();
        assertThat(plan.get().distanceMeters()).isEqualTo(200);
        assertThat(plan.get().edges()).extracting(RouteEdge::edgeId).containsExactly(10L, 11L);
    }

    @Test
    void 按时间_近但慢的边不会被选中() {
        // B-C 只有 50 米，但要 500 秒；时间权重下应走 A-B-D
        Optional<RoutePlan> plan = planner.plan(graph(), stops(1, 4), TravelMode.TIME,
                TransportMode.WALK, Map.of());

        assertThat(plan).isPresent();
        assertThat(plan.get().timeSeconds()).isEqualTo(200);
        assertThat(plan.get().edges()).extracting(RouteEdge::edgeId).containsExactly(10L, 11L);
    }

    @Test
    void 拥挤度放大后_绕开原本最快的路() {
        // B-D 的拥挤系数 ×5：100 + 500 = 600 秒，A-C-D 仍是 600，故改为验证 ×10
        Optional<RoutePlan> plan = planner.plan(graph(), stops(1, 4), TravelMode.TIME,
                TransportMode.WALK, Map.of(11L, 10.0));

        assertThat(plan).isPresent();
        assertThat(plan.get().edges()).extracting(RouteEdge::edgeId).containsExactly(12L, 13L);
        assertThat(plan.get().timeSeconds()).isEqualTo(600);
    }

    @Test
    void 多个地点_按顺序串成多段() {
        Optional<RoutePlan> plan = planner.plan(graph(), stops(1, 2, 4), TravelMode.TIME,
                TransportMode.WALK, Map.of());

        assertThat(plan).isPresent();
        assertThat(plan.get().edges()).extracting(RouteEdge::edgeId).containsExactly(10L, 11L);
        assertThat(plan.get().distanceMeters()).isEqualTo(200);
    }

    @Test
    void 不连通_返回空() {
        Optional<RoutePlan> plan = planner.plan(graph(), stops(1, 5), TravelMode.TIME,
                TransportMode.WALK, Map.of());

        assertThat(plan).isEmpty();
    }

    @Test
    void 备选方案_禁掉最优路径的第一条边后给出绕行() {
        List<RoutePlan> plans = planner.alternatives(graph(), stops(1, 4), TravelMode.TIME,
                TransportMode.WALK, Map.of(), 3);

        assertThat(plans).hasSizeGreaterThanOrEqualTo(2);
        assertThat(plans.get(0).edges()).extracting(RouteEdge::edgeId).containsExactly(10L, 11L);
        assertThat(plans.stream().map(p -> p.edges().stream().map(RouteEdge::edgeId).toList()))
                .contains(List.of(12L, 13L));
    }

    @Test
    void 权重计算_混合模式用时间乘拥挤系数() {
        RouteEdge e = edge(20, 1, 2, 200, 100);
        assertThat(planner.weightOf(e, TravelMode.DISTANCE, TransportMode.MIXED,
                LegMode.WALK, LegMode.WALK, Map.of())).isEqualTo(200.0);
        assertThat(planner.weightOf(e, TravelMode.TIME, TransportMode.MIXED,
                LegMode.WALK, LegMode.WALK, Map.of())).isEqualTo(100.0);
        assertThat(planner.weightOf(e, TravelMode.MIXED, TransportMode.MIXED,
                LegMode.WALK, LegMode.WALK, Map.of(20L, 2.0))).isEqualTo(200.0);
    }

    @Test
    void 骑行_时间权重是步行的一半() {
        RouteEdge e = edge(30, 1, 2, 100, 100, true);

        assertThat(planner.weightOf(e, TravelMode.TIME, TransportMode.WALK,
                LegMode.WALK, LegMode.WALK, Map.of())).isEqualTo(100.0);
        assertThat(planner.weightOf(e, TravelMode.TIME, TransportMode.BIKE,
                LegMode.BIKE, LegMode.BIKE, Map.of())).isEqualTo(50.0);
    }

    @Test
    void 骑行_同一段路比步行快() {
        RouteGraph g = RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C"),
                List.of(edge(40, 1, 2, 100, 100, true),
                        edge(41, 2, 3, 100, 100, true)));

        RoutePlan walk = planner.plan(g, stops(1, 3), TravelMode.TIME, TransportMode.WALK, Map.of())
                .orElseThrow();
        RoutePlan bike = planner.plan(g, stops(1, 3), TravelMode.TIME, TransportMode.BIKE, Map.of())
                .orElseThrow();

        assertThat(walk.timeSeconds()).isEqualTo(200);
        assertThat(bike.timeSeconds()).isEqualTo(100);
        assertThat(bike.steps()).extracting(RouteStep::mode).containsOnly(LegMode.BIKE);
    }

    @Test
    void 骑行_遇到电梯下车推行_仍然可达且该段标步行() {
        // 电梯不可骑行：不判不可达，按「步行时间 + 固定推行惩罚」计价，分段标 WALK
        RouteEdge elevator = edge(50, 1, 2, 10, 100, false, "ELEVATOR");
        RouteGraph g = RouteGraph.of(Map.of(1L, "A", 2L, "B"), List.of(elevator));

        Optional<RoutePlan> plan = planner.plan(g, stops(1, 2), TravelMode.TIME,
                TransportMode.BIKE, Map.of());

        assertThat(plan).isPresent();
        assertThat(plan.get().steps()).extracting(RouteStep::mode).containsExactly(LegMode.WALK);
        assertThat(plan.get().timeSeconds()).isEqualTo(100);
        assertThat(planner.weightOf(elevator, TravelMode.TIME, TransportMode.BIKE,
                LegMode.BIKE, LegMode.WALK, Map.of())).isEqualTo(160.0);
        assertThat(planner.weightOf(elevator, TravelMode.TIME, TransportMode.BIKE,
                LegMode.WALK, LegMode.WALK, Map.of())).isEqualTo(160.0);
    }

    /**
     * A-B-C 全可骑行，各 300 秒；A-D 300 秒可骑行，D-C 80 秒不可骑行。
     * 纯骑行 150+150 = 300；先骑 A-D（150）再走 D-C（80+60）= 290，混合模式应选后者并留下一次换乘。
     * 全程步行要 380 秒，也说明换乘惩罚之外确实选了骑行。
     */
    @Test
    void 混合_允许中途从骑行切到步行() {
        RouteGraph g = RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C", 4L, "D"),
                List.of(edge(20, 1, 2, 100, 300, true),
                        edge(21, 2, 3, 100, 300, true),
                        edge(22, 1, 4, 100, 300, true),
                        edge(23, 4, 3, 100, 80, false)));

        Optional<RoutePlan> plan = planner.plan(g, stops(1, 3), TravelMode.TIME,
                TransportMode.MIXED, Map.of());

        assertThat(plan).isPresent();
        assertThat(plan.get().edges()).extracting(RouteEdge::edgeId).containsExactly(22L, 23L);
        assertThat(plan.get().steps()).extracting(RouteStep::mode)
                .containsExactly(LegMode.BIKE, LegMode.WALK);
    }

    /**
     * 两条路：纯骑行 A-B-C = 50+50 = 100 秒；换乘 A-D-C = 50 + (40 + 60) = 150 秒。
     * 换乘路线的边权本身更便宜（90），是 60 秒换乘惩罚让它不划算——应走纯骑行。
     */
    @Test
    void 切换惩罚_让换乘路线不再划算() {
        RouteGraph g = RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C", 4L, "D"),
                List.of(edge(20, 1, 2, 100, 100, true),
                        edge(21, 2, 3, 100, 100, true),
                        edge(22, 1, 4, 100, 100, true),
                        edge(23, 4, 3, 100, 40, false)));
        RouteEdge stair = g.edgesFrom(4).stream()
                .filter(edge -> edge.edgeId() == 23L).findFirst().orElseThrow();

        Optional<RoutePlan> plan = planner.plan(g, stops(1, 3), TravelMode.TIME,
                TransportMode.MIXED, Map.of());

        assertThat(plan).isPresent();
        assertThat(plan.get().steps()).extracting(RouteStep::mode)
                .containsOnly(LegMode.BIKE);
        assertThat(planner.weightOf(stair, TravelMode.TIME, TransportMode.MIXED,
                LegMode.BIKE, LegMode.WALK, Map.of())).isEqualTo(100.0);
        assertThat(planner.weightOf(stair, TravelMode.TIME, TransportMode.MIXED,
                LegMode.WALK, LegMode.WALK, Map.of())).isEqualTo(40.0);
    }

    @Test
    void 最短距离_骑行按路面分段而不判不可达() {
        RouteGraph g = RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C"),
                List.of(edge(30, 1, 2, 100, 100, true),
                        edge(31, 2, 3, 10, 600, false),
                        edge(32, 1, 3, 300, 300, true)));

        // 不可骑行的那段只是下车推行，距离口径下仍然选 110 米的路
        Optional<RoutePlan> plan = planner.plan(g, stops(1, 3), TravelMode.DISTANCE,
                TransportMode.BIKE, Map.of());

        assertThat(plan).isPresent();
        assertThat(plan.get().edges()).extracting(RouteEdge::edgeId).containsExactly(30L, 31L);
        assertThat(plan.get().steps()).extracting(RouteStep::mode)
                .containsExactly(LegMode.BIKE, LegMode.WALK);
    }
}
