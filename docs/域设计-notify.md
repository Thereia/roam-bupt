# 域设计：notify（站内通知）

> 状态与验收见 [实现清单](实现清单.md)；本文只写调用关系、接口与失败语义，不重复状态。

> 范围：评论/回复/点赞/收藏产生站内通知，列表、未读数、已读。
> 不含：关注通知、邮件/推送。

## 1. 调用关系

```
CommentWriteService ─┐
InteractionService ──┼─（发布事件）→ NotificationListener
                     │                 ├─ PostQueryService.findAuthorId(postId)
                     │                 ├─ CommentQueryService.findAuthorId(commentId)
                     │                 └─ NotifyDispatcher.dispatch(NotifyMessage)
                     │                      ├─ MQ 开 → NotifyMqSender.publish(message)（afterCommit 才发）
                     │                      └─ MQ 关 → NotificationService.deliver(...) 同事务写通知
NotificationController
 ├─ GET /notifications              → NotificationService.list(uid, type, page, size)
 ├─ GET /notifications/unread-count → countUnread(uid)
 ├─ POST /notifications/read        → markRead(uid, ids)
 └─ PUT  /notifications/read-all    → markAllRead(uid)
```

## 2. 事件与规则

| 事件 | 收件人 | 类型 |
|---|---|---|
| `CommentCreatedEvent(parentId=null)` | 帖子作者 | `COMMENT` |
| `CommentCreatedEvent(parentId!=null)` | 被回复评论的作者 | `REPLY` |
| `PostLikedEvent(action=LIKE)` | 帖子作者 | `LIKE` |
| `PostLikedEvent(action=COLLECT)` | 帖子作者 | `COLLECT` |

- **自己操作自己的内容不发通知**：`NotifyDispatcher` 第一行就拦掉 `recipientId == actorId`，直连与 MQ 模式都不写库、不入队；消费端 `deliver` 的同一判断只作兜底。
- 收件人不存在或内容已删，静默丢弃并打 info 日志。
- 通知内容只存一句话（"评论了你的帖子"），不存正文快照。

## 3. 接口

```java
public record NotificationVO(Long id, String type, UserBriefVO actor,
                             String sourceType, Long sourceId, Long postId,
                             String content, boolean read, LocalDateTime createdTime) {}

public interface NotificationService {
    void deliver(long recipientId, long actorId, String type,
                 String sourceType, long sourceId, Long postId, String content);
    PageResult<NotificationVO> list(long uid, String type, int page, int pageSize);
    long countUnread(long uid);
    void markRead(long uid, Collection<Long> ids);
    void markAllRead(long uid);
}
```

```java
public class NotifyMqSender {
    void publish(NotifyMessage message);  // 事务活跃时注册 afterCommit，否则直接发
    void send(NotifyMessage message);     // 立即发；失败本地重试 3 次后丢弃
}
```

## 4. 失败与一致性

| 场景 | 行为 |
|---|---|
| 自己给自己 | `NotifyDispatcher` 直接返回：不写库也不发消息；消费端 `deliver` 同判断兜底 |
| 重复事件 | 靠 `(recipient, type, source_id, actor)` 唯一键去重，插入冲突时静默成功 |
| 通知写失败 | 不影响评论/点赞主流程：监听器内 try/catch，打 WARN |
| MQ 发送异常 / nack / 不可路由 / 60 秒未确认 | 本地重试 3 次（间隔 200ms）；仍失败打 `log.error` + `notify.mq.dropped`，丢弃该条通知 |
| 业务事务回滚 | `afterCommit` 不执行，不发消息，也不产生通知 |
| 提交后进程崩溃 / 重试耗尽 | **通知丢失**（见下方取舍），靠 error 日志与指标发现 |

**事务边界（对基线的显式例外）**：直连模式下通知是同一库内的插入，跟着主事务一起提交/回滚，所以用普通 `@EventListener` 同步执行，而不是 `AFTER_COMMIT`。MQ 模式下业务事务里**不写任何通知数据**，MQ 发送注册到 `AFTER_COMMIT`，通知由消费端写。

## 4.5 前端约定

- 顶栏角标只在已登录时拉取，避免游客被 401 弹登录；
- 未读数用 `store/notify.js` 共享，通知页读一条就减一，不用重新请求；
- 列表每页 10 条，超过一页才显示分页控件。

## 5. 数据

`004_notification.xml`：

```sql
notification(
  id, user_id, actor_id, type VARCHAR(16), source_type VARCHAR(16),
  source_id BIGINT, post_id BIGINT,
  content VARCHAR(100), read_flag TINYINT DEFAULT 0,
  created_time,
  UNIQUE KEY uk_notify (user_id, type, source_id, actor_id),
  KEY idx_notify_user (user_id, read_flag, created_time)
)
```

`017_drop_notify_outbox.xml`：`dropTable notify_outbox`。012 / 013 已应用过（建表、改语义），按 Liquibase 规则不回头改；表删掉后 013 的 remark 自然失效，不影响执行。

## 6. 测试接缝

| 接缝 | 用例 |
|---|---|
| HTTP | `评论后_作者收到一条通知`、`自己评论自己_不产生通知`、`点赞后_作者收到LIKE`、`未读数正确`、`标记已读后未读数归零`、`重复点赞事件_只留一条通知` |
| 分发 | `NotifyDispatcherTest`：MQ 开只发消息不写通知表；MQ 关只调 `deliver`；自己操作自己直接返回 |
| 发送与确认 | `NotifyMqSenderTest`：异常重试 3 次后丢弃不抛；第二次成功即停；失败只在调用线程安排重试（不 sleep 不重发）；事务内提交后才发。`NotifyMqSenderConfirmTest`：ack 计数、nack/return/超时都安排本地重试 |

## 协调（谁给我数据 / 我给谁数据）

- **监听**：`CommentCreatedEvent`、`PostLikedEvent`（同进程同步执行，和主事务一起提交/回滚）。
- **拿**：post 域取帖子作者、comment 域取被回复评论作者、user 域取触发者资料。
- **给**：前端通知列表与未读数；不反向修改任何业务域。
- **幂等**：唯一键 `(user, type, source_id, actor)`，重复投递静默丢弃。
- **事务**：`@EventListener` 同步执行；直连模式的通知是同库插入，随主事务提交/回滚；MQ 模式业务事务不写任何通知数据，发送注册到 `AFTER_COMMIT`，事务里不做网络 IO。

## MQ 异步投递（提交后发送 + 本地重试）

打开 `roam.notify.mq.enabled=true` 后走 RabbitMQ。**没有事务性 outbox**：业务事务里不写通知数据，提交后才发送，发送失败只在本地重试，重试耗尽就丢弃并告警。

- **发布**：`NotificationListener`（`@EventListener`）→ `NotifyDispatcher.dispatch` → `NotifyMqSender.publish(message)`；`publish` 在事务活跃时只注册 `afterCommit`，**提交后**才带 `CorrelationData` 发送，**回滚不发**。
- **发布确认**：`publisher-confirm-type=correlated` + `mandatory=true`；ack 才算成功（`notify.mq.acked`）。
- **失败判定**：发送抛异常（broker 不可达等）、nack、不可路由（return）、60 秒等不到确认（`roam.notify.mq.confirm-timeout-ms`）都算一次失败。
- **本地重试**：每次失败间隔 200ms 重发，最多初发 + 3 次重试；`notify.mq.failed` 记录每次失败尝试。
- **不阻塞调用线程**：重试由独立单线程调度器（`notify-retry-`，daemon）执行。失败时业务线程和 AMQP 确认回调线程只做「安排一次延迟重试」就返回，**不 sleep、不重发**；否则在确认回调线程里睡 600ms 会堵住同一连接上其它消息的确认。应用关闭时 `shutdownNow`，来不及跑的重试按丢弃处理。
- **超限丢弃**：3 次重试仍失败 → `log.error`（只带 `type` / `recipientId` / `sourceId`，不打消息全文）+ `notify.mq.dropped` 自增，本条通知放弃。
- **拓扑与消费**（未改动）：`roam.notify.exchange → roam.notify.queue`，队列带死信参数；`RabbitNotifyConsumer` 调 `deliver` 写 `notification`，幂等靠 `uk_notify`，手动 ACK，异常 `basicNack(requeue=false)` 进死信；`RabbitNotifyDeadConsumer` 按 `x-death` 轮次重投，超过 3 次丢弃并告警。
- **指标**：`notify.mq.acked`、`notify.mq.failed`、`notify.mq.dropped`、`notify.dlq.replayed`、`notify.dlq.dropped`（`/actuator`）。
- **降级**：没有 `NotifyMqSender`（开关关闭）时 `NotifyDispatcher` 直接同步 `deliver` 写库，本地不开 RabbitMQ 也能跑。

### 取舍：允许极端情况丢失

去掉 outbox 换来的好处是业务事务里不写通知数据、不再有补发定时任务和清理任务、也不用维护 `payload` 序列化与重投状态机。代价是下面几种情况通知会永久丢失：

1. 业务事务提交后、`afterCommit` 跑完前进程崩溃；
2. broker 长时间不可用：初发与 3 次重试都失败（重试间隔合计 600ms，单次发送本身还要等连接超时；重试在后台线程，不拖慢请求）；
3. 消息一直等不到发布确认：每个 60 秒确认超时窗口算一次失败，几次超时后也会丢弃（累计可达数分钟）。

以上都会打 `notify.mq.dropped` 并留 error 日志，靠指标告警发现，不做数据库补偿。站内通知是**可丢**数据：丢一条最多让用户少看到一次「有人赞了你」，不影响帖子、评论、点赞本身；为此在业务事务里多加一张表、两个定时任务和一个状态机，成本高于收益。需要「不丢」时再引入 outbox 或事件表，而不是在这里半套实现。
