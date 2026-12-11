package com.example.order.controller;

import com.example.order.client.UserClient;
import com.example.order.dto.FeignEchoResponse;
import com.example.order.dto.FeignRetryResponse;
import com.example.order.exception.RemoteServiceException;
import feign.FeignException;
import feign.RetryableException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * OpenFeign 服务调用实验接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/feign-lab")
public class FeignLabController {

    private final UserClient userClient;

    public FeignLabController(UserClient userClient) {
        this.userClient = userClient;
    }

    @GetMapping("/echo")
    public Map<String, Object> echo() {
        FeignEchoResponse downstream = userClient.echo();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("consumerProxyClass", userClient.getClass().getName());
        result.put("downstream", downstream);
        return result;
    }

    @GetMapping("/delay")
    public FeignEchoResponse delay(@RequestParam(defaultValue = "1200") long millis) {
        return userClient.delay(millis);
    }

    @GetMapping("/fail")
    public Map<String, Object> fail(@RequestParam(defaultValue = "500") int status) {
        return userClient.fail(status);
    }

    @GetMapping("/retry")
    public Map<String, Object> retry(
            @RequestParam(required = false) String key,
            @RequestParam(defaultValue = "2") int failures) {
        String experimentKey = key == null || key.isBlank()
                ? UUID.randomUUID().toString()
                : key;
        FeignRetryResponse downstream = userClient.retry(experimentKey, failures);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("experimentKey", experimentKey);
        result.put("downstream", downstream);
        return result;
    }

    @ExceptionHandler(RetryableException.class)
    public ResponseEntity<Map<String, Object>> handleRetryable(RetryableException exception) {
        HttpStatus status = exception.status() == 503
                ? HttpStatus.BAD_GATEWAY
                : HttpStatus.GATEWAY_TIMEOUT;
        return ResponseEntity.status(status)
                .body(Map.of(
                        "error", status == HttpStatus.GATEWAY_TIMEOUT
                                ? "Feign 调用超时或网络异常"
                                : "下游服务在重试后仍不可用",
                        "feignStatus", exception.status(),
                        "message", exception.getMessage()
                ));
    }

    @ExceptionHandler(RemoteServiceException.class)
    public ResponseEntity<Map<String, Object>> handleRemoteError(RemoteServiceException exception) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of(
                        "error", "下游服务返回业务错误",
                        "remoteStatus", exception.getRemoteStatus(),
                        "downstreamBody", exception.getResponseBody()
                ));
    }

    @ExceptionHandler(FeignException.class)
    public ResponseEntity<Map<String, Object>> handleFeignError(FeignException exception) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of(
                        "error", "Feign 调用失败",
                        "feignStatus", exception.status(),
                        "message", exception.getMessage()
                ));
    }
}