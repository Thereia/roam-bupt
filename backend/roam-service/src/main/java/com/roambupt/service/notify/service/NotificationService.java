package com.roambupt.service.notify.service;

import com.roambupt.api.model.vo.NotificationVO;
import com.roambupt.api.model.vo.PageResult;

import java.util.Collection;

/** 站内通知。 */
public interface NotificationService {

    /**
     * MQ 模式入队：只写一条 notify_outbox（PENDING、next_retry=now+5s），<b>不写 notification</b>。
     *
     * <p>必须由 {@code @EventListener} 所在的业务事务调用：outbox 行随业务事务提交/回滚，
     * 提交后由 {@code NotifyMqSender} 在 afterCommit 发送；不单独提交事务。</p>
     *
     * @return outbox 行 id；序列化/落库失败返回 null（只记日志，不打断主流程）
     */
    Long enqueue(long recipientId, long actorId, String type,
                 String sourceType, long sourceId, Long postId, String content);

    /**
     * 写一条 notification；消费端与直连模式共用。
     *
     * <p>幂等靠 {@code uk_notify}：重复消息命中唯一键时静默成功。
     * 直连模式由 {@link com.roambupt.service.notify.mq.NotifyDispatcher} 在业务事务内调用，
     * 跟随主流程提交/回滚；消费端由 Rabbit listener 调用，没有外层事务。</p>
     */
    void deliver(long recipientId, long actorId, String type,
                 String sourceType, long sourceId, Long postId, String content);

    PageResult<NotificationVO> list(long uid, String type, int page, int pageSize);

    long countUnread(long uid);

    void markRead(long uid, Collection<Long> ids);

    void markAllRead(long uid);
}
