package com.example.seata.account.service;

import com.example.seata.account.dto.AccountBalanceResponse;
import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 账户查询服务。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Service
public class AccountService {

    private static final long ACCOUNT_ID = 1L;

    private final JdbcTemplate jdbcTemplate;

    public AccountService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public AccountBalanceResponse getBalance() {
        return jdbcTemplate.queryForObject(
                "SELECT available_balance, frozen_balance FROM account WHERE id = ?",
                (rs, rowNum) -> new AccountBalanceResponse(
                        ACCOUNT_ID,
                        rs.getBigDecimal("available_balance"),
                        rs.getBigDecimal("frozen_balance")
                ),
                ACCOUNT_ID
        );
    }
}