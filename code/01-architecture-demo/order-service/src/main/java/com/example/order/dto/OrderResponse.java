package com.example.order.dto;

/**
 * 订单聚合响应模型。
 *
 * @param orderId 订单编号
 * @param user 下单用户
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record OrderResponse(Long orderId, UserResponse user) {
}