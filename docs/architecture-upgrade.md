# 技术派（paicoding）架构改造说明

> 本文档说明本仓库相对原版 paicoding 的改造范围与设计取舍。

## 1. 项目定位

把原项目从“论坛 Demo”改造成 **内容社区 / 高并发互动** 项目：

- 原项目：文章、评论、点赞、收藏、关注、通知、搜索。
- 改造后重点：**热点文章多级缓存、阅读数聚合回写、互动链路 MQ 化、通知实时化、ES 搜索闭环**。
- 重点突出“社区内容 + 互动 + 高并发读”，与其他业务型项目形成区分。

## 2. 已落地改造

### P0-1 文章详情多级缓存 + 阅读数 Redis 聚合批量回写

核心文件：

- `paicoding-service/src/main/java/com/github/paicoding/forum/service/article/cache/ArticleCacheManager.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/article/service/impl/ArticleReadServiceImpl.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/statistics/service/impl/CountServiceImpl.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/article/repository/mapper/ReadCountMapper.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/article/repository/dao/ArticleDao.java`

实现要点：

1. 文章详情采用 **Caffeine 本地缓存 + Redis 二级缓存**。
2. Redis key 增加随机 TTL，避免同一批热点文章同时失效。
3. 不存在的文章写入 60 秒空值缓存，防止缓存穿透。
4. 缓存重建使用 Redis `SETNX` 分布式锁，避免热点 key 失效瞬间大量请求打到 MySQL。
5. 审核中的文章不进入共享缓存，避免把用户相关内容缓存给其他用户。
6. 阅读数不再同步更新 MySQL，而是：
   - Redis Hash 实时累加文章/作者阅读数；
   - `article_read_delta` 保存待回写增量；
   - `article_read_dirty` Set 保存有增量的文章；
   - `@Scheduled` 每 30 秒批量 upsert 到 `read_count`；
   - 回写成功后按实际增量扣减，失败保留增量下一轮重试。
7. `read_count` 依赖唯一键 `(document_id, document_type)`，SQL 使用 `INSERT ... ON DUPLICATE KEY UPDATE cnt = cnt + VALUES(cnt)`，保证并发安全。

### P0-2 互动链路 RocketMQ 化 + 幂等 / 重试 / 死信

核心文件：

- `paicoding-api/src/main/java/com/github/paicoding/forum/api/model/event/InteractionEvent.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/mq/InteractionEventPublisher.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/mq/impl/InteractionEventPublisherImpl.java`
- `paicoding-web/src/main/java/com/github/paicoding/forum/web/mq/rocketmq/InteractionEventConsumer.java`
- `paicoding-web/src/main/resources/application-rocketmq.yml`
- `paicoding-web/src/main/java/com/github/paicoding/forum/web/config/RocketMqEnabledConfiguration.java`

实现要点：

1. 点赞、收藏、评论、关注、注册统一发布 `InteractionEvent`。
2. RocketMQ 开启时走 `RocketMQTemplate`；未开启或发送失败时自动降级为 Spring 本地事件，保证本地开箱即用。
3. 消费者使用 `eventId + Redis SETNX` 做幂等，幂等键 24 小时过期。
4. 消费失败删除幂等键并抛异常，交给 RocketMQ 重试；`maxReconsumeTimes=16`，超过后进入死信队列。
5. 消费成功后重新发布 Spring 事件，复用原有通知、计数、活跃榜监听器。
6. RocketMQ 官方 starter 只要检测到 `rocketmq.name-server` 存在（即使是空串）就会创建并启动 Producer。项目通过 `@SpringBootApplication(exclude = RocketMQAutoConfiguration.class)` + 按需 `@Import` 解决本地未安装 RocketMQ 时启动失败的问题。

### P1-1 通知 WebSocket / STOMP 实时化 + Redis 未读数

核心文件：

- `paicoding-service/src/main/java/com/github/paicoding/forum/service/notify/service/impl/NotifyServiceImpl.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/notify/service/impl/NotifyMsgListener.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/notify/event/NotifyCreatedEvent.java`
- `paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/notice/NotifyWebSocketListener.java`
- `paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/chat/stomp/WsChatConfig.java`
- `pai-coding-front/src/components/layout/HeaderBar.vue`

实现要点：

1. 未读数从“每次 count(*)”改为 Redis Hash：`notify_unread:{userId}`，按 comment/reply/praise/collect/follow/system 分字段。
2. Redis 未命中时从 DB 回填，并把 0 值也写入，避免反复查库。
3. 通知落库后未读数 +1，并发布 `NotifyCreatedEvent`。
4. WebSocket 监听器向 `/topic/notice/{userId}` 推送消息。
5. 前端登录后连接 `/ws/notice`，订阅自己的 topic，收到消息后角标 +1。
6. 通知列表标记已读时，按实际未读类型扣减 Redis 计数，避免负数。
7. `/ws/notice` 复用现有 STOMP 握手鉴权；非聊天端点订阅时跳过聊天历史推送。

### P1-2 Elasticsearch 搜索闭环

核心文件：

- `paicoding-service/src/main/java/com/github/paicoding/forum/service/article/search/ArticleSearchService.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/article/search/impl/ArticleSearchServiceImpl.java`
- `paicoding-service/src/main/java/com/github/paicoding/forum/service/article/search/ArticleSearchEventListener.java`
- `paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/search/rest/SearchRestController.java`

实现要点：

1. 基于 ES 6.8.2 `RestHighLevelClient` 实现索引创建、文章索引、删除、下拉搜索、完整搜索、全量重建。
2. 文章上线/下线/删除/审核后通过事务事件同步 ES，`AFTER_COMMIT` 避免事务回滚产生脏索引。
3. 文章创建时只有 ONLINE 状态才发布上线事件，审核文章不会进入 ES 索引。
4. 搜索优先 ES；ES 关闭或异常时自动回退 MySQL LIKE，保证本地无 ES 也能用。
4. 新增 `/search/api/list` 完整搜索接口；原有 `/search/api/hint` 下拉框接口保留。

## 3. 启动步骤

### 3.1 环境

- JDK 17（项目 `maven.compiler.source/target=17`）。
- MySQL 8.x。
- Redis 6/7。
- Node.js 20+（前端）。
- 可选：RocketMQ 4.9+、Elasticsearch 6.8.2。

### 3.2 初始化数据库

```sql
CREATE DATABASE pai_coding DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
```

表结构和初始数据由 Liquibase 在启动时自动创建。

### 3.3 修改本地连接配置

`paicoding-web/src/main/resources-env/dev/application-dal.yml`：

```yaml
spring:
  datasource:
    url: jdbc:mysql://localhost:3306/pai_coding?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai
    username: root
    password: 123456
  data:
    redis:
      host: localhost
      port: 6379
      password: 123456
```

如果本地 Redis 没有密码，把 `password` 改为空：

```yaml
      password:
```

### 3.4 后端启动

标准方式：

```bash
mvn -pl paicoding-web -am -Dmaven.test.skip=true install
mvn -pl paicoding-web -Dmaven.test.skip=true spring-boot:run
```

说明：

- `-Dmaven.test.skip=true` 同时跳过测试编译。项目测试里有 Groovy/Spock，JDK 21 下 Groovy 3 会报 `Unsupported class file major version 65`；JDK 17 下可去掉该参数。
- 如果使用 JDK 21 编译主代码，需要额外加 `-Dlombok.version=1.18.36`。
- 在 Windows 上如果 `spring-boot:run` 报 `CreateProcess error=206`（命令行过长），直接用 IDEA 运行 `QuickForumApplication`，或使用 `java @argfile` 方式启动。
- 默认端口 `8081`，启动成功后访问 `http://127.0.0.1:8081`。

### 3.5 前端启动

```bash
cd pai-coding-front
npm install
npm run dev
```

前端 WebSocket 地址在 `pai-coding-front/src/http/URL.ts`：

```ts
export const BASE_URL = "http://localhost:8081"
export const WS_URL = "ws://localhost:8081"
```

### 3.6 开启 RocketMQ

默认关闭，互动事件走本地 Spring 事件，不需要安装 RocketMQ。

开启方式：

```bash
# Windows PowerShell
$env:ROCKETMQ_ENABLED="true"
$env:ROCKETMQ_NAME_SERVER="127.0.0.1:9876"
```

或启动参数：

```bash
--rocketmq.enabled=true --rocketmq.name-server=127.0.0.1:9876
```

需要先启动 RocketMQ NameServer 和 Broker。默认 topic：

- `pai_coding_interaction`
- consumer group：`pai_coding_interaction_consumer`

如果 Broker 关闭了自动创建 topic，需要手动创建：

```bash
mqadmin updateTopic -n 127.0.0.1:9876 -c DefaultCluster -t pai_coding_interaction
```

### 3.7 开启 Elasticsearch

默认关闭，搜索走 MySQL。

`paicoding-web/src/main/resources-env/dev/application-dal.yml`：

```yaml
elasticsearch:
  open: true
  hosts: 127.0.0.1:9200
```

项目按 ES 6.8.2 的 `RestHighLevelClient` 编写。首次索引文章时会自动创建 `article` 索引；历史文章可通过 `ArticleSearchService#rebuildIndex()` 全量重建。

## 4. 本次验证结果

本机使用 JDK 21 + Lombok 1.18.36 验证：

- `mvn -pl paicoding-web -am -Dmaven.test.skip=true compile` 通过。
- `mvn -pl paicoding-web -am -Dmaven.test.skip=true install` 通过。
- 应用启动成功：`Started QuickForumApplication ...`。
- 文章详情接口 `GET /article/api/data/detail/1` 正常返回。
- 连续访问文章详情，阅读数从 1 增加到 2。
- Redis 中 `pai_article_statistic_1` 的 `readCount` 为 2。
- 定时任务把增量回写 MySQL，`read_count` 表中文章 1 的 `cnt=2`，Redis delta 被清理。
- 不存在的文章返回错误，同时写入 `pai_article_info_null:{articleId}`，TTL 60 秒。
- 搜索接口在 ES 关闭时正常回退 MySQL：
  - `GET /search/api/hint?key=Java` 返回 1 条；
  - `GET /search/api/list?key=Java&page=1&size=5` 返回 2 条。
- 文章 14 清理缓存后重新访问，`article_info:14` TTL 约 1825 秒，`pai_article_info_rebuild_lock:14` 请求结束后为 0，重建锁能正常释放。
- 登录 admin 后调用 `/comment/api/save`，`notify_msg` 新增未读记录，Redis `pai_notify_unread:1` 的 `comment` 字段 +1；随后调用 `/notice/api/messages`，未读记录置为已读，`comment` 计数扣减为 0。
- 使用登录态 Cookie 连接 `ws://127.0.0.1:8081/ws/notice`，STOMP `CONNECT` 返回 `CONNECTED`；订阅 `/topic/notice/1` 后再次发表评论，客户端收到 `MESSAGE`，payload 包含 `msgId/type/msg/relatedId/notifyUserId/timestamp`。
- WebSocket/STOMP broker 正常启动，`/ws/notice` 端点已注册。

未做端到端验证的部分：

- RocketMQ 实际 broker 消费/重试/死信（本机未启动 RocketMQ）。
- Elasticsearch 实际索引/检索（本机未启动 ES 6.8.2）。

## 5. 项目描述

**技术派内容社区（Spring Boot 3 + Vue 3 + MySQL + Redis + RocketMQ + Elasticsearch）**

- 负责文章详情读链路优化：设计 Caffeine + Redis 两级缓存，加入随机 TTL、空值缓存、SETNX 重建锁，降低热点文章失效时的数据库冲击。
- 设计阅读数 Redis 聚合方案：文章/作者阅读数实时写 Redis，定时批量 upsert MySQL，失败保留增量重试，避免高频写库。
- 将点赞、收藏、评论、关注、注册等互动事件接入 RocketMQ，消费端用 Redis SETNX 幂等、异常重试、死信队列兜底，并保留本地事件降级。
- 实现通知实时化：Redis Hash 维护分类未读数，通知落库后通过 STOMP 推送到 `/topic/notice/{userId}`，前端实时更新未读角标。
- 接入 Elasticsearch 完成文章搜索闭环，文章变更事务提交后同步索引，ES 不可用时自动回退 MySQL。

## 6. 设计取舍

### Q1：为什么文章详情要本地缓存 + Redis？

本地缓存抗单机热点，Redis 做多实例共享。只加本地缓存会有一致性问题，只加 Redis 仍有网络开销。用 Caffeine 10 秒短 TTL 控制多实例下的数据新鲜度，写文章/上下线/删除时主动失效。

### Q2：缓存穿透、击穿、雪崩分别怎么处理？

- 穿透：不存在的文章写空值缓存 60 秒。
- 击穿：热点 key 失效时用 Redis SETNX 重建锁，只放一个请求回源，其余短暂等待后重试缓存。
- 雪崩：Redis TTL 加 0~300 秒随机抖动，避免同一批 key 同时过期。

### Q3：阅读数为什么要先写 Redis 再批量回写？

文章详情是高频读场景，每次阅读同步 `update read_count` 会把数据库打满。Redis 聚合后每 30 秒批量 upsert，把 N 次写变成 1 次批量 SQL。失败时不扣减增量，下一轮继续重试。

### Q4：批量回写怎么保证不丢、不重复？

先读增量，DB 成功后再 `hIncrBy -delta` 扣减；回写期间新增的阅读会继续累加，不会被这次扣减影响。极端情况下进程在 DB 成功后、扣减前宕机，会重复回写一次，属于 at-least-once，业务上比丢数据更可接受。

### Q5：RocketMQ 消费幂等怎么做的？

每条互动事件生成 UUID `eventId`，消费前 `SETNX mq:interaction:idempotent:{eventId}`，24 小时过期。重复消息直接忽略；处理失败删除幂等键并抛异常，让 RocketMQ 重试。

### Q6：RocketMQ 发送失败怎么办？

发布器优先 `RocketMQTemplate.convertAndSend`，异常时降级发布本地 `NotifyMsgEvent`。这样 MQ 故障不会导致点赞、评论等互动通知直接丢失。

### Q7：通知未读数为什么用 Redis Hash？

未读数按类型分字段，查询一次 `HGETALL` 就能拿到全部类型；已读时按类型扣减，避免每次 `count(*)`。Redis 未命中时从 DB 回填，0 值也写入，防止缓存空窗反复查库。

### Q8：ES 和 MySQL 数据一致性怎么保证？

文章变更使用 `@TransactionalEventListener(phase = AFTER_COMMIT)`，事务提交后才同步 ES，避免事务回滚导致 ES 脏数据。ES 异常只记录日志，不影响主流程；搜索侧 ES 不可用时回退 MySQL。

## 7. 完整改动


主要改动文件：

```text
pai-coding-front/src/components/layout/HeaderBar.vue
paicoding-api/src/main/java/com/github/paicoding/forum/api/model/event/InteractionEvent.java
paicoding-core/src/main/java/com/github/paicoding/forum/core/cache/RedisClient.java
paicoding-core/src/main/java/com/github/paicoding/forum/core/config/ArticleCacheProperties.java
paicoding-service/pom.xml
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/cache/ArticleCacheManager.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/repository/dao/ArticleDao.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/repository/mapper/ReadCountMapper.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/search/ArticleSearchEventListener.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/search/ArticleSearchService.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/search/impl/ArticleSearchServiceImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/service/impl/ArticleReadServiceImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/service/impl/ArticleSettingServiceImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/article/service/impl/ArticleWriteServiceImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/comment/service/impl/CommentWriteServiceImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/mq/InteractionEventPublisher.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/mq/impl/InteractionEventPublisherImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/notify/event/NotifyCreatedEvent.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/notify/service/NotifyService.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/notify/service/impl/NotifyMsgListener.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/notify/service/impl/NotifyServiceImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/rank/service/listener/UserActivityListener.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/statistics/constants/CountConstants.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/statistics/service/impl/CountServiceImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/user/service/relation/UserRelationServiceImpl.java
paicoding-service/src/main/java/com/github/paicoding/forum/service/user/service/user/RegisterServiceImpl.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/QuickForumApplication.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/config/RocketMqEnabledConfiguration.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/article/rest/ArticleRestController.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/chat/stomp/AuthInChannelInterceptor.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/chat/stomp/WsChatConfig.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/comment/rest/CommentRestController.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/notice/NotifyWebSocketListener.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/controller/search/rest/SearchRestController.java
paicoding-web/src/main/java/com/github/paicoding/forum/web/mq/rocketmq/InteractionEventConsumer.java
paicoding-web/src/main/resources/application-rocketmq.yml
paicoding-web/src/main/resources/application.yml
pom.xml
```
