package com.roambupt.service.notify.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.roambupt.service.notify.config.NotifyMqProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 发布确认接 outbox：ack 标 SENT，nack/return/超时标失败。 */
class NotifyMqSenderConfirmTest {

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final NotifyOutboxService outboxService = mock(NotifyOutboxService.class);
    private final NotifyMqProperties properties = new NotifyMqProperties();
    private final NotifyMqSender sender =
            new NotifyMqSender(rabbitTemplate, outboxService, new ObjectMapper(), properties, new SimpleMeterRegistry());
    private final NotifyMessage message = new NotifyMessage(
            2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");

    @BeforeEach
    void setUp() {
        sender.initCallbacks();
    }

    @Test
    void 确认ack_按outboxId标SENT() {
        CorrelationData correlation = sendAndCaptureCorrelation(42L);

        confirmCallback().confirm(correlation, true, null);

        verify(outboxService).markSentById(42L);
        verify(outboxService, never()).markFailedById(42L);
        verify(outboxService, never()).save(any(NotifyMessage.class));
    }

    @Test
    void 确认nack_标失败() {
        CorrelationData correlation = sendAndCaptureCorrelation(42L);

        confirmCallback().confirm(correlation, false, "broker error");

        verify(outboxService).markFailedById(42L);
        verify(outboxService, never()).markSentById(42L);
    }

    @Test
    void 路由不到_标失败() throws Exception {
        CorrelationData correlation = sendAndCaptureCorrelation(42L);
        Message returned = MessageBuilder
                .withBody(new ObjectMapper().writeValueAsBytes(message))
                .setHeader("spring_returned_message_correlation", correlation.getId())
                .build();

        returnsCallback().returnedMessage(
                new ReturnedMessage(returned, 312, "NO_ROUTE", "roam.notify.exchange", "roam.notify.created"));

        verify(outboxService).markFailedById(42L);
    }

    @Test
    void 等不到确认_超时标失败() {
        properties.setConfirmTimeoutMs(-1L);

        sender.send(message, 42L);
        sender.expireUnconfirmed();

        verify(outboxService).markFailedById(42L);
    }

    @Test
    void 事务内发布_提交后才做网络IO() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            sender.publish(message, 42L);

            verify(rabbitTemplate, never()).convertAndSend(anyString(), anyString(),
                    any(Object.class), any(CorrelationData.class));

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);

            verify(rabbitTemplate).convertAndSend(eq(properties.getExchange()),
                    eq(properties.getRoutingKey()), eq(message), any(CorrelationData.class));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private CorrelationData sendAndCaptureCorrelation(long outboxId) {
        sender.send(message, outboxId);
        ArgumentCaptor<CorrelationData> captor = ArgumentCaptor.forClass(CorrelationData.class);
        verify(rabbitTemplate).convertAndSend(eq(properties.getExchange()), eq(properties.getRoutingKey()),
                eq(message), captor.capture());
        return captor.getValue();
    }

    private RabbitTemplate.ConfirmCallback confirmCallback() {
        ArgumentCaptor<RabbitTemplate.ConfirmCallback> captor =
                ArgumentCaptor.forClass(RabbitTemplate.ConfirmCallback.class);
        verify(rabbitTemplate).setConfirmCallback(captor.capture());
        return captor.getValue();
    }

    private RabbitTemplate.ReturnsCallback returnsCallback() {
        ArgumentCaptor<RabbitTemplate.ReturnsCallback> captor =
                ArgumentCaptor.forClass(RabbitTemplate.ReturnsCallback.class);
        verify(rabbitTemplate).setReturnsCallback(captor.capture());
        return captor.getValue();
    }
}
