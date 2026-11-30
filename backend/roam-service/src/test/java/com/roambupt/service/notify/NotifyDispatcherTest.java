package com.roambupt.service.notify;

import com.roambupt.service.notify.mq.NotifyDispatcher;
import com.roambupt.service.notify.mq.NotifyMessage;
import com.roambupt.service.notify.mq.NotifyPublisher;
import com.roambupt.service.notify.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotifyDispatcherTest {

    private final NotificationService notificationService = mock(NotificationService.class);

    private final NotifyMessage message = new NotifyMessage(
            2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");

    @Test
    void 开了MQ_事务内只入队outbox_不写通知() {
        NotifyPublisher publisher = mock(NotifyPublisher.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<NotifyPublisher> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(publisher);
        when(notificationService.enqueue(2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子"))
                .thenReturn(77L);

        new NotifyDispatcher(notificationService, provider).dispatch(message);

        verify(notificationService).enqueue(2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");
        verify(publisher).publish(message, 77L);
        verify(notificationService, never()).deliver(any(Long.class), any(Long.class), any(), any(),
                any(Long.class), any(), any());
    }

    @Test
    void 开了MQ_没有outbox行_不再发消息() {
        NotifyPublisher publisher = mock(NotifyPublisher.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<NotifyPublisher> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(publisher);
        when(notificationService.enqueue(any(Long.class), any(Long.class), any(), any(),
                any(Long.class), any(), any())).thenReturn(null);

        new NotifyDispatcher(notificationService, provider).dispatch(message);

        verify(notificationService).enqueue(2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");
        verify(publisher, never()).publish(any(), any());
    }

    @Test
    void 没开MQ_直接写通知_不写outbox() {
        @SuppressWarnings("unchecked")
        ObjectProvider<NotifyPublisher> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);

        new NotifyDispatcher(notificationService, provider).dispatch(message);

        verify(notificationService).deliver(2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");
        verify(notificationService, never()).enqueue(any(Long.class), any(Long.class), any(), any(),
                any(Long.class), any(), any());
    }
}
