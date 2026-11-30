package com.roambupt.service.notify.mq;

/** 通知发布通道：MQ 打开时用 RabbitMQ，关闭时退化为同步写库。 */
public interface NotifyPublisher {

    /** 把消息交给可靠投递；outboxId 是业务事务里已落库的待发送行。 */
    void publish(NotifyMessage message, Long outboxId);
}
