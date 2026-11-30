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
                     │                 └─ NotificationService.enqueue(...) / deliver(...)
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

- **自己操作自己的内容不发通知**（`actor == recipient` 直接返回）。
- 收件人不存在或内容已删，静默丢弃并打 info 日志。
- 通知内容只存一句话（"评论了你的帖子"），不存正文快照。

## 3. 接口

```java
public record NotificationVO(Long id, String type, UserBriefVO actor,
                             String sourceType, Long sourceId, Long postId,
                             String content, boolean read, LocalDateTime createdTime) {}

public interface NotificationService {
    void send(long recipientId, long actorId, String type,
              String sourceType, long sourceId, long postId, String content);
    PageResult<NotificationVO> list(long uid, String type, int page, int pageSize);
    long countUnread(long uid);
    void markRead(long uid, Collection<Long> ids);
    void markAllRead(long uid);
}
```

## 4. 失败与一致性

| 场景 | 行为 |
|---|---|
| 自己给自己 | 不发，返回 |
| 收件人等于操作者 | 不发 |
| 重复事件 | 靠 `(recipient, type, source_id, actor)` 唯一键去重，插入冲突时静默成功 |
| 通知写失败 | 不影响评论/点赞主流程：监听器内 try/catch，打 WARN |

**事务边界（对基线的显式例外）**：直连模式下通知是同一库内的插入，跟着主事务一起提交/回滚，所以用普通 `@EventListener` 同步执行，而不是 `AFTER_COMMIT`。MQ 模式下事务里只写 `notify_outbox`（同库、随主事务），真正的 MQ 发送在 `AFTER_COMMIT`，通知由消费端写（见「事务性 outbox」）。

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

## 6. 测试接缝

| 接缝 | 用例 |
|---|---|
| HTTP | `评论后_作者收到一条通知`、`自己评论自己_不产生通知`、`点赞后_作者收到LIKE`、`未读数正确`、`标记已读后未读数归零`、`重复点赞事件_只留一条通知` |

## 协调（谁给我数据 / 我给谁数据）

- **监听**：`CommentCreatedEvent`、`PostLikedEvent`（同进程同步执行，和主事务一起提交/回滚）。
- **拿**：post 域取帖子作者、comment 域取被回复评论作者、user 域取触发者资料。
- **给**：前端通知列表与未读数；不反向修改任何业务域。
- **幂等**：唯一键 `(user, type, source_id, actor)`，重复投递静默丢弃。
- **事务**：`@EventListener` 同步执行；直连模式的通知、MQ 模式的 outbox 都是同库插入，随主事务提交/回滚；MQ 发送注册到 `AFTER_COMMIT`，事务里不做网络 IO。

## MQ 异步投递（2026-11-23）

通知默认是「同一事务同步写库」；打开 `roam.notify.mq.enabled=true` 后走 RabbitMQ，并靠事务性 outbox 堵住提交后崩溃的窗口：

- **发布**：`NotificationListener`（`@EventListener`）→ `NotifyDispatcher` → `NotificationService.enqueue`（事务内只写 `notify_outbox`，**不写 notification**）→ `RabbitNotifyPublisher` → `NotifyMqSender`；
  发送注册在 `afterCommit`，**回滚不发消息**；
- **发布确认**：`publisher-confirm-type=correlated` + `mandatory=true`；
  ack 才算成功；nack、return、或 60 秒等不到确认 → 把同一条 outbox 行标记失败并退避；
- **失败重投**：`notify_outbox`（payload/status/attempts/next_retry_time），`NotifyOutboxRetryScheduler` 每 30 秒取到期的重投，
  重投同样走 `NotifyMqSender` 等确认，ack 才标 `SENT`；失败递增次数，5 次后标 `DEAD` 留人工处理；
- **拓扑**：`roam.notify.exchange`（direct）→ `roam.notify.queue`；队列带死信参数，失败重试 3 次后进 `roam.notify.dlx` → `roam.notify.dead.queue`；
- **消费**：`RabbitNotifyConsumer` 调 `NotificationService.deliver` 写 `notification`，幂等靠 `uk_notify`（重复消息命中唯一键当成功）；
  手动 ACK：成功 `basicAck`，异常 `basicNack(requeue=false)` 进死信，不在监听线程里 sleep 重试；
- **死信自动补偿**：`RabbitNotifyDeadConsumer` 消费死信队列，按 `x-death` 轮次重投回主队列；
  超过 3 次丢弃并告警，避免坏消息循环；
- **指标**：Micrometer counter —— `notify.mq.acked`、`notify.mq.failed`、`notify.dlq.replayed`、`notify.dlq.dropped`（走 `/actuator`）；
- **清理**：每天 03:30 删除 7 天前 `SENT` 的 outbox 行，`DEAD` 保留人工排查；
- **降级**：没有 MQ 发布器（开关关闭）时 `NotifyDispatcher` 直接同步写库，本地不开 RabbitMQ 也能跑。

## 事务性 outbox（2026-11-30）

解决「业务事务已提交、进程在 `afterCommit` 前崩溃或断网」时消息没发出且 outbox 无记录、通知永久丢失的问题。

- **写入时机**：MQ 模式下 `NotificationListener` 仍在业务事务内同步执行，`NotifyDispatcher` 调 `NotificationService.enqueue`，只插一条 `notify_outbox`：`status=PENDING`、`attempts=0`、`next_retry_time=now+5s`、`payload` 为序列化的 `NotifyMessage`，**不写 notification**；该行随业务事务提交/回滚。直连模式不写 outbox，由 `deliver` 直接写 `notification`。
- **发送与确认**：`NotifyDispatcher` 拿到 outbox id 后交给 `NotifyMqSender.publish`；它只注册 `afterCommit`，提交后才用 `CorrelationData` 发送，outbox id 挂在这条待确认记录上。confirm ack → `markSentById`；nack / return / 60 秒未确认 → `markFailedById`（attempts+1、按 30s×次数退避，5 次后 `DEAD`）。
- **补发**：`NotifyOutboxRetryScheduler` 每 30 秒扫 `PENDING` 且 `next_retry_time` 到期的行重发，确认 ack 才标 `SENT`。补发覆盖「提交后立刻发送失败」和「进程崩溃没跑到 afterCommit」两种情况；消费端收到消息后才写通知。
- **失败语义**：事务回滚 → outbox 行一起回滚、不发消息，也没有通知；提交后崩溃/断网 → 行留在 `PENDING` 由补发捞回；broker 长期不可用 → 5 次后 `DEAD`，此时通知尚未落库，需人工重放；MQ 关闭 → `NotifyDispatcher` 同步调 `deliver` 写库，不产生 outbox 行，与开关打开前一致。
- **幂等**：消费端与补发的重复消息都靠 `notification.uk_notify` 去重，命中唯一键当成功 ACK；不引入 Redis 标记。
