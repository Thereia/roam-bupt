package com.roambupt.web.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import com.roambupt.service.notify.config.NotifyMqProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * 通知 MQ 拓扑：业务队列 + 死信交换机/队列，以及发送失败时用的重试调度线程。
 *
 * <p>只在 roam.notify.mq.enabled=true 时生效，本地不开 RabbitMQ 也能启动。</p>
 */
@Configuration
@EnableConfigurationProperties(NotifyMqProperties.class)
@ConditionalOnProperty(name = "roam.notify.mq.enabled", havingValue = "true")
public class RabbitNotifyConfig {

    @Bean
    public MessageConverter notifyMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    /**
     * 通知重试用专用单线程，daemon 不拖住 JVM 退出。
     *
     * <p>发送失败只在业务线程 / AMQP 确认回调线程上「安排一次延迟重试」，
     * 真正的重发在 {@code notify-retry-} 线程里做，避免在确认回调线程里 sleep 堵住同连接的其它确认。</p>
     */
    @Bean
    public ScheduledExecutorService notifyRetryExecutor() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "notify-retry-1");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    public DirectExchange notifyExchange(NotifyMqProperties properties) {
        return new DirectExchange(properties.getExchange(), true, false);
    }

    @Bean
    public Queue notifyQueue(NotifyMqProperties properties) {
        return QueueBuilder.durable(properties.getQueue())
                .deadLetterExchange(properties.getDlx())
                .deadLetterRoutingKey(properties.getDeadRoutingKey())
                .build();
    }

    @Bean
    public Binding notifyBinding(Queue notifyQueue, DirectExchange notifyExchange,
                                 NotifyMqProperties properties) {
        return BindingBuilder.bind(notifyQueue).to(notifyExchange).with(properties.getRoutingKey());
    }

    @Bean
    public DirectExchange notifyDeadExchange(NotifyMqProperties properties) {
        return new DirectExchange(properties.getDlx(), true, false);
    }

    @Bean
    public Queue notifyDeadQueue(NotifyMqProperties properties) {
        return QueueBuilder.durable(properties.getDeadQueue()).build();
    }

    @Bean
    public Binding notifyDeadBinding(Queue notifyDeadQueue, DirectExchange notifyDeadExchange,
                                     NotifyMqProperties properties) {
        return BindingBuilder.bind(notifyDeadQueue).to(notifyDeadExchange).with(properties.getDeadRoutingKey());
    }
}
