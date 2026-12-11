package com.example.seata.order.service;

import com.example.seata.order.client.AccountClient;
import com.example.seata.order.dto.OrderResponse;
import com.example.seata.order.tcc.OrderTccAction;
import java.math.BigDecimal;
import java.util.UUID;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.stereotype.Service;

/**
 * 全局事务订单服务。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Service
public class OrderTransactionService {

    private final OrderTccAction orderTccAction;

    private final AccountClient accountClient;

    public OrderTransactionService(OrderTccAction orderTccAction, AccountClient accountClient) {
        this.orderTccAction = orderTccAction;
        this.accountClient = accountClient;
    }

    @GlobalTransactional(name = "seata-create-order-tcc", rollbackFor = Exception.class)
    public OrderResponse createOrder(BigDecimal amount, boolean failAfterDebit) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("订单金额必须大于 0");
        }
        String orderNo = UUID.randomUUID().toString();
        orderTccAction.prepare(orderNo, amount);
        accountClient.prepare(amount);

        if (failAfterDebit) {
            throw new IllegalStateException("模拟扣款后的业务失败，触发全局回滚");
        }
        return new OrderResponse(orderNo, amount, "COMMITTED");
    }
}