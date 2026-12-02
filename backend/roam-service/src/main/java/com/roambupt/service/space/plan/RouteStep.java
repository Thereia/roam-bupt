package com.roambupt.service.space.plan;

/** 路径中的一步：一条边 + 走法。 */
public record RouteStep(RouteEdge edge, LegMode mode) {
}
