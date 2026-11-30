package com.roambupt.web.notify;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.roambupt.service.notify.mq.NotifyDispatcher;
import com.roambupt.service.notify.mq.NotifyMessage;
import com.roambupt.service.notify.mq.NotifyPublisher;
import com.roambupt.service.notify.repository.entity.NotificationDO;
import com.roambupt.service.notify.repository.entity.NotifyOutboxDO;
import com.roambupt.service.notify.repository.mapper.NotificationMapper;
import com.roambupt.service.notify.repository.mapper.NotifyOutboxMapper;
import com.roambupt.service.notify.service.NotificationService;
import com.roambupt.web.auth.FakeSessionStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 事务性 outbox：MQ 模式下业务事务只写 outbox，通知由消费端写。
 *
 * <p>用一个 MQ 发布器桩把「MQ 打开」这件事带进上下文；真正发送走 afterCommit，本测试只验证写库。</p>
 */
@SpringBootTest(properties = {
        "roam.auth.login-limit-per-minute=1000",
        "roam.jwt.secret=test-secret-must-be-long-enough-32bytes",
        "roam.post.auto-approve=true",
        "roam.search.enabled=false"
})
@Transactional
class NotificationOutboxTransactionTest {

    private static final AtomicLong SEQ = new AtomicLong(System.nanoTime() % 1_000_000_000L + 10_000_000L);

    @TestConfiguration
    static class MqPublisherStubConfig {

        @Bean
        @Primary
        NotifyPublisher notifyPublisherStub() {
            return mock(NotifyPublisher.class);
        }

        @Bean
        @Primary
        FakeSessionStore fakeSessionStore() {
            return new FakeSessionStore();
        }
    }

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotifyDispatcher notifyDispatcher;

    @Autowired
    private NotificationMapper notificationMapper;

    @Autowired
    private NotifyOutboxMapper outboxMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void MQ模式_业务事务内只写outbox_返回outboxId() {
        long recipient = nextId();
        long actor = recipient + 1;
        long sourceId = recipient + 2;
        LocalDateTime before = LocalDateTime.now();

        Long outboxId = notificationService.enqueue(recipient, actor, "COMMENT", "COMMENT",
                sourceId, 7001L, "评论了你的帖子");

        assertThat(notificationCount(recipient)).isZero();
        List<NotifyOutboxDO> rows = outboxRows(recipient);
        assertThat(rows).hasSize(1);
        NotifyOutboxDO row = rows.get(0);
        assertThat(outboxId).isEqualTo(row.getId());
        assertThat(row.getStatus()).isEqualTo("PENDING");
        assertThat(row.getAttempts()).isZero();
        // 初投就失败时，5 秒后由补发任务接手
        assertThat(row.getNextRetryTime())
                .isBetween(before.plusSeconds(4), LocalDateTime.now().plusSeconds(6));
        assertThat(row.getPayload())
                .contains("\"recipientId\":" + recipient)
                .contains("\"sourceId\":" + sourceId)
                .contains("\"type\":\"COMMENT\"");
    }

    @Test
    void MQ模式_dispatcher只入队_消费端deliver才写通知() {
        long recipient = nextId();
        long actor = recipient + 1;
        long sourceId = recipient + 2;
        NotifyMessage message = new NotifyMessage(recipient, actor, "COMMENT", "COMMENT",
                sourceId, 7002L, "评论了你的帖子");

        notifyDispatcher.dispatch(message);

        assertThat(notificationCount(recipient)).isZero();
        assertThat(outboxRows(recipient)).hasSize(1);

        // 模拟消费端：提交后收到 MQ 消息才写 notification
        notificationService.deliver(message.recipientId(), message.actorId(), message.type(),
                message.sourceType(), message.sourceId(), message.postId(), message.content());

        assertThat(notificationCount(recipient)).isEqualTo(1L);
    }

    @Test
    void 消费端重复消息_只留一条通知且不写outbox() {
        long recipient = nextId();
        long actor = recipient + 1;
        long sourceId = recipient + 2;

        notificationService.deliver(recipient, actor, "COMMENT", "COMMENT", sourceId, 7003L, "评论了你的帖子");
        notificationService.deliver(recipient, actor, "COMMENT", "COMMENT", sourceId, 7003L, "评论了你的帖子");

        assertThat(notificationCount(recipient)).isEqualTo(1L);
        assertThat(outboxRows(recipient)).isEmpty();
    }

    @Test
    void 业务事务回滚_outbox一起回滚() {
        long recipient = nextId();
        long actor = recipient + 1;
        long sourceId = recipient + 2;

        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        try {
            template.executeWithoutResult(status -> {
                notificationService.enqueue(recipient, actor, "COMMENT", "COMMENT",
                        sourceId, 7004L, "评论了你的帖子");
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expected) {
            // 模拟业务事务回滚
        }

        assertThat(notificationCount(recipient)).isZero();
        assertThat(outboxRows(recipient)).isEmpty();
    }

    private long nextId() {
        return SEQ.addAndGet(4);
    }

    private long notificationCount(long recipient) {
        return notificationMapper.selectCount(Wrappers.<NotificationDO>lambdaQuery()
                .eq(NotificationDO::getUserId, recipient));
    }

    private List<NotifyOutboxDO> outboxRows(long recipient) {
        return outboxMapper.selectList(Wrappers.<NotifyOutboxDO>lambdaQuery()
                .like(NotifyOutboxDO::getPayload, "\"recipientId\":" + recipient));
    }
}
