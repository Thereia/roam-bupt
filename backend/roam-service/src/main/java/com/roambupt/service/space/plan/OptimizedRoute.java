package com.roambupt.service.space.plan;

import java.util.List;

/**
 * 重排后的方案：串好的整条路线 + 访问顺序（原 stops 下标，0 是固定起点）。
 */
public record OptimizedRoute(RoutePlan plan, List<Integer> order) {
}
