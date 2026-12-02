package com.roambupt.service.space.plan;

/**
 * 路径中的一步：一条边 + 走法 + 按走法折算后的耗时。
 *
 * <p>骑行按 0.5 倍折算（不可骑行边下车推行的段是 WALK，不打折）；分段与总耗时都从
 * 这个字段推导，保证「Σ 分段耗时 == 总耗时」，不再各算一套。</p>
 */
public record RouteStep(RouteEdge edge, LegMode mode, int timeSeconds) {
}
