package com.roambupt.service.search.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 索引对账配置。默认关闭：只有显式打开才会定时比对 MySQL 与 ES 的在线帖数。
 *
 * <p>{@code intervalMs} 与 {@code SearchIndexReconciler} 上 {@code @Scheduled} 的占位符读同一个配置键
 * {@code roam.search.reconcile.interval-ms}；改默认值要两处一起改（有测试盯着）。</p>
 */
@ConfigurationProperties(prefix = "roam.search.reconcile")
public record SearchReconcileProperties(boolean enabled, long intervalMs) {

    /** 与 {@code @Scheduled} 占位符默认值保持一致：10 分钟。 */
    public static final long DEFAULT_INTERVAL_MS = 600_000L;

    public SearchReconcileProperties {
        if (intervalMs <= 0) {
            intervalMs = DEFAULT_INTERVAL_MS;
        }
    }
}
