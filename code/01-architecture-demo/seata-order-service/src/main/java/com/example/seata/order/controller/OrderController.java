package com.example.seata.order.controller;

import com.example.seata.order.dto.OrderResponse;
import com.example.seata.order.service.OrderTransactionService;
import feign.FeignException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Seata 订单实验接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/seata")
public class OrderController {

    private final OrderTransactionService orderService;

    private final JdbcTemplate jdbcTemplate;

    public OrderController(OrderTransactionService orderService, JdbcTemplate jdbcTemplate) {
        this.orderService = orderService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostMapping("/orders")
    public OrderResponse createOrder(
            @RequestParam BigDecimal amount,
            @RequestParam(defaultValue = "false") boolean failAfterDebit) {
        return orderService.createOrder(amount, failAfterDebit);
    }

    @GetMapping("/orders")
    public List<Map<String, Object>> orders() {
        return jdbcTemplate.queryForList("SELECT * FROM orders ORDER BY created_at");
    }

    @GetMapping("/state")
    public Map<String, Object> state() {
        Integer orderCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders",
                Integer.class
        );
        Integer undoLogCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tcc_order_log",
                Integer.class
        );
        return Map.of(
                "orderCount", orderCount == null ? 0 : orderCount,
                "tccLogCount", undoLogCount == null ? 0 : undoLogCount
        );
    }

    @ExceptionHandler(FeignException.class)
    public ResponseEntity<Map<String, Object>> handleFeign(FeignException exception) {
        HttpStatus status = exception.status() == 409
                ? HttpStatus.CONFLICT
                : HttpStatus.BAD_GATEWAY;
        return ResponseEntity.status(status)
                .body(Map.of(
                        "error", "ACCOUNT_BRANCH_FAILED",
                        "message", exception.getMessage()
                ));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleBusinessFailure(
            IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of(
                        "error", "ORDER_BUSINESS_FAILED",
                        "message", exception.getMessage()
                ));
    }
}