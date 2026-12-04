package com.roambupt.service.notify;

import com.roambupt.service.notify.mq.NotifyDispatcher;
import com.roambupt.service.notify.mq.NotifyMessage;
import com.roambupt.service.notify.mq.NotifyMqSender;
import com.roambupt.service.notify.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NotifyDispatcherTest {

    private final NotificationService notificationService = mock(NotificationService.class);

    private final NotifyMqSender sender = mock(NotifyMqSender.class);

    private final NotifyMessage message = new NotifyMessage(
            2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");

    @Test
    void 开了MQ_只把消息交给发送器_不写通知表() {
        ObjectProvider<NotifyMqSender> provider = providerOf(sender);

        new NotifyDispatcher(notificationService, provider).dispatch(message);

        verify(sender).publish(message);
        verify(notificationService, never()).deliver(any(Long.class), any(Long.class), anyString(), anyString(),
                any(Long.class), any(), anyString());
    }

    @Test
    void 自己操作自己_不发消息也不写通知() {
        ObjectProvider<NotifyMqSender> provider = providerOf(sender);
        NotifyMessage self = new NotifyMessage(2L, 2L, "LIKE", "POST", 7L, 7L, "赞了你的帖子");

        new NotifyDispatcher(notificationService, provider).dispatch(self);

        verifyNoInteractions(sender);
        verifyNoInteractions(notificationService);
    }

    @Test
    void 没开MQ_直接写通知_不发MQ() {
        ObjectProvider<NotifyMqSender> provider = providerOf(null);

        new NotifyDispatcher(notificationService, provider).dispatch(message);

        verify(notificationService).deliver(2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");
        verifyNoInteractions(sender);
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<NotifyMqSender> providerOf(NotifyMqSender available) {
        ObjectProvider<NotifyMqSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(available);
        return provider;
    }
}
