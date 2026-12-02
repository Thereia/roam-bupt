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

    /**
     * 多目的地顺序优化：固定起点 {@code stops[0]}，用状态压缩 DP 重排其余关键点。
     * 两两最短路只求一次并复用；任意一对不可达即返回 empty（不返回部分路线）。
     */
    Optional<OptimizedRoute> planOptimized(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                                           TransportMode transportMode, Map<Long, Double> edgeFactors);

    List<RoutePlan> alternatives(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                                 TransportMode transportMode, Map<Long, Double> edgeFactors, int limit);

    /**
     * 一条边从 currentMode 切到 nextMode 时的权重。
     * DISTANCE 口径下只算距离；TIME / MIXED 下按时间，骑行按 0.5 倍，
     * BIKE 遇到不可骑行边按「下车推行」计价，MIXED 的骑行→步行另计换乘惩罚。
     */
    double weightOf(RouteEdge edge, TravelMode mode, TransportMode transportMode,
                    LegMode currentMode, LegMode nextMode, Map<Long, Double> edgeFactors);
}
