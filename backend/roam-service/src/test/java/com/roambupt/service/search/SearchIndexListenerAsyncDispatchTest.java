package com.roambupt.service.search;

import com.roambupt.api.model.event.PostCreatedEvent;
import com.roambupt.service.search.index.SearchIndexService;
import com.roambupt.service.search.listener.SearchIndexListener;
import com.roambupt.service.search.support.SearchIndexExecutorFactory;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * {@code @Async} 装配验证：注解里的 bean 名写错时，纯单测发现不了——只有把事件真的发出去、
 * 看它落在哪个线程上才知道接没接对。用一个不碰数据库的最小上下文，跑完即关。
 */
class SearchIndexListenerAsyncDispatchTest {

    private final SearchIndexService indexService = mock(SearchIndexService.class);

    @Configuration
    @EnableAsync
    @EnableTransactionManagement
    static class MinimalAsyncConfig {
        @Bean(name = SearchIndexExecutorFactory.BEAN_NAME)
        ThreadPoolTaskExecutor searchIndexExecutor() {
            return SearchIndexExecutorFactory.create();
        }
    }

    @Test
    void 发帖事件在索引线程上执行_不占发布线程() throws Exception {
        CountDownLatch handedOff = new CountDownLatch(1);
        AtomicReference<String> workerThread = new AtomicReference<>();
        doAnswer(invocation -> {
            workerThread.set(Thread.currentThread().getName());
            handedOff.countDown();
            return null;
        }).when(indexService).index(anyLong());

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(SearchIndexService.class, () -> indexService);
            context.registerBean(SearchIndexListener.class, () -> new SearchIndexListener(indexService));
            context.register(MinimalAsyncConfig.class);
            context.refresh();

            context.publishEvent(new PostCreatedEvent(42L, 7L));

            assertThat(handedOff.await(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(workerThread.get())
                .startsWith("search-index-")
                .isNotEqualTo(Thread.currentThread().getName());
    }
}
