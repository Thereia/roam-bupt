package com.roambupt.service.space.plan;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Dijkstra 实现。无向图，多地点按顺序逐段求解后拼接。
 *
 * <p>状态是 {@link TravelState}（节点 + 走法），不是单纯的节点：同一条边的步行与骑行
 * 是两个不同状态，所以「骑到路口再改步行」可以被单独定价。</p>
 *
 * <p>三种交通方式：WALK 只步行；BIKE 能骑就骑、遇到楼梯/电梯下车推行（不判不可达）；
 * MIXED 两种方式都允许，由代价决定，骑行转步行付一次换乘惩罚。</p>
 *
 * <p>多方案做法：先求最优；再逐条禁用最优路径上的边重算，去重后取前 limit 条。
 * 不做 k 短路算法——这个规模下禁边重算足够，且更容易解释。</p>
 */
@Component
public class DijkstraRoutePlanner implements RoutePlanner {

    private static final double DEFAULT_FACTOR = 1.0;
    /** 骑行按步行耗时的一半计。 */
    private static final double BIKE_TIME_FACTOR = 0.5;
    /** 骑行中遇到不可骑行的边：不打折 + 一次固定惩罚，相当于「下车推行」。 */
    private static final int DISMOUNT_PENALTY_SECONDS = 60;
    /** 混合模式里骑行换步行的一次性惩罚：避免为省时间反复上下车。 */
    private static final int BIKE_TO_WALK_SWITCH_PENALTY_SECONDS = 60;

    @Override
    public Optional<RoutePlan> plan(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                                    TransportMode transportMode, Map<Long, Double> edgeFactors) {
        return planAvoiding(graph, stops, mode, transportMode, edgeFactors, Set.of());
    }

    @Override
    public List<RoutePlan> alternatives(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                                        TransportMode transportMode, Map<Long, Double> edgeFactors,
                                        int limit) {
        if (limit <= 0) {
            return List.of();
        }
        List<RoutePlan> plans = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        plan(graph, stops, mode, transportMode, edgeFactors).ifPresent(best -> {
            plans.add(best);
            seen.add(signature(best));
        });
        if (plans.isEmpty()) {
            return List.of();
        }

        for (RouteEdge edge : plans.get(0).edges()) {
            if (plans.size() >= limit) {
                break;
            }
            Set<Long> banned = new HashSet<>();
            banned.add(edge.edgeId());
            planAvoiding(graph, stops, mode, transportMode, edgeFactors, banned).ifPresent(candidate -> {
                if (seen.add(signature(candidate))) {
                    plans.add(candidate);
                }
            });
        }

        plans.sort(Comparator.comparingDouble(p -> totalWeight(p, mode, transportMode, edgeFactors)));
        return plans.size() > limit ? plans.subList(0, limit) : plans;
    }

    @Override
    public double weightOf(RouteEdge edge, TravelMode mode, TransportMode transportMode,
                           LegMode currentMode, LegMode nextMode, Map<Long, Double> edgeFactors) {
        if (mode == TravelMode.DISTANCE) {
            // 距离口径下交通方式只决定分段标注，不改变权重公式。
            return edge.distanceMeters();
        }
        double factor = edgeFactors.getOrDefault(edge.edgeId(), DEFAULT_FACTOR);
        double time = edge.timeSeconds() * edge.congestionFactor() * factor;

        if (transportMode == TransportMode.BIKE) {
            // 骑行模式下走法由路面决定：能骑就骑，不能骑就推行（不打折 + 固定惩罚）。
            return nextMode == LegMode.BIKE ? time * BIKE_TIME_FACTOR : time + DISMOUNT_PENALTY_SECONDS;
        }

        double cost = nextMode == LegMode.BIKE ? time * BIKE_TIME_FACTOR : time;
        if (currentMode == LegMode.BIKE && nextMode == LegMode.WALK) {
            cost += BIKE_TO_WALK_SWITCH_PENALTY_SECONDS;
        }
        return cost;
    }

    private Optional<RoutePlan> planAvoiding(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                                             TransportMode transportMode, Map<Long, Double> edgeFactors,
                                             Set<Long> banned) {
        if (stops == null || stops.size() < 2) {
            return Optional.empty();
        }
        List<RouteStep> steps = new ArrayList<>();
        for (int i = 0; i < stops.size() - 1; i++) {
            Optional<List<RouteStep>> leg = shortestPath(graph, stops.get(i).nodeId(),
                    stops.get(i + 1).nodeId(), mode, transportMode, edgeFactors, banned);
            if (leg.isEmpty()) {
                return Optional.empty();
            }
            steps.addAll(leg.get());
        }
        return Optional.of(summarize(steps, edgeFactors));
    }

    private Optional<List<RouteStep>> shortestPath(RouteGraph graph, long from, long to,
                                                   TravelMode mode, TransportMode transportMode,
                                                   Map<Long, Double> edgeFactors, Set<Long> banned) {
        if (from == to) {
            return Optional.of(List.of());
        }
        if (!graph.contains(from) || !graph.contains(to)) {
            return Optional.empty();
        }

        Map<TravelState, Double> dist = new HashMap<>();
        Map<TravelState, TravelState> previous = new HashMap<>();
        Map<TravelState, RouteEdge> previousEdge = new HashMap<>();
        PriorityQueue<StateCost> queue = new PriorityQueue<>(Comparator.comparingDouble(StateCost::cost));
        Set<TravelState> settled = new HashSet<>();

        for (LegMode startMode : startModes(transportMode)) {
            TravelState start = new TravelState(from, startMode);
            dist.put(start, 0.0);
            queue.add(new StateCost(start, 0.0));
        }

        TravelState target = null;
        while (!queue.isEmpty()) {
            StateCost head = queue.poll();
            TravelState state = head.state();
            if (settled.contains(state) || head.cost() > dist.getOrDefault(state, Double.MAX_VALUE)) {
                continue;
            }
            settled.add(state);
            if (state.nodeId() == to) {
                // 队列按代价有序，第一个弹出的终点状态就是最优的（MIXED 下会自动比较两种走法）。
                target = state;
                break;
            }
            for (RouteEdge edge : graph.edgesFrom(state.nodeId())) {
                if (banned.contains(edge.edgeId())) {
                    continue;
                }
                long next = edge.from() == state.nodeId() ? edge.to() : edge.from();
                for (LegMode nextMode : nextModes(transportMode, edge)) {
                    double candidate = head.cost()
                            + weightOf(edge, mode, transportMode, state.mode(), nextMode, edgeFactors);
                    TravelState nextState = new TravelState(next, nextMode);
                    Double known = dist.get(nextState);
                    if (known == null || candidate < known) {
                        dist.put(nextState, candidate);
                        previous.put(nextState, state);
                        previousEdge.put(nextState, edge);
                        queue.add(new StateCost(nextState, candidate));
                    }
                }
            }
        }

        if (target == null) {
            return Optional.empty();
        }
        List<RouteStep> path = new ArrayList<>();
        TravelState cursor = target;
        while (previous.containsKey(cursor)) {
            RouteEdge edge = previousEdge.get(cursor);
            if (edge == null) {
                return Optional.empty();
            }
            path.add(new RouteStep(edge, cursor.mode()));
            cursor = previous.get(cursor);
        }
        if (cursor.nodeId() != from) {
            return Optional.empty();
        }
        java.util.Collections.reverse(path);
        return Optional.of(path);
    }

    private List<LegMode> startModes(TransportMode transportMode) {
        return switch (transportMode) {
            case WALK -> List.of(LegMode.WALK);
            case BIKE -> List.of(LegMode.BIKE);
            case MIXED -> List.of(LegMode.WALK, LegMode.BIKE);
        };
    }

    /**
     * 这条边允许的走法。步行永远允许；只有 bike_allowed 才是骑行边。
     * BIKE 偏好下走法由路面强制：骑行边骑车，不可骑行边下车推行（仍然可达）；
     * WALK / MIXED 下不可骑行边只能步行。
     */
    private List<LegMode> nextModes(TransportMode transportMode, RouteEdge edge) {
        return switch (transportMode) {
            case WALK -> List.of(LegMode.WALK);
            case BIKE -> edge.bikeAllowed() ? List.of(LegMode.BIKE) : List.of(LegMode.WALK);
            case MIXED -> edge.bikeAllowed()
                    ? List.of(LegMode.WALK, LegMode.BIKE)
                    : List.of(LegMode.WALK);
        };
    }

    private RoutePlan summarize(List<RouteStep> steps, Map<Long, Double> edgeFactors) {
        int distance = 0;
        double time = 0;
        double maxCongestion = DEFAULT_FACTOR;
        for (RouteStep step : steps) {
            RouteEdge edge = step.edge();
            distance += edge.distanceMeters();
            time += step.mode() == LegMode.BIKE ? edge.timeSeconds() * BIKE_TIME_FACTOR : edge.timeSeconds();
            maxCongestion = Math.max(maxCongestion, edgeFactors.getOrDefault(edge.edgeId(), DEFAULT_FACTOR));
        }
        return new RoutePlan(List.copyOf(steps), distance, (int) Math.round(time), maxCongestion);
    }

    private double totalWeight(RoutePlan plan, TravelMode mode, TransportMode transportMode,
                               Map<Long, Double> edgeFactors) {
        double total = 0;
        LegMode previousMode = plan.steps().isEmpty() ? LegMode.WALK : plan.steps().get(0).mode();
        for (RouteStep step : plan.steps()) {
            total += weightOf(step.edge(), mode, transportMode, previousMode, step.mode(), edgeFactors);
            previousMode = step.mode();
        }
        return total;
    }

    private String signature(RoutePlan plan) {
        return plan.edges().stream().map(edge -> String.valueOf(edge.edgeId()))
                .reduce("", (a, b) -> a + "-" + b);
    }

    private record StateCost(TravelState state, double cost) {
    }
}
