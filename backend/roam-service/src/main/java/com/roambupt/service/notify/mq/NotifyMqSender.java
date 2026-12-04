package com.roambupt.service.notify.mq;

import com.roambupt.service.notify.config.NotifyMqProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 通知 MQ 投递：提交后发送 + 发布确认 + 本地重试。
 *
 * <p>业务事务里不写任何通知数据，只在事务提交后（{@code afterCommit}）才发消息；
 * 发送异常、nack、不可路由、60 秒等不到确认都算失败，本地重试 3 次（间隔 200ms），
 * 仍失败则丢弃：打 error 日志并自增 {@code notify.mq.dropped}。</p>
 *
 * <p>重试由专用单线程调度器（{@code notify-retry-}，daemon）执行：业务线程和 AMQP 确认回调线程
 * 只负责「安排一次延迟重试」，既不在这些线程上 sleep，也不在回调线程里做重发，
 * 避免堵住同一连接上其它消息的确认。</p>
 *
 * <p>明确取舍：没有事务性 outbox，<b>允许极端情况下（提交后进程崩溃、broker 长时间不可用且重试耗尽）
 * 通知丢失</b>，靠 error 日志与指标发现，不靠数据库补投。</p>
 */
@Component
@ConditionalOnProperty(name = "roam.notify.mq.enabled", havingValue = "true")
public class NotifyMqSender {

    private static final Logger log = LoggerFactory.getLogger(NotifyMqSender.class);

    /** 初发之外最多再重试 3 次；3 次都失败即丢弃。 */
    static final int MAX_RETRIES = 3;

    /** 本地重试间隔。 */
    static final long RETRY_INTERVAL_MS = 200L;

    private record Pending(NotifyMessage message, int attempt, long createdAt) {
    }

    private final RabbitTemplate rabbitTemplate;
    private final NotifyMqProperties properties;
    private final ScheduledExecutorService retryExecutor;
    private final Counter acked;
    private final Counter failedCounter;
    private final Counter dropped;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    public NotifyMqSender(RabbitTemplate rabbitTemplate,
                          NotifyMqProperties properties,
                          MeterRegistry meterRegistry,
                          ScheduledExecutorService retryExecutor) {
        this.rabbitTemplate = rabbitTemplate;
        this.properties = properties;
        this.retryExecutor = retryExecutor;
        this.acked = Counter.builder("notify.mq.acked").register(meterRegistry);
        this.failedCounter = Counter.builder("notify.mq.failed").register(meterRegistry);
        this.dropped = Counter.builder("notify.mq.dropped").register(meterRegistry);
    }

    /** 关闭时停掉重试线程，未跑完的重试不再投递。 */
    @PreDestroy
    void shutdownRetryExecutor() {
        retryExecutor.shutdownNow();
    }

    @PostConstruct
    void initCallbacks() {
        rabbitTemplate.setMandatory(true);
        rabbitTemplate.setConfirmCallback((correlation, ack, cause) -> {
            if (correlation == null) {
                return;
            }
            Pending item = pending.remove(correlation.getId());
            if (item == null) {
                return;
            }
            if (ack) {
                acked.increment();
                return;
            }
            log.warn("notify.mq.nack type={} source={} cause={}",
                    item.message().type(), item.message().sourceId(), cause);
            failedCounter.increment();
            retryOrDrop(item);
        });
        rabbitTemplate.setReturnsCallback(returned -> {
            String correlationId = (String) returned.getMessage().getMessageProperties()
                    .getHeader("spring_returned_message_correlation");
            Pending item = correlationId == null ? null : pending.remove(correlationId);
            if (item == null) {
                // 没有待确认记录可重试，这条消息不会再有投递机会
                log.warn("notify.mq.return.untracked routingKey={} reply={}",
                        returned.getRoutingKey(), returned.getReplyText());
                failedCounter.increment();
                return;
            }
            log.warn("notify.mq.return type={} source={} reply={}",
                    item.message().type(), item.message().sourceId(), returned.getReplyText());
            failedCounter.increment();
            retryOrDrop(item);
        });
    }

    /**
     * 业务侧发布：事务活跃时注册到 {@code afterCommit}（回滚则不发），否则直接发。
     *
     * <p>afterCommit 里才做网络 IO，业务事务内不发消息。</p>
     */
    public void publish(NotifyMessage message) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(message);
                }
            });
            return;
        }
        send(message);
    }

    /** 发送一条消息；失败会本地重试，最多初发 + {@value #MAX_RETRIES} 次重试。 */
    public void send(NotifyMessage message) {
        attempt(message, 0);
    }

    private void attempt(NotifyMessage message, int attempt) {
        String id = UUID.randomUUID().toString();
        Pending item = new Pending(message, attempt, System.currentTimeMillis());
        pending.put(id, item);
        try {
            rabbitTemplate.convertAndSend(properties.getExchange(), properties.getRoutingKey(),
                    message, new CorrelationData(id));
            log.debug("notify.mq.sent type={} source={} attempt={}",
                    message.type(), message.sourceId(), attempt);
        } catch (Exception e) {
            pending.remove(id);
            log.warn("notify.mq.send.failed type={} source={} attempt={} reason={}",
                    message.type(), message.sourceId(), attempt, e.getMessage());
            failedCounter.increment();
            retryOrDrop(item);
        }
    }

    /** 等不到确认的消息：同样走本地重试，重试耗尽后丢弃。 */
    @Scheduled(fixedDelay = 60_000L)
    public void expireUnconfirmed() {
        long deadline = System.currentTimeMillis() - properties.getConfirmTimeoutMs();
        List<Pending> expired = new ArrayList<>();
        pending.forEach((id, item) -> {
            if (item.createdAt() < deadline && pending.remove(id, item)) {
                expired.add(item);
            }
        });
        // 先摘出来再重试：重试会往 pending 里放新记录，边遍历边改会把它们当成过期。
        for (Pending item : expired) {
            log.warn("notify.mq.confirm.timeout type={} source={}",
                    item.message().type(), item.message().sourceId());
            failedCounter.increment();
            retryOrDrop(item);
        }
    }

    private void retryOrDrop(Pending item) {
        if (item.attempt() >= MAX_RETRIES) {
            drop(item.message());
            return;
        }
        // 只安排一次延迟重试，不在这条线程上 sleep：调用方可能是请求线程或 AMQP 确认回调线程
        try {
            retryExecutor.schedule(() -> attempt(item.message(), item.attempt() + 1),
                    RETRY_INTERVAL_MS, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // 应用正在关闭，重试线程已停：这条消息不会再有机会，按丢弃处理并留痕
            log.warn("notify.mq.retry.rejected type={} source={}",
                    item.message().type(), item.message().sourceId());
            drop(item.message());
        }
    }

    private void drop(NotifyMessage message) {
        dropped.increment();
        log.error("notify.mq.dropped type={} recipient={} source={} 初发与 {} 次重试均失败，通知丢弃",
                message.type(), message.recipientId(), message.sourceId(), MAX_RETRIES);
    }
}
