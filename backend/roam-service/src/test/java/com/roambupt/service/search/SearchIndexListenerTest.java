package com.roambupt.service.search;

import com.roambupt.api.model.event.PostStatusChangedEvent;
import com.roambupt.api.model.event.PostUpdatedEvent;
import com.roambupt.service.search.index.SearchIndexService;
import com.roambupt.service.search.listener.SearchIndexListener;
import com.roambupt.service.search.support.SearchIndexExecutorFactory;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionalEventListener;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SearchIndexListenerTest {

    private final SearchIndexService indexService = mock(SearchIndexService.class);
    private final SearchIndexListener listener = new SearchIndexListener(indexService);

    @Test
    void 编辑帖子_整篇重建索引() {
        listener.onPostUpdated(new PostUpdatedEvent(9L));

        verify(indexService).index(9L);
    }

    @Test
    void 状态变化_只改状态不读正文() {
        listener.onPostStatusChanged(new PostStatusChangedEvent(9L, "OFFLINE"));

        verify(indexService).updateStatus(9L, "OFFLINE");
    }

    @Test
    void 三个事件方法都交给索引线程池_不占请求线程() {
        List<Method> eventMethods = Arrays.stream(SearchIndexListener.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(TransactionalEventListener.class))
                .toList();

        assertThat(eventMethods).hasSize(3);
        for (Method method : eventMethods) {
            Async async = method.getAnnotation(Async.class);
            assertThat(async).as("%s 缺 @Async", method.getName()).isNotNull();
            assertThat(async.value()).as("%s 的线程池", method.getName()).isEqualTo("searchIndexExecutor");
            // web 层用同一个常量注册 bean，两边写错一处就对不上
            assertThat(async.value()).isEqualTo(SearchIndexExecutorFactory.BEAN_NAME);
        }
    }
}
