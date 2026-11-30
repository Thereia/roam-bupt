package com.roambupt.service.notify.mq;

import com.roambupt.service.notify.service.NotificationService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 通知分发：有 MQ 发布器时事务内只写 outbox，提交后投递（通知由消费端写库）；
 * 没有发布器时直接同步写通知。
 *
 * <p>两种模式二选一，不在业务事务里写两次。</p>
 */
@Component
public class NotifyDispatcher {

    private final NotificationService notificationService;
    private final ObjectProvider<NotifyPublisher> publisher;

    public NotifyDispatcher(NotificationService notificationService,
                            ObjectProvider<NotifyPublisher> publisher) {
        this.notificationService = notificationService;
        this.publisher = publisher;
    }

    public void dispatch(NotifyMessage message) {
        NotifyPublisher mq = publisher.getIfAvailable();
        if (mq != null) {
            Long outboxId = notificationService.enqueue(message.recipientId(), message.actorId(), message.type(),
                    message.sourceType(), message.sourceId(), message.postId(), message.content());
            // 自己通知自己或序列化/落库失败时没有 outbox 行，不必再往 MQ 发
            if (outboxId != null) {
                mq.publish(message, outboxId);
            }
            return;
        }
        notificationService.deliver(message.recipientId(), message.actorId(), message.type(),
                message.sourceType(), message.sourceId(), message.postId(), message.content());
    }
}
