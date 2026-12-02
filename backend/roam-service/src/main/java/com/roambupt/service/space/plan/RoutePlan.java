package com.roambupt.service.space.plan;

import java.util.List;

/**
 * 一条完整方案：按顺序的步（边 + 走法）+ 汇总值。
 *
 * <p>timeSeconds 是按实际走法折算的预计耗时（骑行按 0.5 倍走行时间），
 * 不含换乘惩罚——惩罚是算法里的劝退项，不是真的等待时间。</p>
 */
public record RoutePlan(List<RouteStep> steps, int distanceMeters, int timeSeconds,
                        double maxCongestion) {

    /** 只取边，便于禁边重算与拥挤度记录。 */
    public List<RouteEdge> edges() {
        return steps.stream().map(RouteStep::edge).toList();
    }
}
