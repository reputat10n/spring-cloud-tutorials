package com.example.seata.order.client;

import java.math.BigDecimal;
import java.util.Map;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 账户服务 Feign 客户端。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@FeignClient(name = "seata-account-service")
public interface AccountClient {

    @PostMapping("/accounts/tcc/prepare")
    Map<String, Object> prepare(@RequestParam("amount") BigDecimal amount);
}