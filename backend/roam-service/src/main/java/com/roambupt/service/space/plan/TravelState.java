package com.roambupt.service.space.plan;

/**
 * Dijkstra 的状态：站在哪个节点 + 这一步用什么方式走。
 *
 * <p>同一条边在两种方式下是两个不同状态，所以「骑行到路口再改步行」能被单独计价。</p>
 */
public record TravelState(long nodeId, LegMode mode) {
}
