package com.roambupt.api.model.vo;

import java.util.List;

/**
 * 一条完整方案。
 *
 * @param orderedTopicIds 最终访问顺序（topicId）；GIVEN 时等于入参顺序，
 *                        OPTIMIZED 时是重排后的顺序，第一个元素固定为入参第一个地点
 */
public record RoutePlanVO(List<RouteSegmentVO> segments, int totalDistanceMeters,
                          int totalTimeSeconds, List<Long> nodeIds, double maxCongestion,
                          List<Long> orderedTopicIds) {
}
