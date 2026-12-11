package com.example.order.client;

import com.example.order.config.FeignLabConfiguration;
import com.example.order.dto.FeignEchoResponse;
import com.example.order.dto.FeignRetryResponse;
import com.example.order.dto.UserResponse;
import java.util.Map;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 通过服务名调用用户服务。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@FeignClient(
        name = "user-service",
        contextId = "userClient",
        configuration = FeignLabConfiguration.class
)
public interface UserClient {

    @GetMapping("/users/{id}")
    UserResponse getUser(@PathVariable("id") Long id);

    @GetMapping("/lab/feign/echo")
    FeignEchoResponse echo();

    @GetMapping("/lab/feign/delay")
    FeignEchoResponse delay(@RequestParam("millis") long millis);

    @GetMapping("/lab/feign/fail")
    Map<String, Object> fail(@RequestParam("status") int status);

    @GetMapping("/lab/feign/retry")
    FeignRetryResponse retry(
            @RequestParam("key") String key,
            @RequestParam("failures") int failures
    );
}