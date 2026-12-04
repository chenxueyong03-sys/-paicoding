package com.github.paicoding.forum.service.mq;

import com.github.paicoding.forum.api.model.enums.NotifyTypeEnum;

/**
 * 互动事件发布器。
 * <p>
 * 生产环境使用 RocketMQ；本地未启动 RocketMQ 时自动降级为 Spring 进程内事件，
 * 保证项目开箱即用。
 *
 * @author Cxy
 */
public interface InteractionEventPublisher {

    /**
     * 发布互动事件
     *
     * @param notifyType 事件类型
     * @param content    事件内容，必须可被 Jackson 序列化
     */
    void publish(NotifyTypeEnum notifyType, Object content);
}
