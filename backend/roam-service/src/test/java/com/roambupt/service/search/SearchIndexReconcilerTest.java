package com.roambupt.service.search;

import com.roambupt.service.post.service.PostQueryService;
import com.roambupt.service.search.config.SearchReconcileProperties;
import com.roambupt.service.search.index.SearchIndexService;
import com.roambupt.service.search.reconcile.SearchIndexReconciler;
import com.roambupt.service.search.support.EsSearchGateway;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SearchIndexReconcilerTest {

    private final SearchIndexService indexService = mock(SearchIndexService.class);
    private final EsSearchGateway esGateway = mock(EsSearchGateway.class);
    private final PostQueryService postQueryService = mock(PostQueryService.class);

    private SearchIndexReconciler reconciler(SearchReconcileProperties properties) {
        return new SearchIndexReconciler(properties, indexService, esGateway, postQueryService);
    }

    @Test
    void 两侧数量一致_不触发重建() throws Exception {
        SearchIndexReconciler reconciler = reconciler(new SearchReconcileProperties(true, 60_000L));
        when(esGateway.countOnline()).thenReturn(20L);
        when(postQueryService.countOnline()).thenReturn(20L);

        reconciler.reconcile();

        verify(indexService, never()).rebuildAll();
    }

    @Test
    void 两侧数量不一致_触发全量重建() throws Exception {
        SearchIndexReconciler reconciler = reconciler(new SearchReconcileProperties(true, 60_000L));
        when(esGateway.countOnline()).thenReturn(19L);
        when(postQueryService.countOnline()).thenReturn(20L);

        reconciler.reconcile();

        verify(indexService).rebuildAll();
    }

    @Test
    void ES查数异常_只告警不抛也不重建() throws Exception {
        SearchIndexReconciler reconciler = reconciler(new SearchReconcileProperties(true, 60_000L));
        when(esGateway.countOnline()).thenThrow(new IllegalStateException("es down"));

        assertThatCode(reconciler::reconcile).doesNotThrowAnyException();
        verify(indexService, never()).rebuildAll();
    }

    @Test
    void 库查数异常_只告警不抛也不重建() throws Exception {
        SearchIndexReconciler reconciler = reconciler(new SearchReconcileProperties(true, 60_000L));
        when(esGateway.countOnline()).thenReturn(20L);
        when(postQueryService.countOnline()).thenThrow(new IllegalStateException("db down"));

        assertThatCode(reconciler::reconcile).doesNotThrowAnyException();
        verify(indexService, never()).rebuildAll();
    }

    @Test
    void ES未启用_直接跳过() throws Exception {
        SearchIndexReconciler reconciler = reconciler(new SearchReconcileProperties(true, 60_000L));
        when(esGateway.countOnline()).thenReturn(null);

        assertThatCode(reconciler::reconcile).doesNotThrowAnyException();
        verify(indexService, never()).rebuildAll();
    }

    @Test
    void 开关关闭_不查ES也不重建() {
        SearchIndexReconciler reconciler = reconciler(new SearchReconcileProperties(false, 60_000L));

        reconciler.reconcile();

        verifyNoInteractions(esGateway, postQueryService);
        verify(indexService, never()).rebuildAll();
    }

    @Test
    void 定时键与默认间隔_两边一致() throws Exception {
        String fixedDelay = SearchIndexReconciler.class.getMethod("reconcile")
                .getAnnotation(Scheduled.class).fixedDelayString();

        // 注解占位符与 properties 的默认值必须指向同一个键，改一处就得改另一处
        assertThat(fixedDelay).isEqualTo("${roam.search.reconcile.interval-ms:600000}");
        assertThat(new SearchReconcileProperties(false, 0).intervalMs()).isEqualTo(600_000L);
    }
}
