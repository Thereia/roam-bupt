package com.roambupt.service.notify.mq;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roambupt.service.notify.repository.entity.NotifyOutboxDO;
import com.roambupt.service.notify.repository.mapper.NotifyOutboxMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 通知 outbox：业务事务内先落 PENDING，提交后发送，失败按 next_retry_time 重投。
 *
 * <p>初投由 {@code NotifyMqSender} 在 afterCommit 完成；发送或确认失败时把同一行标记失败并退避，
 * 定时任务补发；超过最大次数标记 DEAD，留待人工处理。</p>
 */
@Service
public class NotifyOutboxService {

    private static final Logger log = LoggerFactory.getLogger(NotifyOutboxService.class);

    static final String STATUS_PENDING = "PENDING";
    static final String STATUS_SENT = "SENT";
    static final String STATUS_DEAD = "DEAD";
    static final int MAX_ATTEMPTS = 5;
    /** 业务事务内落库后 5 秒内没被 afterCommit 发送成功的行，交给补发任务。 */
    static final int INITIAL_RETRY_DELAY_SECONDS = 5;
    /** 发送/确认失败后的退避基数，按 30s × 已失败次数延后。 */
    static final int RETRY_BACKOFF_SECONDS = 30;

    private final NotifyOutboxMapper outboxMapper;
    private final ObjectMapper objectMapper;

    public NotifyOutboxService(NotifyOutboxMapper outboxMapper, ObjectMapper objectMapper) {
        this.outboxMapper = outboxMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 业务事务内落一条待发送消息，返回 outbox id。
     *
     * <p>和业务事务共用提交/回滚，回滚时一起消失。序列化/插入失败只记日志并返回 null，
     * 不打断评论/点赞主流程。</p>
     */
    public Long savePending(NotifyMessage message) {
        return insert(message, INITIAL_RETRY_DELAY_SECONDS, true);
    }

    /** 发送失败兜底落库；序列化失败只记日志，不让主流程抛错。 */
    public void save(NotifyMessage message) {
        insert(message, RETRY_BACKOFF_SECONDS, false);
    }

    private Long insert(NotifyMessage message, int delaySeconds, boolean planned) {
        try {
            LocalDateTime now = LocalDateTime.now();
            NotifyOutboxDO row = new NotifyOutboxDO();
            row.setPayload(objectMapper.writeValueAsString(message));
            row.setStatus(STATUS_PENDING);
            row.setAttempts(0);
            row.setNextRetryTime(now.plusSeconds(delaySeconds));
            row.setCreatedTime(now);
            row.setUpdatedTime(now);
            outboxMapper.insert(row);
            if (planned) {
                log.info("notify.outbox.pending id={} type={} recipient={} source={}",
                        row.getId(), message.type(), message.recipientId(), message.sourceId());
            } else {
                log.warn("notify.outbox.saved type={} recipient={} source={}",
                        message.type(), message.recipientId(), message.sourceId());
            }
            return row.getId();
        } catch (Exception e) {
            log.error("notify.outbox.save.failed type={} reason={}", message.type(), e.getMessage());
            return null;
        }
    }

    /** 到期待重投的消息，按时间升序取一批。 */
    public List<NotifyOutboxDO> findDue(int limit) {
        return outboxMapper.selectList(Wrappers.<NotifyOutboxDO>lambdaQuery()
                .eq(NotifyOutboxDO::getStatus, STATUS_PENDING)
                .le(NotifyOutboxDO::getNextRetryTime, LocalDateTime.now())
                .orderByAsc(NotifyOutboxDO::getNextRetryTime)
                .last("LIMIT " + Math.max(1, limit)));
    }

    @Transactional(rollbackFor = Exception.class)
    public void markSent(NotifyOutboxDO row) {
        NotifyOutboxDO update = new NotifyOutboxDO();
        update.setId(row.getId());
        update.setStatus(STATUS_SENT);
        update.setUpdatedTime(LocalDateTime.now());
        outboxMapper.updateById(update);
    }

    @Transactional(rollbackFor = Exception.class)
    public void markFailed(NotifyOutboxDO row) {
        int attempts = (row.getAttempts() == null ? 0 : row.getAttempts()) + 1;
        NotifyOutboxDO update = new NotifyOutboxDO();
        update.setId(row.getId());
        update.setAttempts(attempts);
        update.setStatus(attempts >= MAX_ATTEMPTS ? STATUS_DEAD : STATUS_PENDING);
        update.setNextRetryTime(LocalDateTime.now().plusSeconds((long) RETRY_BACKOFF_SECONDS * attempts));
        update.setUpdatedTime(LocalDateTime.now());
        outboxMapper.updateById(update);
    }

    public void markSentById(Long id) {
        NotifyOutboxDO row = outboxMapper.selectById(id);
        if (row != null) {
            markSent(row);
        }
    }

    public void markFailedById(Long id) {
        NotifyOutboxDO row = outboxMapper.selectById(id);
        if (row != null) {
            markFailed(row);
        }
    }

    /** 清理 7 天前已发送的行；DEAD 保留人工排查。 */
    public int cleanupSent(int keepDays) {
        return outboxMapper.deleteSentBefore(LocalDateTime.now().minusDays(Math.max(1, keepDays)));
    }

    public NotifyMessage deserialize(String payload) throws Exception {
        return objectMapper.readValue(payload, NotifyMessage.class);
    }
}
