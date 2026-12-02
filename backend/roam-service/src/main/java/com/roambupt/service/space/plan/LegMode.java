package com.roambupt.service.space.plan;

/** 一段路实际采用的走法。Dijkstra 的状态（节点 + 走法）用它区分同一条边的两种走法。 */
public enum LegMode {
    WALK,
    BIKE
}
