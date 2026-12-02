package com.roambupt.service.space.plan;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 寻路：纯函数，不读库、不读 Redis、不打日志。
 *
 * <p>两个维度独立：TravelMode 是代价口径（按距离 / 按时间），TransportMode 是交通方式
 * （步行 / 骑行 / 允许混用）。</p>
 *
 * @param edgeFactors edgeId → 动态拥挤系数（缺失按 1.0）
 */
public interface RoutePlanner {

    Optional<RoutePlan> plan(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                             TransportMode transportMode, Map<Long, Double> edgeFactors);

    List<RoutePlan> alternatives(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                                 TransportMode transportMode, Map<Long, Double> edgeFactors, int limit);

    /**
     * 一条边从 currentMode 切到 nextMode 时的权重。
     * DISTANCE 口径下只算距离，交通方式只影响能否通行；TIME / MIXED 下按时间并计换乘惩罚。
     */
    double weightOf(RouteEdge edge, TravelMode mode, LegMode currentMode, LegMode nextMode,
                    Map<Long, Double> edgeFactors);
}
