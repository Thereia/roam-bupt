package com.roambupt.service.notify;

import com.roambupt.service.notify.config.NotifyMqProperties;
import com.roambupt.service.notify.mq.NotifyMessage;
import com.roambupt.service.notify.mq.NotifyMqSender;
import com.roambupt.service.notify.mq.NotifyRetryExecutors;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class NotifyMqSenderTest {

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final NotifyMqProperties properties = new NotifyMqProperties();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final NotifyRetryExecutors.Recorder retryExecutor = NotifyRetryExecutors.immediate();
    private final NotifyMqSender sender =
            new NotifyMqSender(rabbitTemplate, properties, meterRegistry, retryExecutor);
    private final NotifyMessage message = new NotifyMessage(
            2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");

    @Test
    void 发送异常_重试三次仍失败_丢弃并计数且不抛给调用方() {
        doThrow(new AmqpException("broker down"))
                .when(rabbitTemplate)
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));

        assertThatCode(() -> sender.send(message)).doesNotThrowAnyException();

        // 初发 + 3 次重试，每次失败都过一遍；重试由调度器安排，间隔 200ms
        verify(rabbitTemplate, times(4))
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        assertThat(retryExecutor.scheduledCount()).isEqualTo(3);
        assertThat(retryExecutor.delaysMs()).containsExactly(200L, 200L, 200L);
        assertThat(meterRegistry.counter("notify.mq.dropped").count()).isEqualTo(1.0d);
        assertThat(meterRegistry.counter("notify.mq.failed").count()).isEqualTo(4.0d);
        assertThat(meterRegistry.counter("notify.mq.acked").count()).isZero();
    }

    @Test
    void 首次失败第二次成功_只重试一次就停() {
        doThrow(new AmqpException("broker down")).doNothing()
                .when(rabbitTemplate)
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));

        sender.send(message);

        verify(rabbitTemplate, times(2))
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        assertThat(retryExecutor.scheduledCount()).isEqualTo(1);
        assertThat(meterRegistry.counter("notify.mq.dropped").count()).isZero();
    }

    @Test
    void 发送失败_调用线程只安排重试_不自己重发() {
        // 只记录不执行：如果调用线程自己 sleep 重发，发送次数会超过 1
        NotifyRetryExecutors.Recorder recorder = NotifyRetryExecutors.recording();
        NotifyMqSender publisher = new NotifyMqSender(rabbitTemplate, properties, meterRegistry, recorder);
        doThrow(new AmqpException("broker down"))
                .when(rabbitTemplate)
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));

        publisher.publish(message);

        verify(rabbitTemplate, times(1))
                .convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        assertThat(recorder.scheduledCount()).isEqualTo(1);
        assertThat(recorder.delaysMs()).containsExactly(200L);
        assertThat(meterRegistry.counter("notify.mq.dropped").count()).isZero();
    }

    @Test
    void 事务内发布_提交后才发送_回滚不发() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            sender.publish(message);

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
}
