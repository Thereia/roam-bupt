package com.roambupt.service.notify.mq;

import com.roambupt.service.notify.service.NotificationService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 通知分发：有 MQ 发送器时只把消息交出去（业务事务里不写任何通知数据，提交后发送；
 * 通知由消费端写库），没有发送器时直接同步写通知。
 *
 * <p>两种模式二选一，不在业务事务里写两次。</p>
 */
@Component
public class NotifyDispatcher {

    private final NotificationService notificationService;
    private final ObjectProvider<NotifyMqSender> sender;

    public NotifyDispatcher(NotificationService notificationService,
                            ObjectProvider<NotifyMqSender> sender) {
        this.notificationService = notificationService;
        this.sender = sender;
    }

    public void dispatch(NotifyMessage message) {
        if (message.recipientId() == message.actorId()) {
            // 自己操作自己：不写库也不发消息（消费端 deliver 的同一判断只作兜底）
            return;
        }
        NotifyMqSender mq = sender.getIfAvailable();
        if (mq != null) {
            mq.publish(message);
            return;
        }
        notificationService.deliver(message.recipientId(), message.actorId(), message.type(),
                message.sourceType(), message.sourceId(), message.postId(), message.content());
    }
}
