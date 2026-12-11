package com.example.seata.order.tcc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 订单 TCC 的 Try、Confirm 和 Cancel 实现。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Service
public class OrderTccActionImpl implements OrderTccAction {

    private final JdbcTemplate jdbcTemplate;

    public OrderTccActionImpl(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional
    public boolean prepare(String orderNo, BigDecimal amount) {
        String xid = RootContext.getXID();
        if (xid == null) {
            throw new IllegalStateException("缺少 Seata XID");
        }
        List<Map<String, Object>> existing = jdbcTemplate.queryForList(
                "SELECT status FROM tcc_order_log WHERE xid = ?",
                xid
        );
        if (!existing.isEmpty()) {
            String status = String.valueOf(existing.getFirst().get("status"));
            if ("ROLLED_BACK".equals(status)) {
                throw new IllegalStateException("检测到空回滚，拒绝后续 Try 请求: " + xid);
            }
            return true;
        }
        jdbcTemplate.update(
                "INSERT INTO orders (order_no, amount, status) VALUES (?, ?, ?)",
                orderNo,
                amount,
                "CREATED"
        );
        jdbcTemplate.update(
                "INSERT INTO tcc_order_log (xid, order_no, amount, status) VALUES (?, ?, ?, ?)",
                xid,
                orderNo,
                amount,
                "PREPARED"
        );
        return true;
    }

    @Override
    @Transactional
    public boolean commit(BusinessActionContext context) {
        String xid = context.getXid();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT order_no, status FROM tcc_order_log WHERE xid = ?",
                xid
        );
        if (rows.isEmpty() || !"PREPARED".equals(String.valueOf(rows.getFirst().get("status")))) {
            return true;
        }
        String orderNo = String.valueOf(rows.getFirst().get("order_no"));
        jdbcTemplate.update(
                "UPDATE tcc_order_log SET status = 'COMMITTED' WHERE xid = ?",
                xid
        );
        jdbcTemplate.update(
                "UPDATE orders SET status = 'COMPLETED' WHERE order_no = ?",
                orderNo
        );
        return true;
    }

    @Override
    @Transactional
    public boolean rollback(BusinessActionContext context) {
        String xid = context.getXid();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT order_no, status FROM tcc_order_log WHERE xid = ?",
                xid
        );
        if (rows.isEmpty()) {
            Object contextOrderNo = context.getActionContext("orderNo");
            jdbcTemplate.update(
                    "INSERT INTO tcc_order_log (xid, order_no, amount, status) VALUES (?, ?, ?, ?)",
                    xid,
                    contextOrderNo == null ? "UNKNOWN-" + xid : String.valueOf(contextOrderNo),
                    BigDecimal.ZERO,
                    "ROLLED_BACK"
            );
            return true;
        }
        Map<String, Object> row = rows.getFirst();
        if ("PREPARED".equals(String.valueOf(row.get("status")))) {
            String orderNo = String.valueOf(row.get("order_no"));
            jdbcTemplate.update("DELETE FROM orders WHERE order_no = ?", orderNo);
            jdbcTemplate.update(
                    "UPDATE tcc_order_log SET status = 'ROLLED_BACK' WHERE xid = ?",
                    xid
            );
        }
        return true;
    }
}