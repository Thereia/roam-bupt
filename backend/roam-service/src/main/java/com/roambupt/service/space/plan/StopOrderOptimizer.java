package com.roambupt.service.space.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 多目的地访问顺序优化（Held-Karp 状态压缩 DP）。
 *
 * <p>起点固定为 {@code stops[0]}，其余关键点重排，终点自由。先按关键点两两求最短路，
 * 把「分段 + 代价」缓存进局部 Map；DP 只读代价，重建路线时只读缓存的分段，不再跑 Dijkstra。
 * 无向图上一对关键点只求一次、正反共用，n 个点至多 n(n-1)/2 ≤ 36 对。</p>
 *
 * <p>失败语义：任意一对关键点不可达就返回 empty，不返回部分路线。</p>
 */
public final class StopOrderOptimizer {

    /** 两个关键点之间的一段最短路：分段 + 按代价口径算出的权重。 */
    public record Leg(List<RouteStep> steps, double cost) {

        /** 同起终点：空段、零代价。 */
        static Leg empty() {
            return new Leg(List.of(), 0.0);
        }
    }

    /** 求一段最短路；生产实现转发给 Dijkstra。 */
    @FunctionalInterface
    public interface LegSource {
        Optional<Leg> find(long from, long to);
    }

    /** 重排结果：串好的整条路线 + 访问顺序（原 stops 下标）。 */
    public record OptimizedOrder(List<RouteStep> steps, List<Integer> order) {
    }

    private static final double EPSILON = 1e-9;

    /**
     * @param stops     至少两个关键点，第一个是固定起点
     * @param legSource 两两最短路求解器；同一次优化里每对只会被调用一次
     */
    public Optional<OptimizedOrder> optimize(List<RouteStop> stops, LegSource legSource) {
        if (stops == null || stops.size() < 2) {
            return Optional.empty();
        }
        int n = stops.size();

        // 1. 关键点两两最短路：无向图一对求一次，正反共用（n ≤ 9 时至多 36 对）。
        Map<Long, Map<Long, Leg>> legs = new HashMap<>();
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                long from = stops.get(i).nodeId();
                long to = stops.get(j).nodeId();
                if (cached(legs, from, to)) {
                    continue;
                }
                Leg forward;
                if (from == to) {
                    forward = Leg.empty();
                } else {
                    Optional<Leg> found = legSource.find(from, to);
                    if (found.isEmpty()) {
                        return Optional.empty();
                    }
                    forward = found.get();
                }
                put(legs, from, to, forward);
                put(legs, to, from, reverse(forward));
            }
        }

        // 2. Held-Karp：dp[mask][last] = 已访问 mask、当前停在 last 的最小代价；起点固定 0。
        int full = (1 << n) - 1;
        double[][] dp = new double[1 << n][n];
        int[][] previous = new int[1 << n][n];
        for (double[] row : dp) {
            Arrays.fill(row, Double.POSITIVE_INFINITY);
        }
        for (int[] row : previous) {
            Arrays.fill(row, -1);
        }
        dp[1][0] = 0.0;
        for (int mask = 1; mask <= full; mask++) {
            for (int last = 0; last < n; last++) {
                if ((mask & (1 << last)) == 0 || Double.isInfinite(dp[mask][last])) {
                    continue;
                }
                for (int next = 0; next < n; next++) {
                    if ((mask & (1 << next)) != 0) {
                        continue;
                    }
                    double candidate = dp[mask][last] + leg(legs, stops, last, next).cost();
                    int nextMask = mask | (1 << next);
                    if (candidate < dp[nextMask][next] - EPSILON) {
                        dp[nextMask][next] = candidate;
                        previous[nextMask][next] = last;
                    }
                }
            }
        }

        int last = -1;
        for (int i = 0; i < n; i++) {
            if (last < 0 || dp[full][i] < dp[full][last] - EPSILON) {
                last = i;
            }
        }
        if (last < 0 || Double.isInfinite(dp[full][last])) {
            return Optional.empty();
        }

        // 3. 回溯访问顺序，再按缓存的分段直接拼接（不再跑 Dijkstra）。
        List<Integer> order = new ArrayList<>(n);
        int mask = full;
        while (last >= 0) {
            order.add(last);
            int previousStop = previous[mask][last];
            mask &= ~(1 << last);
            last = previousStop;
        }
        Collections.reverse(order);

        List<RouteStep> steps = new ArrayList<>();
        for (int i = 0; i + 1 < order.size(); i++) {
            steps.addAll(leg(legs, stops, order.get(i), order.get(i + 1)).steps());
        }
        return Optional.of(new OptimizedOrder(List.copyOf(steps), List.copyOf(order)));
    }

    private static boolean cached(Map<Long, Map<Long, Leg>> legs, long from, long to) {
        Map<Long, Leg> row = legs.get(from);
        return row != null && row.containsKey(to);
    }

    private static void put(Map<Long, Map<Long, Leg>> legs, long from, long to, Leg leg) {
        legs.computeIfAbsent(from, key -> new HashMap<>()).put(to, leg);
    }

    private static Leg leg(Map<Long, Map<Long, Leg>> legs, List<RouteStop> stops, int from, int to) {
        return legs.get(stops.get(from).nodeId()).get(stops.get(to).nodeId());
    }

    /** 无向图反着走：边序倒过来，代价不变。 */
    private static Leg reverse(Leg leg) {
        List<RouteStep> reversed = new ArrayList<>(leg.steps());
        Collections.reverse(reversed);
        return new Leg(List.copyOf(reversed), leg.cost());
    }
}
