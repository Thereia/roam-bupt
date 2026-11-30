package com.roambupt.service.search.reconcile;

import com.roambupt.service.post.service.PostQueryService;
import com.roambupt.service.search.config.SearchReconcileProperties;
import com.roambupt.service.search.index.SearchIndexService;
import com.roambupt.service.search.support.EsSearchGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 索引对账：定时比对「MySQL 在线帖数」与「ES 在线文档数」，不一致就全量重建补偿。
 *
 * <p>为什么只比总数：文档内容级别的漂移查不起（要拉全量文档逐条对比），而异步索引丢任务、
 * 进程在 commit 与索引之间挂掉，最终都表现为条数对不上。条数一致就认为索引可用，
 * 宁可放过偶发的正文过期，也不把对账做成压垮 ES 的全量扫描。</p>
 *
 * <p>失败语义：ES 未启用 / 任一侧查数异常，都只打 warn 并结束本轮，下个周期再来；绝不抛出——
 * 它跑在调度线程上，抛出去只会在日志里留个堆栈，没有任何补偿价值。</p>
 */
@Component
public class SearchIndexReconciler {

    private static final Logger log = LoggerFactory.getLogger(SearchIndexReconciler.class);

    private final SearchReconcileProperties properties;
    private final SearchIndexService searchIndexService;
    private final EsSearchGateway esSearchGateway;
    private final PostQueryService postQueryService;

    public SearchIndexReconciler(SearchReconcileProperties properties,
                                 SearchIndexService searchIndexService,
                                 EsSearchGateway esSearchGateway,
                                 PostQueryService postQueryService) {
        this.properties = properties;
        this.searchIndexService = searchIndexService;
        this.esSearchGateway = esSearchGateway;
        this.postQueryService = postQueryService;
    }

    @Scheduled(fixedDelayString = "${roam.search.reconcile.interval-ms:600000}")
    public void reconcile() {
        if (!properties.enabled()) {
            return;
        }
        Long esCount;
        try {
            esCount = esSearchGateway.countOnline();
        } catch (Exception e) {
            log.warn("search.reconcile.es.failed reason={}", e.getMessage());
            return;
        }
        if (esCount == null) {
            log.warn("search.reconcile.skipped reason=es-disabled");
            return;
        }
        long dbCount;
        try {
            dbCount = postQueryService.countOnline();
        } catch (Exception e) {
            log.warn("search.reconcile.db.failed reason={}", e.getMessage());
            return;
        }
        if (dbCount == esCount) {
            return;
        }
        log.warn("search.reconcile.mismatch db={} es={} action=rebuildAll", dbCount, esCount);
        try {
            searchIndexService.rebuildAll();
        } catch (Exception e) {
            log.warn("search.reconcile.rebuild.failed reason={}", e.getMessage());
        }
    }
}
