package com.example.user.feign;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * OpenFeign 实验用的用户服务接口。
 *
 * <p>该控制器只用于教程实验，提供请求头回显、延迟、失败和非幂等重试
 * 场景，不能直接作为生产接口发布。</p>
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/lab/feign")
public class FeignLabProviderController {

    private final int serverPort;

    private final ConcurrentMap<String, AtomicInteger> retryCounters = new ConcurrentHashMap<>();

    public FeignLabProviderController(@Value("${server.port}") int serverPort) {
        this.serverPort = serverPort;
    }

    @GetMapping("/echo")
    public EchoResponse echo(
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
            @RequestHeader(name = "X-Feign-Lab", required = false) String feignLab) {
        return new EchoResponse(traceId, tenantId, feignLab, "/lab/feign/echo", serverPort);
    }

    @GetMapping("/delay")
    public EchoResponse delay(@RequestParam long millis) {
        if (millis < 0 || millis > 5000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "millis 必须在 0 到 5000 之间");
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "延迟请求被中断", exception);
        }
        return new EchoResponse("delay", null, "delay-test", "/lab/feign/delay", serverPort);
    }

    @GetMapping("/fail")
    public ResponseEntity<Map<String, Object>> fail(@RequestParam int status) {
        HttpStatus httpStatus = HttpStatus.resolve(status);
        if (httpStatus == null || !httpStatus.isError()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 必须为 4xx 或 5xx");
        }
        return ResponseEntity.status(httpStatus)
                .body(Map.of(
                        "status", status,
                        "message", "模拟下游失败",
                        "instancePort", serverPort
                ));
    }

    @GetMapping("/retry")
    public ResponseEntity<RetryResponse> retry(
            @RequestParam String key,
            @RequestParam(defaultValue = "2") int failures) {
        if (failures < 0 || failures > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "failures 必须在 0 到 10 之间");
        }
        int attempt = retryCounters
                .computeIfAbsent(key, ignored -> new AtomicInteger())
                .incrementAndGet();
        boolean success = attempt > failures;
        RetryResponse response = new RetryResponse(key, attempt, failures, serverPort, success);
        if (!success) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(response);
        }
        return ResponseEntity.ok(response);
    }

    /**
     * 请求头回显结果。
     *
     * @param traceId 链路标识
     * @param tenantId 租户标识
     * @param feignLab Feign 实验标记
     * @param path 下游实际请求路径
     * @param instancePort 当前服务实例端口
     * @author zhouzj
     * @since 2026-12-09
     * @version 1.0
     */
    public record EchoResponse(
            String traceId,
            String tenantId,
            String feignLab,
            String path,
            int instancePort
    ) {
    }

    /**
     * 重试实验结果。
     *
     * @param key 重试实验键
     * @param attempt 当前实例收到的第几次请求
     * @param configuredFailures 预期失败次数
     * @param instancePort 当前服务实例端口
     * @param success 本次调用是否成功
     * @author zhouzj
     * @since 2026-12-09
     * @version 1.0
     */
    public record RetryResponse(
            String key,
            int attempt,
            int configuredFailures,
            int instancePort,
            boolean success
    ) {
    }
}