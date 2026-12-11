package com.example.seata.account.dto;

import java.math.BigDecimal;

/**
 * 账户余额响应。
 *
 * @param accountId 账户编号
 * @param availableBalance 可用余额
 * @param frozenBalance 冻结余额
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record AccountBalanceResponse(
        Long accountId,
        BigDecimal availableBalance,
        BigDecimal frozenBalance
) {
}