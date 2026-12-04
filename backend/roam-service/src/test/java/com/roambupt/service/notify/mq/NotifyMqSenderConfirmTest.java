package com.roambupt.service.notify.mq;

import com.roambupt.service.notify.config.NotifyMqProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 发布确认：ack 计数，nack / 不可路由 / 超时未确认都安排本地重试，重试耗尽后丢弃并告警。 */
class NotifyMqSenderConfirmTest {

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final NotifyMqProperties properties = new NotifyMqProperties();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final NotifyRetryExecutors.Recorder retryExecutor = NotifyRetryExecutors.immediate();
    private final NotifyMqSender sender =
            new NotifyMqSender(rabbitTemplate, properties, meterRegistry, retryExecutor);
    private final NotifyMessage message = new NotifyMessage(
            2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");

    @BeforeEach
    void setUp() {
        sender.initCallbacks();
    }

    @Test
    void 确认ack_计入acked() {
        CorrelationData correlation = sendAndCaptureCorrelation();

        confirmCallback().confirm(correlation, true, null);

        assertThat(meterRegistry.counter("notify.mq.acked").count()).isEqualTo(1.0d);
        assertThat(meterRegistry.counter("notify.mq.failed").count()).isZero();
        assertThat(meterRegistry.counter("notify.mq.dropped").count()).isZero();
    }

    @Test
    void 确认nack_安排重试_三次失败后丢弃() {
        CorrelationData correlation = sendAndCaptureCorrelation();
        retriesFail();

        confirmCallback().confirm(correlation, false, "broker error");

        verify(rabbitTemplate, times(4))
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        assertThat(retryExecutor.scheduledCount()).isEqualTo(3);
        assertThat(retryExecutor.delaysMs()).containsExactly(200L, 200L, 200L);
        assertThat(meterRegistry.counter("notify.mq.dropped").count()).isEqualTo(1.0d);
        assertThat(meterRegistry.counter("notify.mq.acked").count()).isZero();
    }

    @Test
    void 路由不到_安排重试_三次失败后丢弃() throws Exception {
        CorrelationData correlation = sendAndCaptureCorrelation();
        retriesFail();
        Message returned = MessageBuilder
                .withBody(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(message))
                .setHeader("spring_returned_message_correlation", correlation.getId())
                .build();

        returnsCallback().returnedMessage(
                new ReturnedMessage(returned, 312, "NO_ROUTE", "roam.notify.exchange", "roam.notify.created"));

        verify(rabbitTemplate, times(4))
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        assertThat(retryExecutor.scheduledCount()).isEqualTo(3);
        assertThat(meterRegistry.counter("notify.mq.dropped").count()).isEqualTo(1.0d);
    }

    @Test
    void 等不到确认_安排重试_三次失败后丢弃() {
        properties.setConfirmTimeoutMs(-1L);
        sendAndCaptureCorrelation();
        retriesFail();

        sender.expireUnconfirmed();

        verify(rabbitTemplate, times(4))
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        assertThat(retryExecutor.scheduledCount()).isEqualTo(3);
        assertThat(meterRegistry.counter("notify.mq.dropped").count()).isEqualTo(1.0d);
    }

    private void retriesFail() {
        // 初发已经完成；从这一刻起的所有重发都抛异常，走完 3 次重试后丢弃
        doThrow(new AmqpException("still down"))
                .when(rabbitTemplate)
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
    }

    private CorrelationData sendAndCaptureCorrelation() {
        sender.send(message);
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
