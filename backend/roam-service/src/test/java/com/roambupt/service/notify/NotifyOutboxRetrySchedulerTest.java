package com.roambupt.service.notify;

import com.roambupt.service.notify.config.NotifyMqProperties;
import com.roambupt.service.notify.mq.NotifyMessage;
import com.roambupt.service.notify.mq.NotifyMqSender;
import com.roambupt.service.notify.mq.NotifyOutboxRetryScheduler;
import com.roambupt.service.notify.mq.NotifyOutboxService;
import com.roambupt.service.notify.repository.entity.NotifyOutboxDO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 补发任务：到期 PENDING 行带 outboxId 重新发送，坏 payload 标记失败。 */
class NotifyOutboxRetrySchedulerTest {

    private final NotifyOutboxService outboxService = mock(NotifyOutboxService.class);
    private final NotifyMqSender sender = mock(NotifyMqSender.class);
    private final NotifyOutboxRetryScheduler scheduler =
            new NotifyOutboxRetryScheduler(outboxService, sender, new NotifyMqProperties());

    private final NotifyMessage message = new NotifyMessage(
            2L, 3L, "COMMENT", "COMMENT", 9L, 7L, "评论了你的帖子");

    @Test
    void 到期的PENDING_带outboxId重发() throws Exception {
        NotifyOutboxDO row = new NotifyOutboxDO();
        row.setId(42L);
        row.setPayload("{\"type\":\"COMMENT\"}");
        when(outboxService.findDue(20)).thenReturn(List.of(row));
        when(outboxService.deserialize(row.getPayload())).thenReturn(message);

        scheduler.retryDue();

        verify(sender).send(message, 42L);
        verify(outboxService, never()).markFailed(any());
    }

    @Test
    void 反序列化失败_标记失败并退避() throws Exception {
        NotifyOutboxDO row = new NotifyOutboxDO();
        row.setId(43L);
        row.setPayload("not-json");
        when(outboxService.findDue(20)).thenReturn(List.of(row));
        when(outboxService.deserialize(row.getPayload())).thenThrow(new IllegalArgumentException("bad payload"));

        scheduler.retryDue();

        verify(outboxService).markFailed(row);
        verify(sender, never()).send(any(NotifyMessage.class), any());
    }
}
