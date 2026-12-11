package com.example.seata.account.exception;

/**
 * 账户余额不足异常。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public class InsufficientBalanceException extends RuntimeException {

    public InsufficientBalanceException(String message) {
        super(message);
    }
}