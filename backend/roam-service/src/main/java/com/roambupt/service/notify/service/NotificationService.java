package com.roambupt.service.notify.service;

import com.roambupt.api.model.vo.NotificationVO;
import com.roambupt.api.model.vo.PageResult;

import java.util.Collection;

/** 站内通知。 */
public interface NotificationService {

    /**
     * 写一条 notification；消费端与直连模式共用。
     *
     * <p>幂等靠 {@code uk_notify}：重复消息命中唯一键时静默成功。
     * 直连模式由 {@link com.roambupt.service.notify.mq.NotifyDispatcher} 在业务事务内调用，
     * 跟随主流程提交/回滚；消费端由 Rabbit listener 调用，没有外层事务。
     * MQ 模式下业务事务里不写通知数据，由消费端收到消息后才写。</p>
     */
    void deliver(long recipientId, long actorId, String type,
                 String sourceType, long sourceId, Long postId, String content);

    PageResult<NotificationVO> list(long uid, String type, int page, int pageSize);

    long countUnread(long uid);

    void markRead(long uid, Collection<Long> ids);

    void markAllRead(long uid);
}
