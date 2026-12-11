package com.example.stream.model;

import java.math.BigDecimal;

/**
 * 订单事件。
 *
 * @param eventId 事件唯一标识
 * @param orderId 订单编号
 * @param amount 订单金额
 * @param fail 是否模拟消费失败
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
public record OrderEvent(
        String eventId,
        String orderId,
        BigDecimal amount,
        boolean fail
) {
}