package com.example.seata.order.dto;

import java.math.BigDecimal;

/**
 * 订单创建响应。
 *
 * @param orderNo 订单编号
 * @param amount 订单金额
 * @param status 订单状态
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record OrderResponse(String orderNo, BigDecimal amount, String status) {
}