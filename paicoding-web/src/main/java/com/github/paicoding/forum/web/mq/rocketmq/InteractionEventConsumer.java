package com.github.paicoding.forum.web.mq.rocketmq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.paicoding.forum.api.model.event.InteractionEvent;
import com.github.paicoding.forum.api.model.vo.notify.NotifyMsgEvent;
import com.github.paicoding.forum.core.cache.RedisClient;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * RocketMQ 互动事件消费者。
 * <p>
 * - eventId + Redis SETNX 做消费幂等；
 * - 消费失败抛出异常，由 RocketMQ 自动重试，超过最大重试次数后进入 %DLQ% 死信队列；
 * - 消费成功后重新发布 Spring 事件，复用已有的通知、计数、活跃榜监听器。
 *
 * @author Cxy
 */
@Slf4j
@Component
@ConditionalOnExpression("'${rocketmq.enabled:false}' == 'true' and '${rocketmq.name-server:}' != ''")
@RocketMQMessageListener(
        topic = "${rocketmq.interaction.topic:pai_coding_interaction}",
        consumerGroup = "${rocketmq.interaction.consumer-group:pai_coding_interaction_consumer}",
        consumeThreadNumber = 4,
        consumeThreadMax = 8,
        maxReconsumeTimes = 16
)
public class InteractionEventConsumer implements RocketMQListener<InteractionEvent> {

    private static final String IDEMPOTENT_KEY_PREFIX = "mq:interaction:idempotent:";
    private static final long IDEMPOTENT_EXPIRE_SECONDS = 24 * 60 * 60L;

    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    public InteractionEventConsumer(ObjectMapper objectMapper, ApplicationEventPublisher eventPublisher) {
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public void onMessage(InteractionEvent event) {
        if (event == null || event.getNotifyType() == null) {
            return;
        }
        String idempotentKey = IDEMPOTENT_KEY_PREFIX + event.getEventId();
        if (!Boolean.TRUE.equals(RedisClient.setIfAbsent(idempotentKey, "1", IDEMPOTENT_EXPIRE_SECONDS))) {
            log.info("互动事件重复消费，直接忽略, eventId={}", event.getEventId());
            return;
        }

        try {
            Object content = deserializeContent(event);
            eventPublisher.publishEvent(new NotifyMsgEvent<>(this, event.getNotifyType(), content));
            log.info("互动事件消费成功, eventId={}, type={}", event.getEventId(), event.getNotifyType());
        } catch (Exception e) {
            // 处理失败时删除幂等键，让 RocketMQ 重试时还能继续处理
            RedisClient.del(idempotentKey);
            log.error("互动事件消费失败, eventId={}, type={}", event.getEventId(), event.getNotifyType(), e);
            throw new RuntimeException("消费互动事件失败", e);
        }
    }

    private Object deserializeContent(InteractionEvent event) throws ClassNotFoundException {
        if (event.getContent() == null) {
            return null;
        }
        if (event.getContentClass() == null) {
            return event.getContent();
        }
        Class<?> clazz = Class.forName(event.getContentClass());
        return objectMapper.convertValue(event.getContent(), clazz);
    }
}
