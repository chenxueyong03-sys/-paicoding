# 技术派内容社区（paicoding）— 后端架构改造版

基于开源项目 [paicoding](https://github.com/itwanger/paicoding)（Apache-2.0，原作者：技术派团队）的 Spring Boot 3 + Vue 3 分支，聚焦后端读链路、互动链路与搜索链路的架构改造。原项目已具备文章、评论、点赞、收藏、关注、通知、搜索、Redis 单级缓存、RabbitMQ 通知与 WebSocket 聊天等能力；本仓库在此基础上完成以下增强。

## 后端能力

- **多级缓存与热点保护**：文章详情使用 Caffeine 本地缓存 + Redis 二级缓存，随机 TTL 打散集中过期、空值缓存防穿透、互斥重建锁防击穿；审核中文章不进共享缓存，避免内容串缓存。
- **阅读计数聚合回写**：文章/作者阅读数实时写 Redis，定时批量 upsert MySQL，把每次阅读一次写库降为每 30 秒一批；失败保留增量下一轮重试。
- **互动事件异步化**：点赞、收藏、评论、关注、注册统一抽象为领域事件接入 RocketMQ，消费端用全局唯一事件标识做 24 小时幂等，异常重试、超阈值进死信队列；消息服务不可用时降级本地事件。
- **通知实时化**：未读数由每次全表统计改为 Redis 哈希按 6 类维护，未命中回填数据库，已读按类型扣减防负数；通知落库后经 WebSocket/STOMP 推送到用户专属 topic，前端角标实时更新。
- **Elasticsearch 搜索闭环**：在原有下拉搜索基础上补齐索引创建/删除/全量重建，文章变更事务提交后增量同步索引；完整搜索从数据库模糊查询切到 ES，ES 不可用时自动回退 MySQL。

改造范围、核心文件、设计取舍与本地验证结果见 [docs/architecture-upgrade.md](docs/architecture-upgrade.md)。

## 技术栈

Java 17 · Spring Boot 3 · MyBatis-Plus · MySQL 8 · Redis · Caffeine · RocketMQ · RabbitMQ（原项目） · Elasticsearch · WebSocket/STOMP · Vue 3

## 快速开始

```bash
# 1. 初始化数据库（表结构与初始数据由 Liquibase 启动时自动创建）
CREATE DATABASE pai_coding DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

# 2. 按 docs/architecture-upgrade.md 修改 dev 环境的数据库与 Redis 连接配置

# 3. 启动后端（默认端口 8081）
mvn -pl paicoding-web -am -Dmaven.test.skip=true install
mvn -pl paicoding-web -Dmaven.test.skip=true spring-boot:run

# 4. 启动前端
cd pai-coding-front && npm install && npm run dev
```

RocketMQ 与 Elasticsearch 默认关闭，互动事件走本地 Spring 事件、搜索回退 MySQL，便于本地零依赖启动；启用方式见 [docs/architecture-upgrade.md](docs/architecture-upgrade.md) 第 3.6、3.7 节。

## 项目结构

```
paicoding
├── pai-coding-front -- Vue 3 前端
├── paicoding-api    -- 通用枚举、实体、DO/DTO/VO
├── paicoding-core   -- 核心工具与通用组件（缓存、搜索、推荐等）
├── paicoding-service-- 业务逻辑与数据访问
└── paicoding-web    -- HTTP 入口、启动类、鉴权与全局异常处理
```

## 来源与许可

本项目基于开源项目 [paicoding](https://github.com/itwanger/paicoding) 改造，遵循原项目的 [Apache License 2.0](License)。原项目文档与部署脚本见 `docs/` 目录。
