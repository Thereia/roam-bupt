package com.roambupt.service.space.plan;

/**
 * 交通方式偏好（请求维度）。
 *
 * <p>与 {@link TravelMode}（代价口径，DISTANCE / TIME / MIXED）是两个独立维度：
 * 一个决定「怎么比较路线」，一个决定「这一段怎么走」。</p>
 */
public enum TransportMode {
    /** 只用步行；忽略 bike_allowed。 */
    WALK,
    /** 要求全程可骑行；遇到不可骑行的边即视为不可达。 */
    BIKE,
    /** 同一张图里步行与骑行都能选，由算法按代价决定，允许中途换乘。 */
    MIXED
}
