package com.example.seata.account.tcc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 账户 TCC 的 Try、Confirm 和 Cancel 实现。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Service
public class AccountTccActionImpl implements AccountTccAction {

    private static final long ACCOUNT_ID = 1L;

    private final JdbcTemplate jdbcTemplate;

    public AccountTccActionImpl(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional
    public boolean prepare(BigDecimal amount) {
        String xid = RootContext.getXID();
        if (xid == null) {
            throw new IllegalStateException("缺少 Seata XID");
        }
        List<Map<String, Object>> existing = jdbcTemplate.queryForList(
                "SELECT status FROM tcc_account_log WHERE xid = ?",
                xid
        );
        if (!existing.isEmpty()) {
            String status = String.valueOf(existing.getFirst().get("status"));
            if ("ROLLED_BACK".equals(status)) {
                throw new IllegalStateException("检测到空回滚，拒绝后续 Try 请求: " + xid);
            }
            return true;
        }
        int updated = jdbcTemplate.update(
                "UPDATE account SET available_balance = available_balance - ?, " +
                        "frozen_balance = frozen_balance + ? " +
                        "WHERE id = ? AND available_balance >= ?",
                amount,
                amount,
                ACCOUNT_ID,
                amount
        );
        if (updated == 0) {
            throw new IllegalStateException("账户余额不足: amount=" + amount);
        }
        jdbcTemplate.update(
                "INSERT INTO tcc_account_log (xid, amount, status) VALUES (?, ?, ?)",
                xid,
                amount,
                "PREPARED"
        );
        return true;
    }

    @Override
    @Transactional
    public boolean commit(BusinessActionContext context) {
        String xid = context.getXid();
        BigDecimal amount = jdbcTemplate.query(
                "SELECT amount FROM tcc_account_log WHERE xid = ?",
                rs -> rs.next() ? rs.getBigDecimal("amount") : null,
                xid
        );
        int updated = jdbcTemplate.update(
                "UPDATE tcc_account_log SET status = 'COMMITTED' " +
                        "WHERE xid = ? AND status = 'PREPARED'",
                xid
        );
        if (updated > 0 && amount != null) {
            jdbcTemplate.update(
                    "UPDATE account SET frozen_balance = frozen_balance - ? WHERE id = ?",
                    amount,
                    ACCOUNT_ID
            );
        }
        return true;
    }

    @Override
    @Transactional
    public boolean rollback(BusinessActionContext context) {
        String xid = context.getXid();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT amount, status FROM tcc_account_log WHERE xid = ?",
                xid
        );
        if (rows.isEmpty()) {
            jdbcTemplate.update(
                    "INSERT INTO tcc_account_log (xid, amount, status) VALUES (?, ?, ?)",
                    xid,
                    BigDecimal.ZERO,
                    "ROLLED_BACK"
            );
            return true;
        }
        Map<String, Object> row = rows.getFirst();
        if ("PREPARED".equals(String.valueOf(row.get("status")))) {
            BigDecimal amount = (BigDecimal) row.get("amount");
            jdbcTemplate.update(
                    "UPDATE account SET available_balance = available_balance + ?, " +
                            "frozen_balance = frozen_balance - ? WHERE id = ?",
                    amount,
                    amount,
                    ACCOUNT_ID
            );
            jdbcTemplate.update(
                    "UPDATE tcc_account_log SET status = 'ROLLED_BACK' WHERE xid = ?",
                    xid
            );
        }
        return true;
    }
}