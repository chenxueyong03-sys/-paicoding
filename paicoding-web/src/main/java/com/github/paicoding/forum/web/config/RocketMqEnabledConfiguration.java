package com.github.paicoding.forum.web.config;

import org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * RocketMQ 按需启用配置。
 * <p>
 * RocketMQ 官方 starter 只要检测到 {@code rocketmq.name-server} 这个 key 存在（即使是空串）就会创建
 * DefaultMQProducer 并启动，导致本地没有 RocketMQ 时应用启动失败。因此这里把官方自动配置从主启动类中
 * 排除，仅在 {@code rocketmq.enabled=true} 时显式导入，保证本地开发可以默认降级为 Spring 本地事件。
 *
 * @author Cxy
 */
@Configuration
@ConditionalOnProperty(prefix = "rocketmq", name = "enabled", havingValue = "true")
@Import(RocketMQAutoConfiguration.class)
public class RocketMqEnabledConfiguration {
}
