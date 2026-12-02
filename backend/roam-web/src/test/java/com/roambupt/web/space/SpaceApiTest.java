package com.roambupt.web.space;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.roambupt.service.post.repository.entity.PostDO;
import com.roambupt.service.post.repository.entity.PostTopicDO;
import com.roambupt.service.post.repository.mapper.PostMapper;
import com.roambupt.service.post.repository.mapper.PostTopicMapper;
import com.roambupt.web.auth.FakeSessionStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 路线接口：用真实路网数据（372 节点 / 446 边）。 */
@SpringBootTest(properties = {
        "roam.auth.login-limit-per-minute=1000",
        "roam.jwt.secret=test-secret-must-be-long-enough-32bytes",
        "roam.post.auto-approve=true",
        "roam.search.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
class SpaceApiTest {

    /** 教三楼 与 学一食堂，两个都有 node_id 且连通。 */
    private static final long TEACHING = 79L;
    private static final long CANTEEN = 113L;
    /** 这两个地点所在的 11211 片区有可骑行路段，用来验证「骑行可达」。 */
    private static final long BIKE_START = 66L;
    private static final long BIKE_END = 73L;

    @TestConfiguration
    static class FakeStoreConfig {
        @Bean
        @Primary
        FakeSessionStore fakeSessionStore() {
            return new FakeSessionStore();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PostMapper postMapper;

    @Autowired
    private PostTopicMapper postTopicMapper;

    private String register(String username) throws Exception {
        String response = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "password", "secret123", "nickname", username))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).at("/data/token").asText();
    }

    private String body(long... topicIds) throws Exception {
        List<Map<String, Object>> stops = java.util.Arrays.stream(topicIds)
                .mapToObj(id -> Map.<String, Object>of("topicId", id))
                .toList();
        return objectMapper.writeValueAsString(Map.of("stops", stops, "mode", "MIXED"));
    }

    private String bodyWithTravelMode(String travelMode, long... topicIds) throws Exception {
        List<Map<String, Object>> stops = java.util.Arrays.stream(topicIds)
                .mapToObj(id -> Map.<String, Object>of("topicId", id))
                .toList();
        return objectMapper.writeValueAsString(Map.of(
                "stops", stops, "mode", "MIXED", "travelMode", travelMode));
    }

    @Test
    void 底图_返回校园路网且不含室内节点() throws Exception {
        // 015 删掉室内子图后：232 个节点、278 条边，全部属于校园路网
        mockMvc.perform(get("/api/v1/nav/map"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nodes.length()").value(org.hamcrest.Matchers.greaterThan(200)))
                .andExpect(jsonPath("$.data.edges.length()").value(org.hamcrest.Matchers.greaterThan(250)))
                .andExpect(jsonPath("$.data.nodes[0].x").value(org.hamcrest.Matchers.greaterThan(0.0)));
    }

    @Test
    void 路线_两个地点_返回分段与总耗时() throws Exception {
        mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(TEACHING, CANTEEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.segments.length()").value(org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.data.totalDistanceMeters").value(org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.data.totalTimeSeconds").value(org.hamcrest.Matchers.greaterThan(0)));
    }

    @Test
    void 路线_只有一个地点_返回4001() throws Exception {
        mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(TEACHING)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001));
    }

    @Test
    void 路线_地点不存在_返回4001() throws Exception {
        mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(TEACHING, 999999L)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001));
    }

    @Test
    void 路线_超过9个地点_返回4001() throws Exception {
        mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(TEACHING, CANTEEN, TEACHING, CANTEEN, TEACHING, CANTEEN,
                                TEACHING, CANTEEN, TEACHING, CANTEEN)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001));
    }

    @Test
    void 两次相同请求_结果一致() throws Exception {
        String first = mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(TEACHING, CANTEEN)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String second = mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(TEACHING, CANTEEN)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var a = objectMapper.readTree(first).at("/data");
        var b = objectMapper.readTree(second).at("/data");
        org.assertj.core.api.Assertions.assertThat(a.get("totalDistanceMeters").asInt())
                .isEqualTo(b.get("totalDistanceMeters").asInt());
        org.assertj.core.api.Assertions.assertThat(a.get("totalTimeSeconds").asInt())
                .isEqualTo(b.get("totalTimeSeconds").asInt());
    }

    @Test
    void 多方案_返回按耗时排序的列表() throws Exception {
        mockMvc.perform(post("/api/v1/nav/routes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(TEACHING, CANTEEN))
                        .param("limit", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.data[0].totalTimeSeconds").value(org.hamcrest.Matchers.greaterThan(0)));
    }

    @Test
    void 帖子路线_按地点顺序串联() throws Exception {
        String token = register("sp_author");
        String createBody = objectMapper.writeValueAsString(Map.of(
                "title", "路线串联测试帖",
                "content", "从教三走到食堂",
                "topics", List.of(Map.of("topicId", TEACHING, "sortNo", 0),
                        Map.of("topicId", CANTEEN, "sortNo", 1))));
        String response = mockMvc.perform(post("/api/v1/posts")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long postId = objectMapper.readTree(response).at("/data/id").asLong();

        mockMvc.perform(get("/api/v1/posts/" + postId + "/route"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nodeIds.length()").value(org.hamcrest.Matchers.greaterThan(1)));
    }

    @Test
    void 帖子路线_没有地点_返回4001() throws Exception {
        // 发帖接口强制至少一个地点，这里直接落一条只有分类的帖子来测这条路
        String categoryBody = mockMvc.perform(get("/api/v1/topics").param("type", "CATEGORY"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long category = objectMapper.readTree(categoryBody).at("/data/list/0/id").asLong();

        PostDO post = new PostDO();
        post.setUserId(1L);
        post.setTitle("只有分类的帖子");
        post.setContent("没有地点");
        post.setStatus("ONLINE");
        post.setHeat(0);
        post.setCreatedTime(java.time.LocalDateTime.now());
        postMapper.insert(post);

        PostTopicDO link = new PostTopicDO();
        link.setPostId(post.getId());
        link.setTopicId(category);
        link.setSortNo(0);
        postTopicMapper.insert(link);

        mockMvc.perform(get("/api/v1/posts/" + post.getId() + "/route"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001));
    }

    @Test
    void 交通方式_步行时每段都标步行() throws Exception {
        mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWithTravelMode("WALK", TEACHING, CANTEEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.segments[*].travelMode")
                        .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("WALK"))));
    }

    @Test
    void 交通方式_骑行时可骑行段标骑行() throws Exception {
        String response = mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWithTravelMode("BIKE", BIKE_START, BIKE_END)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalTimeSeconds").value(org.hamcrest.Matchers.greaterThan(0)))
                .andReturn().getResponse().getContentAsString();
        java.util.Set<String> modes = new java.util.HashSet<>();
        objectMapper.readTree(response).at("/data/segments")
                .forEach(segment -> modes.add(segment.at("/travelMode").asText()));
        org.assertj.core.api.Assertions.assertThat(modes).contains("BIKE");
    }

    @Test
    void 交通方式_骑行经过不可骑行段仍然可达() throws Exception {
        // 教三楼的出边原本不可骑行；现在下车推行即可通过，不再整条判不可达
        mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWithTravelMode("BIKE", TEACHING, CANTEEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.segments.length()").value(org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.data.totalTimeSeconds").value(org.hamcrest.Matchers.greaterThan(0)));
    }

    @Test
    void 交通方式_混合时会出现骑行段() throws Exception {
        String response = mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWithTravelMode("MIXED", TEACHING, CANTEEN)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        java.util.Set<String> modes = new java.util.HashSet<>();
        objectMapper.readTree(response).at("/data/segments")
                .forEach(segment -> modes.add(segment.at("/travelMode").asText()));
        org.assertj.core.api.Assertions.assertThat(modes).contains("BIKE");
    }

    @Test
    void 交通方式_缺省等价于混合() throws Exception {
        String defaultBody = body(TEACHING, CANTEEN);
        String mixedBody = bodyWithTravelMode("MIXED", TEACHING, CANTEEN);
        String withDefault = mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(defaultBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String withMixed = mockMvc.perform(post("/api/v1/nav/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mixedBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(objectMapper.readTree(withDefault).at("/data"))
                .isEqualTo(objectMapper.readTree(withMixed).at("/data"));
        // 缺省走的就是混合：结果里会出现骑行段
        java.util.Set<String> modes = new java.util.HashSet<>();
        objectMapper.readTree(withDefault).at("/data/segments")
                .forEach(segment -> modes.add(segment.at("/travelMode").asText()));
        org.assertj.core.api.Assertions.assertThat(modes).contains("BIKE");
    }
}
