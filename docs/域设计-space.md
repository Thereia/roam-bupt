# 域设计：space（路线与拥挤度）

> 状态与验收见 [实现清单](实现清单.md)；本文只写调用关系、接口、数据、协调与失败语义。

> 范围：路网数据、寻路算法、多地点串联、拥挤度记录与衰减、路线接口。
> 不含：逐转向导航、实时 GPS、底图配准、室内楼层。

## 1. 调用关系

```
RouteController
 ├─ POST /api/v1/nav/route        → SpaceService.plan(request)
 ├─ POST /api/v1/nav/routes       → SpaceService.alternatives(request)
 └─ GET  /posts/{id}/route        → PostRouteService.routeOfPost(postId)

SpaceServiceImpl
 ├─ RouteGraphProvider.load()          读 route_node / route_edge，进程内缓存
 ├─ RoutePlanner.plan(graph, stops, 代价口径, 交通方式)   纯函数，无 Spring 依赖
 ├─ RouteTrafficRecorder.record(path)   Redis 分钟桶，失败不影响返回
 └─ TtlCache                           同起终点、同口径、同交通方式的短缓存（60s）

PostRouteService
 ├─ PostTopicQuery.listByPost(postId)   取有序地点（post 域提供）
 ├─ TopicQuery.findNodeId(topicId)      地点 → 图入口节点（topic 域提供）
 └─ SpaceService.plan(...)              每两个相邻地点算一段
```

## 2. 接口签名

```java
// API 层（roam-api）
public record RouteStopRequest(Long topicId) {}
public record RouteQuery(List<RouteStopRequest> stops, String mode, String travelMode, String order) {}
// mode: DISTANCE/TIME/MIXED（代价口径）；travelMode: WALK/BIKE/MIXED（交通方式），均缺省 MIXED
// order: GIVEN（缺省，按给定顺序）/ OPTIMIZED（按最短路重排访问顺序）
public record RouteSegmentVO(String fromName, String toName, int distanceMeters, int timeSeconds,
                             double congestion, String edgeType, String travelMode) {}
public record RoutePlanVO(List<RouteSegmentVO> segments, int totalDistanceMeters,
                          int totalTimeSeconds, List<Long> nodeIds, double maxCongestion,
                          List<Long> orderedTopicIds) {}
public record RouteResponse(List<RoutePlanVO> plans) {}

// service 层
public record RouteStop(long nodeId, String name) {}
public record RouteEdge(long edgeId, long from, long to, int distanceMeters, int timeSeconds,
                        String edgeType, double congestionFactor, boolean bikeAllowed) {}
public record RouteGraph(Map<Long, String> names, Map<Long, List<RouteEdge>> adjacency) {}
public record RouteStep(RouteEdge edge, LegMode mode, int timeSeconds) {}
public record RoutePlan(List<RouteStep> steps, int distanceMeters, int timeSeconds, double maxCongestion) {}
public record OptimizedRoute(RoutePlan plan, List<Integer> order) {}   // order 是原 stops 下标

public enum TravelMode { DISTANCE, TIME, MIXED }   // 代价口径
public enum TransportMode { WALK, BIKE, MIXED }    // 请求的交通方式
public enum LegMode { WALK, BIKE }                  // 一段路实际怎么走
public enum StopOrder { GIVEN, OPTIMIZED }          // 访问顺序
public record TravelState(long nodeId, LegMode mode) {}

public interface RoutePlanner {
    Optional<RoutePlan> plan(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                             TransportMode transportMode, Map<Long, Double> edgeFactors);
    Optional<OptimizedRoute> planOptimized(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                                           TransportMode transportMode, Map<Long, Double> edgeFactors);
    List<RoutePlan> alternatives(RouteGraph graph, List<RouteStop> stops, TravelMode mode,
                                 TransportMode transportMode, Map<Long, Double> edgeFactors, int limit);
    double weightOf(RouteEdge edge, TravelMode mode, TransportMode transportMode,
                    LegMode currentMode, LegMode nextMode, Map<Long, Double> edgeFactors);
}

// 顺序优化（纯函数，无 Spring 依赖）
public final class StopOrderOptimizer {
    public record Leg(List<RouteStep> steps, double cost) {}
    public record OptimizedOrder(List<RouteStep> steps, List<Integer> order) {}
    @FunctionalInterface public interface LegSource { Optional<Leg> find(long from, long to); }
    Optional<OptimizedOrder> optimize(List<RouteStop> stops, LegSource legSource);
}
```


`RoutePlanner` 是纯函数：入参是图和数据，出参是路径，不读库、不读 Redis、不打日志。测试时直接构造小图。

## 3. 数据与字段

- `route_node`：`node_id, name, type, x_ratio, y_ratio, poi_category, enabled`
  （原 `building_id`/`floor` 只用于区分室内外，室内子图删除后由 016 一并去列）
- `route_edge`：`edge_id, from_node_id, to_node_id, distance_meters, time_seconds, edge_type, bike_allowed, congestion_factor, enabled`
- `bike_allowed` 由 Liquibase `014_route_bike_allowed.xml` 按**路面属性**重设：`ROAD=1`；
  室内子图（含 STAIR/ELEVATOR）已由 `015_drop_indoor_nodes.xml` 整体删除，现图里只剩 ROAD。
  原始标注只给长路段打了可骑，几米长的地点↔路口连接边是 0，会把骑行网络切碎，属于数据缺陷。
- 静态数据由 CSV 灌入（`docs/数据导出说明.md`），**不建 route 表**，路线每次现算。
- 导入后实测：372 节点 / 446 边，145 个 DESTINATION 全部能对上 `topic`；有 **1 个孤立 INTERSECTION**（无任何边），寻路时自然用不到，暂不处理。
- Redis：每分钟一个 Hash 桶 `roam:traffic:{yyyyMMddHHmm}`，边 id 作 field，整桶 TTL = 窗口 + 1 分钟；
  写入用一次 pipeline 发 `HINCRBY × 边数 + EXPIRE × 1`，读取用一次 `HMGET`；缓存 key `roam:route:{mode}:{from}-{to}:{stopsHash}`，TTL 60 秒。

**拥挤度怎么算**（不落库，读时现算）：

```
u = 窗口内该边被请求次数 / 窗口内最忙边的请求次数     // 0..1，归一化
factor = 1 + K * u / (1 - u)                      // 排队论 M/M/1 形态，K 默认 1.0
边权 = time_seconds * factor                       // MIXED / TIME 模式
```

`u = 0` 时 factor = 1（不放大）；`u` 越接近 1，放大越快，最忙的边会明显变慢，方案自然绕开。
窗口默认 5 分钟，与 TTL 一致；`K` 与窗口都放配置，不写死。

## 4. 交通方式

`TravelMode`（DISTANCE / TIME / MIXED）和 `TransportMode`（WALK / BIKE / MIXED）是**两个独立维度**，可以自由组合：

| 维度 | 回答的问题 | 取值 |
|---|---|---|
| `TravelMode` | 拿什么比较两条路 | 距离 / 时间（计拥挤度） |
| `TransportMode` | 允许怎么走 | 只步行 / 只骑行 / 允许混用 |

请求用 `travelMode` 表达交通方式，缺省 `MIXED`；与 `mode` 各自解析、各自校验，非法值同样是 `4001`。

**状态空间**。Dijkstra 的状态从 `nodeId` 扩成 `TravelState(nodeId, LegMode)`：同一条边在步行和骑行下是两个不同状态，
所以「骑到路口再改步行」可以被单独计价，而不会把两种走法混成一个节点距离。

**每条边允许的走法**：

- 步行永远允许；`route_edge.bike_allowed = 1` 的边才允许骑行；
- `WALK`：只保留步行；
- `BIKE`：走法由路面唯一确定——可骑行边骑，不可骑行边**下车推行**，仍然可达（当前路网全部是 ROAD，这条分支留给以后接入的不可骑行路段）；
- `MIXED`：可骑行边两种走法都保留，由代价选；不可骑行边只能步行。

**代价**（`factor` = 动态拥挤系数，缺失按 1.0）：

```
DISTANCE 口径：边权 = distance_meters（交通方式只决定分段标注）

TIME / MIXED 口径：基础时间 = time_seconds × edge.congestion_factor × factor
  MIXED：骑行 × BIKE_TIME_FACTOR(0.5)；若上一步是 BIKE、这一步是 WALK，再 + 60 秒换乘惩罚
  BIKE ：可骑行边 × 0.5；不可骑行边按步行时间（不打折）再 + DISMOUNT_PENALTY_SECONDS(60) 推行惩罚
```

`DISTANCE` 口径下的取舍：交通方式只决定走法与分段标注，**不改权重公式**（距离就是距离，不把秒数惩罚折算成米）。
代价是「最短 + 骑行」可能比「最短 + 混合」更绕远；要按时间比较就应改用 `TIME`，口径由调用方选。

**两种惩罚不是一回事**：`MIXED` 的 60 秒是「骑→走」换乘事件的一次性惩罚，避免反复上下车；
`BIKE` 的 60 秒是**每段不可骑行边**的推行成本（不打 0.5 折 + 固定惩罚），所以能骑就骑。
两者都只影响寻路权重，不计入 `RoutePlan.timeSeconds`。

**分段标注**。`RouteSegmentVO.travelMode` 写这一段实际采用的 `WALK` / `BIKE`；`RoutePlan.timeSeconds` 按实际走法折算
（骑行按 0.5 倍）。折算后的耗时落在 `RouteStep.timeSeconds` 上，**分段与总计都从它加总**，
所以恒有「Σ `segments[].timeSeconds` == `totalTimeSeconds`」（逐步四舍五入，差 1 秒以内只可能是取整）。
`BIKE` 下被标成 `WALK` 的段就是「下车推行」段，前端据此显示「推行」。

**失败语义**。`travelMode=BIKE` 不再因不可骑行边失败：所有边都有走法（骑或推行），只有真正不连通 / 地点缺少
`node_id` 才会返回 `404` / `4001`。

## 5. 多目的地顺序优化

请求可带 `order`：

| 取值 | 含义 |
|---|---|
| `GIVEN`（缺省） | 严格按 `stops` 顺序逐段求最短路，与历史行为一致 |
| `OPTIMIZED` | 固定起点 `stops[0]`，其余关键点按最短路代价重排 |

**最短路复用**。先对关键点两两求最短路（无向图，一对只求一次、正反共用；n ≤ 9 时至多
C(9,2) = 36 对），把每对的 `(RouteStep 序列, 代价)` 缓存进一个局部
`Map<Long, Map<Long, Leg>>`。DP 只用缓存里的代价比较，重建路线时也直接取缓存的分段，
**不再重复跑 Dijkstra**。缓存粒度是「一对图节点之间的一整段」，不是单条边。

**DP 状态与转移**（Held-Karp）：

```
dp[mask][last] = 已访问集合 mask、当前停在 last 时的最小代价；bit i 为 1 表示 stops[i] 已访问
初始：dp[1][0] = 0（起点固定为 stops[0]），其余为 +∞
转移：dp[mask | (1<<next)][next] = min(..., dp[mask][last] + cost[last][next])
答案：min(dp[(1<<n)-1][last])，last 自由；回溯 prev 得到访问顺序
复杂度：O(2^n · n²)，n ≤ 9 时即 512 × 81 量级
```

**代价口径与已知近似**。`cost[i][j]` 是 i→j 那一段在 `mode` / `travelMode` 下的 Dijkstra 权重
（与 `weightOf` 一致），每段独立求解后直接相加。**DP 的 cost 不含「上一段结束时的走法 → 下一段起始走法」
的跨段换乘惩罚**：MIXED 的骑行→步行 60 秒惩罚只在段内计算里生效，段与段之间不计。
因此重排结果按拼接后的真实代价重新计算，可能比 DP 预测值略高；n ≤ 9 时每对关键点之间只有一段，
偏差只来自段边界，量级有限，不影响可用性。**先不引入「以 (点, 走法) 为 DP 状态」的二阶状态**：
那会把状态数从 `2^n · n` 乘到 `2^n · n · 2`，收益不足以抵消复杂度。重建出的整条路线仍按实际分段
汇总 `totalDistanceMeters` / `totalTimeSeconds`。

**起点固定**。`stops[0]` 永远是路线起点，不参与重排；`orderedTopicIds[0]` 始终等于入参的第一个地点。
n = 2 时重排与 `GIVEN` 结果一致，只有 n ≥ 3 才可能改变顺序。

**失败语义**。任意一对关键点不可达就整条失败（`404`），不返回部分路线——先校验完两两最短路再进入 DP，
DP 里不会出现缺边的状态。

**响应**。`RoutePlanVO.orderedTopicIds` 是最终访问顺序：`GIVEN` 时等于入参顺序，
`OPTIMIZED` 时是重排后的 topicId 顺序，前端据此显示「实际顺序」。

## 6. 协调

**我从谁拿数据**

- `topic.node_id`：由 topic 域维护，space 只读；地点没有 `node_id` 时不进图，也不参与寻路。
- `post_topic.sort_no`：由 post 域维护，space 只读，用它决定多地点顺序，**不回写**；
  `order=OPTIMIZED` 只在本次请求内重排，不改变帖子里记录的顺序。
- 两个域都通过 `*QueryService` 暴露查询方法，space 不 import 对方的 mapper。

**我给谁提供数据**

- 前端地图页需要：节点坐标（`x_ratio/y_ratio`）、边（用于画线）、方案分段（用于着色）。
- 提供方式：`GET /api/v1/nav/map` 返回精简图（只含 enabled 节点/边），与方案接口分开——图画一次，方案可多次请求。

**时序与幂等**

- 寻路成功 → 异步记录拥挤度；记录失败只打 WARN，**不影响响应**。
- 同一个用户连续点两次“按这条走”，拥挤度会记两次：这是有意的（问路次数就是信号），不做去重。

**跨域失败**

- topic 域不可用（查不到 node_id）→ 该地点按“不支持路线”处理（`4001`），不是 500。
- post 域拿不到帖子 → `404`；帖子没有地点 → `4001`。
- Redis 不可用 → 拥挤度按 0 处理，路线照常返回（降级不报错）。

## 7. 失败语义

| 场景 | 返回 |
|---|---|
| 起点或终点缺少 `node_id` | `4001`「该地点暂不支持路线」 |
| 起终点不连通（与交通方式无关） | `404`「两点之间没有可走的路」 |
| `order=OPTIMIZED` 且任意一对关键点不连通 | `404`（整条失败，不返回部分路线） |
| `stops` 为空或超过 9 个 | `4001` |
| `mode` 不在枚举内 | `4001` |
| `travelMode` 不在枚举内 | `4001`「travelMode 只能是 WALK / BIKE / MIXED」 |
| `order` 不在枚举内 | `4001`「order 只能是 GIVEN / OPTIMIZED」 |
| 帖子没有地点主题 | `4001`「这条帖子没有地点」 |
| 图数据为空 | `503`「路网数据未就绪」 |

## 8. 前端契约

地图页一次拿图、按需拿方案：

```json
// GET /api/v1/nav/map
{ "nodes": [{"id": 12, "name": "教三楼", "x": 0.42, "y": 0.61, "type": "BUILDING"}],
  "edges": [{"from": 12, "to": 15, "type": "WALK", "distance": 180}] }

// POST /api/v1/nav/routes  { "stops": [{"topicId": 79}, {"topicId": 113}],
//                            "mode": "MIXED", "travelMode": "MIXED", "order": "OPTIMIZED" }
{ "plans": [{ "segments": [{"fromName": "教三楼", "toName": "学一食堂",
    "distanceMeters": 420, "timeSeconds": 330, "congestion": 1.4, "travelMode": "BIKE"}],
    "totalDistanceMeters": 420, "totalTimeSeconds": 330, "maxCongestion": 1.4,
    "orderedTopicIds": [79, 113] }] }
```

`x/y` 是底图比例坐标（0–1），前端按**底图实际像素**换算（`x*748, y*1089`），不引入地图 SDK。
底图文件 `frontend/public/map.png` 来自 travel-bupt 的 OSM 截图，节点坐标就是按它标定的，所以直接叠加即可对齐。

## 9. 实测记录（2026-11-21）

- 教三楼（topic 79）→ 学一食堂（topic 113）：`MIXED` 出 12 段，总距离与耗时均为正数。
- 连续请求 6 次后：`maxCongestion = 7.0`，走同一段的系数明显上升；Redis 里当前分钟只有 1 个桶键 `roam:traffic:{yyyyMMddHHmm}`，内含 81 个 field。
- 多方案：`/nav/routes` 返回 1–3 条，按权重排序；禁边重算在真实图上能出不同路径。
- 底图：`/nav/map` 返回 372 节点 / 446 边，前端 SVG 一次画完，方案切换只换高亮折线。
- 帖子路线：post 35（校训石→图书馆→学生食堂）实测 551 米 / 约 7 分钟。

## 10. 测试接缝

| 接缝 | 用例 |
|---|---|
| `RoutePlanner`（纯函数） | 已知小图最短路、绕行方案、权重切换后结果变化、禁边后走次优；骑行半价、同一段骑行快于步行、BIKE 遇电梯下车推行仍可达且标 WALK、MIXED 换乘与换乘惩罚 |
| `StopOrderOptimizer`（纯函数） | 三点重排后代价下降且起点不变、n=2 与 GIVEN 一致、任一关键点对不可达整条失败、4 点只求 6 对最短路且重建不重复调用 |
| `SpaceServiceImpl`（假图 + 假 topic） | 重排用到反向 leg 时分段 `fromName/toName` 仍按行进方向（A→C→B，不能出现反向显示） |
| `RouteTrafficRecorder` | 记录后权重上升、超过窗口后回落 |
| HTTP | `路线_正常_返回分段`、`路线_不连通_404`、`地点无节点_4001`、`帖子路线_按排序串联`；`travelMode` 的 WALK/BIKE/MIXED 与缺省取值；`order` 的 GIVEN / OPTIMIZED / 非法 4001；骑行路线 Σ 分段耗时 == 总耗时 |
