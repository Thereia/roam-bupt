package com.roambupt.service.search.listener;

import com.roambupt.api.model.event.PostCreatedEvent;
import com.roambupt.api.model.event.PostStatusChangedEvent;
import com.roambupt.api.model.event.PostUpdatedEvent;
import com.roambupt.service.search.index.SearchIndexService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 搜索索引同步。
 *
 * <p>帖子创建后索引（提交后执行，ES 失败不影响发帖）；应用启动后做一次全量重建。</p>
 *
 * <p>三个事件方法都切到 {@code searchIndexExecutor}：索引含一次 embedding 外网调用，
 * 留在请求线程上会把发帖/编辑拖到秒级。AFTER_COMMIT 只保证「读得到已提交数据」，
 * 不保证「跑在哪个线程」，两者叠加才是异步且不脏读。</p>
 */
@Component
public class SearchIndexListener {

    private static final Logger log = LoggerFactory.getLogger(SearchIndexListener.class);

    private final SearchIndexService searchIndexService;

    public SearchIndexListener(SearchIndexService searchIndexService) {
        this.searchIndexService = searchIndexService;
    }

    @Async("searchIndexExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPostCreated(PostCreatedEvent event) {
        try {
            searchIndexService.index(event.postId());
        } catch (Exception e) {
            log.warn("search.sync.failed postId={} reason={}", event.postId(), e.getMessage());
        }
    }

    @Async("searchIndexExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPostUpdated(PostUpdatedEvent event) {
        try {
            searchIndexService.index(event.postId());
        } catch (Exception e) {
            log.warn("search.sync.updated.failed postId={} reason={}", event.postId(), e.getMessage());
        }
    }

    @Async("searchIndexExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPostStatusChanged(PostStatusChangedEvent event) {
        try {
            // 只改状态，不读正文；文档不存在时 updateStatus 内部会整篇重建
            searchIndexService.updateStatus(event.postId(), event.status());
        } catch (Exception e) {
            log.warn("search.sync.status.failed postId={} reason={}", event.postId(), e.getMessage());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        try {
            searchIndexService.rebuildAll();
        } catch (Exception e) {
            log.warn("search.rebuild.failed reason={}", e.getMessage());
        }
    }
}
