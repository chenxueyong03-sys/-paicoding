package com.github.paicoding.forum.service.mq.impl;

import com.github.paicoding.forum.api.model.enums.NotifyTypeEnum;
import com.github.paicoding.forum.api.model.event.InteractionEvent;
import com.github.paicoding.forum.api.model.vo.notify.NotifyMsgEvent;
import com.github.paicoding.forum.service.mq.InteractionEventPublisher;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * 互动事件发布器：优先 RocketMQ，失败或未开启时降级为本地事件。
 *
 * @author Cxy
 */
@Slf4j
@Service
public class InteractionEventPublisherImpl implements InteractionEventPublisher {

    private final ObjectProvider<RocketMQTemplate> rocketMQTemplateProvider;
    private final ApplicationEventPublisher localEventPublisher;

    @Value("${rocketmq.enabled:false}")
    private boolean rocketMqEnabled;

    @Value("${rocketmq.interaction.topic:pai_coding_interaction}")
    private String interactionTopic;

    public InteractionEventPublisherImpl(ObjectProvider<RocketMQTemplate> rocketMQTemplateProvider,
                                         ApplicationEventPublisher localEventPublisher) {
        this.rocketMQTemplateProvider = rocketMQTemplateProvider;
        this.localEventPublisher = localEventPublisher;
    }

    @Override
    public void publish(NotifyTypeEnum notifyType, Object content) {
        if (notifyType == null) {
            return;
        }
        if (rocketMqEnabled) {
            RocketMQTemplate template = rocketMQTemplateProvider.getIfAvailable();
            if (template != null) {
                try {
                    template.convertAndSend(interactionTopic, InteractionEvent.of(notifyType, content));
                    return;
                } catch (Exception e) {
                    // MQ 不可用时不能丢互动事件，降级为本地事件继续处理
                    log.error("RocketMQ 发送互动事件失败，降级为本地事件, type={}", notifyType, e);
                }
            }
        }
        localEventPublisher.publishEvent(new NotifyMsgEvent<>(this, notifyType, content));
    }
}
