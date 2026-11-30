package com.roambupt.web.notify;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.roambupt.service.notify.mq.NotifyDispatcher;
import com.roambupt.service.notify.mq.NotifyMessage;
import com.roambupt.service.notify.repository.entity.NotificationDO;
import com.roambupt.service.notify.repository.entity.NotifyOutboxDO;
import com.roambupt.service.notify.repository.mapper.NotificationMapper;
import com.roambupt.service.notify.repository.mapper.NotifyOutboxMapper;
import com.roambupt.web.auth.FakeSessionStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/** MQ 关闭时保持原同步写库行为：dispatcher 直接写 notification，不产生 outbox 行。 */
@SpringBootTest(properties = {
        "roam.auth.login-limit-per-minute=1000",
        "roam.jwt.secret=test-secret-must-be-long-enough-32bytes",
        "roam.post.auto-approve=true",
        "roam.notify.mq.enabled=false",
        "roam.search.enabled=false"
})
@Transactional
class NotificationDirectModeTest {

    private static final AtomicLong SEQ = new AtomicLong(System.nanoTime() % 1_000_000_000L + 20_000_000L);

    @TestConfiguration
    static class FakeStoreConfig {

        @Bean
        @Primary
        FakeSessionStore fakeSessionStore() {
            return new FakeSessionStore();
        }
    }

    @Autowired
    private NotifyDispatcher notifyDispatcher;

    @Autowired
    private NotificationMapper notificationMapper;

    @Autowired
    private NotifyOutboxMapper outboxMapper;

    @Test
    void 关闭MQ_dispatcher直接写通知且不写outbox() {
        long recipient = SEQ.addAndGet(4);
        long actor = recipient + 1;
        long sourceId = recipient + 2;

        notifyDispatcher.dispatch(new NotifyMessage(recipient, actor, "LIKE", "POST",
                sourceId, sourceId, "赞了你的帖子"));

        assertThat(notificationMapper.selectCount(Wrappers.<NotificationDO>lambdaQuery()
                .eq(NotificationDO::getUserId, recipient))).isEqualTo(1L);
        List<NotifyOutboxDO> rows = outboxMapper.selectList(Wrappers.<NotifyOutboxDO>lambdaQuery()
                .like(NotifyOutboxDO::getPayload, "\"recipientId\":" + recipient));
        assertThat(rows).isEmpty();
    }
}
