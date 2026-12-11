package com.example.traffic.controller;

import com.example.traffic.exception.TrafficBlockedException;
import com.example.traffic.service.ResilienceTrafficService;
import com.example.traffic.service.SentinelTrafficService;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sentinel 与 Resilience4j 流量治理实验接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/traffic")
public class TrafficLabController {

    private final SentinelTrafficService sentinelService;

    private final ResilienceTrafficService resilienceService;

    public TrafficLabController(SentinelTrafficService sentinelService,
                                ResilienceTrafficService resilienceService) {
        this.sentinelService = sentinelService;
        this.resilienceService = resilienceService;
    }

    @GetMapping("/sentinel/flow")
    public Map<String, Object> sentinelFlow() {
        return Map.of("result", sentinelService.flowEntry());
    }

    @GetMapping("/sentinel/flow/batch")
    public SentinelTrafficService.BatchResult sentinelFlowBatch(
            @RequestParam(defaultValue = "10") int count) {
        return sentinelService.flowBatch(count);
    }

    @PostMapping("/sentinel/flow/rule")
    public Map<String, Object> configureSentinelFlow(
            @RequestParam(defaultValue = "2") double qps) {
        sentinelService.configureFlowRule(qps);
        return Map.of("resource", SentinelTrafficService.FLOW_RESOURCE, "qps", qps);
    }

    @GetMapping("/sentinel/degrade/batch")
    public SentinelTrafficService.BatchResult sentinelDegradeBatch(
            @RequestParam(defaultValue = "6") int failures,
            @RequestParam(defaultValue = "2") int successes) {
        return sentinelService.degradeBatch(failures, successes);
    }

    @PostMapping("/sentinel/degrade/rule")
    public Map<String, Object> configureSentinelDegrade(
            @RequestParam(defaultValue = "0.5") double failureRatio,
            @RequestParam(defaultValue = "10") int timeWindowSeconds) {
        sentinelService.configureDegradeRule(failureRatio, timeWindowSeconds);
        return Map.of(
                "resource", SentinelTrafficService.DEGRADE_RESOURCE,
                "failureRatio", failureRatio,
                "timeWindowSeconds", timeWindowSeconds
        );
    }

    @PostMapping("/sentinel/degrade/reset")
    public Map<String, Object> resetSentinelDegrade() {
        sentinelService.resetDegradeRule();
        return Map.of("reset", true);
    }

    @GetMapping("/resilience/circuit/batch")
    public ResilienceTrafficService.BatchResult resilienceCircuitBatch(
            @RequestParam(defaultValue = "6") int count,
            @RequestParam(defaultValue = "true") boolean fail) {
        return resilienceService.circuitBatch(count, fail);
    }

    @GetMapping("/resilience/rate-limit/batch")
    public ResilienceTrafficService.BatchResult resilienceRateLimiterBatch(
            @RequestParam(defaultValue = "6") int count) {
        return resilienceService.rateLimiterBatch(count);
    }

    @GetMapping("/resilience/bulkhead/batch")
    public ResilienceTrafficService.BatchResult resilienceBulkheadBatch(
            @RequestParam(defaultValue = "6") int count,
            @RequestParam(defaultValue = "400") long delayMs) {
        return resilienceService.bulkheadBatch(count, delayMs);
    }

    @GetMapping("/resilience/retry")
    public Map<String, Object> resilienceRetry() {
        return resilienceService.retryExperiment();
    }

    @GetMapping("/resilience/status")
    public Map<String, Object> resilienceStatus() {
        return resilienceService.status();
    }

    @PostMapping("/resilience/reset")
    public Map<String, Object> resetResilience() {
        resilienceService.reset();
        return Map.of("reset", true);
    }

    @ExceptionHandler(TrafficBlockedException.class)
    public ResponseEntity<Map<String, Object>> handleTrafficBlocked(
            TrafficBlockedException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(Map.of(
                        "error", exception.getMessage(),
                        "resource", exception.getResource(),
                        "status", HttpStatus.TOO_MANY_REQUESTS.value()
                ));
    }
}