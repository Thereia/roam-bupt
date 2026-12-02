package com.roambupt.service.space.service.impl;

import com.roambupt.api.model.dto.RouteQuery;
import com.roambupt.api.model.dto.RouteStopRequest;
import com.roambupt.api.model.vo.RoutePlanVO;
import com.roambupt.api.model.vo.RouteSegmentVO;
import com.roambupt.service.space.graph.RouteGraphProvider;
import com.roambupt.service.space.plan.DijkstraRoutePlanner;
import com.roambupt.service.space.plan.RouteEdge;
import com.roambupt.service.space.plan.RouteGraph;
import com.roambupt.service.space.traffic.TrafficRecorder;
import com.roambupt.service.topic.service.TopicService;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 顺序优化里「反向 leg」的显示：缓存按无向图正反共用，反向段的分段必须按行进方向
 * 从当前节点指向另一端，不能把 fromName/toName 反着写。
 *
 * <p>小图：A-B 100、B-D 30、D-C 30、A-C 10。给定 A→B→C 要 160，重排成 A→C→B 只要 70；
 * B→C 这一段经 D 中转，反向复用时是 C→D→B 两步，能暴露「只倒边不倒序」的问题。</p>
 */
class StopOrderReverseTest {

    private static final long TOPIC_A = 79L;
    private static final long TOPIC_B = 80L;
    private static final long TOPIC_C = 81L;

    private RouteEdge edge(long id, long from, long to, int meters, int seconds) {
        return new RouteEdge(id, from, to, meters, seconds, "ROAD", 1.0, true);
    }

    private SpaceServiceImpl service(RouteGraph graph) {
        RouteGraphProvider provider = new RouteGraphProvider(null, null) {
            @Override
            public RouteGraph graph() {
                return graph;
            }
        };
        TopicService topicService = mock(TopicService.class);
        when(topicService.findNodeId(TOPIC_A)).thenReturn(1L);
        when(topicService.findNodeId(TOPIC_B)).thenReturn(2L);
        when(topicService.findNodeId(TOPIC_C)).thenReturn(3L);
        TrafficRecorder trafficRecorder = new TrafficRecorder() {
            @Override
            public void record(Collection<Long> edgeIds) {
                // 纯寻路测试不关心拥挤度
            }

            @Override
            public Map<Long, Double> factors(Collection<Long> edgeIds) {
                return Map.of();
            }
        };
        return new SpaceServiceImpl(provider, new DijkstraRoutePlanner(), trafficRecorder,
                topicService, null, null);
    }

    @Test
    void 重排用到反向leg_分段名称仍按行进方向显示() {
        RouteGraph graph = RouteGraph.of(Map.of(1L, "A", 2L, "B", 3L, "C", 4L, "D"),
                List.of(edge(10, 1, 2, 100, 100),
                        edge(11, 2, 4, 30, 30),
                        edge(12, 4, 3, 30, 30),
                        edge(13, 1, 3, 10, 10)));

        RoutePlanVO plan = service(graph).plan(new RouteQuery(
                List.of(new RouteStopRequest(TOPIC_A), new RouteStopRequest(TOPIC_B),
                        new RouteStopRequest(TOPIC_C)),
                "DISTANCE", "WALK", "OPTIMIZED")).orElseThrow();

        // 起点固定 A，顺序 A→C→B；最后一段 C→B 是缓存里 B→C 的反向复用，含 C→D→B 两步
        assertThat(plan.orderedTopicIds()).containsExactly(TOPIC_A, TOPIC_C, TOPIC_B);
        assertThat(plan.nodeIds()).containsExactly(1L, 3L, 4L, 2L);
        assertThat(plan.segments()).extracting(RouteSegmentVO::fromName)
                .containsExactly("A", "C", "D");
        assertThat(plan.segments()).extracting(RouteSegmentVO::toName)
                .containsExactly("C", "D", "B");
    }
}
