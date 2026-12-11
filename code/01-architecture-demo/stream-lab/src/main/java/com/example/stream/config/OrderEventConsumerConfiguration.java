package com.example.stream.config;

import com.example.stream.model.OrderEvent;
import com.example.stream.service.OrderEventStateService;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 消息消费者配置。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
@Configuration
public class OrderEventConsumerConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OrderEventConsumerConfiguration.class);

    @Bean
    public Consumer<OrderEvent> orderEventConsumer(OrderEventStateService stateService) {
        return event -> {
            log.info("订单消费者收到消息: {}", event);
            if (event.fail()) {
                throw new IllegalStateException("模拟订单消息处理失败: " + event.eventId());
            }
            boolean processed = stateService.processOnce(
                    event.eventId(),
                    event.orderId(),
                    "orderEventConsumer"
            );
            log.info("订单消息处理完成: eventId={}, processed={}", event.eventId(), processed);
        };
    }

    @Bean
    public Consumer<OrderEvent> auditOrderConsumer(OrderEventStateService stateService) {
        return event -> {
            boolean processed = stateService.processOnce(
                    event.eventId(),
                    event.orderId(),
                    "auditOrderConsumer"
            );
            log.info("审计消费者处理消息: eventId={}, processed={}", event.eventId(), processed);
        };
    }
}