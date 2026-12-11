package com.example.traffic.service;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/**
 * Resilience4j 熔断、限流、舱壁和重试实验服务。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Service
public class ResilienceTrafficService {

    private final CircuitBreaker circuitBreaker;

    private final RateLimiter rateLimiter;

    private final Bulkhead bulkhead;

    private final Retry retry;

    private final AtomicInteger retryAttempts = new AtomicInteger();

    public ResilienceTrafficService(CircuitBreakerRegistry circuitBreakerRegistry,
                                    RateLimiterRegistry rateLimiterRegistry,
                                    BulkheadRegistry bulkheadRegistry,
                                    RetryRegistry retryRegistry) {
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker("traffic-backend");
        this.rateLimiter = rateLimiterRegistry.rateLimiter("traffic-rate-limiter");
        this.bulkhead = bulkheadRegistry.bulkhead("traffic-bulkhead");
        this.retry = retryRegistry.retry("traffic-retry");
    }

    public BatchResult circuitBatch(int count, boolean fail) {
        int success = 0;
        int blocked = 0;
        int failed = 0;
        List<String> outcomes = new ArrayList<>();
        Supplier<String> supplier = CircuitBreaker.decorateSupplier(circuitBreaker, () -> {
            if (fail) {
                throw new IllegalStateException("模拟 CircuitBreaker 下游异常");
            }
            return "OK";
        });
        for (int i = 0; i < count; i++) {
            try {
                supplier.get();
                success++;
                outcomes.add("PASS");
            } catch (CallNotPermittedException exception) {
                blocked++;
                outcomes.add("BLOCKED");
            } catch (IllegalStateException exception) {
                failed++;
                outcomes.add("FAIL");
            }
        }
        return new BatchResult(count, success, blocked, failed, outcomes);
    }

    public BatchResult rateLimiterBatch(int count) {
        int success = 0;
        int blocked = 0;
        List<String> outcomes = new ArrayList<>();
        Supplier<String> supplier = RateLimiter.decorateSupplier(rateLimiter, () -> "OK");
        for (int i = 0; i < count; i++) {
            try {
                supplier.get();
                success++;
                outcomes.add("PASS");
            } catch (RequestNotPermitted exception) {
                blocked++;
                outcomes.add("BLOCKED");
            }
        }
        return new BatchResult(count, success, blocked, 0, outcomes);
    }

    public BatchResult bulkheadBatch(int count, long delayMs) {
        int success = 0;
        int blocked = 0;
        List<String> outcomes = new ArrayList<>();
        ExecutorService executor = Executors.newFixedThreadPool(count);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            futures.add(executor.submit(() ->
                    Bulkhead.decorateSupplier(bulkhead, () -> {
                        sleep(delayMs);
                        return "OK";
                    }).get()
            ));
        }
        for (Future<String> future : futures) {
            try {
                future.get();
                success++;
                outcomes.add("PASS");
            } catch (ExecutionException exception) {
                if (exception.getCause() instanceof BulkheadFullException) {
                    blocked++;
                    outcomes.add("BLOCKED");
                } else {
                    outcomes.add("FAIL");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                outcomes.add("FAIL");
            }
        }
        executor.shutdownNow();
        return new BatchResult(count, success, blocked, 0, outcomes);
    }

    public Map<String, Object> retryExperiment() {
        retryAttempts.set(0);
        Supplier<String> supplier = Retry.decorateSupplier(retry, () -> {
            int attempt = retryAttempts.incrementAndGet();
            if (attempt < 3) {
                throw new IllegalStateException("模拟可重试异常");
            }
            return "OK";
        });
        String result = supplier.get();
        return Map.of("result", result, "attempts", retryAttempts.get());
    }

    public Map<String, Object> status() {
        return Map.of(
                "circuitBreakerState", circuitBreaker.getState().name(),
                "failureRate", circuitBreaker.getMetrics().getFailureRate(),
                "bufferedCalls", circuitBreaker.getMetrics().getNumberOfBufferedCalls(),
                "rateLimiterPermissions", rateLimiter.getMetrics().getAvailablePermissions(),
                "bulkheadAvailableCalls", bulkhead.getMetrics().getAvailableConcurrentCalls()
        );
    }

    public void reset() {
        circuitBreaker.reset();


    }

    private void sleep(long delayMs) {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("实验线程被中断", exception);
        }
    }

    public record BatchResult(
            int total,
            int success,
            int blocked,
            int failed,
            List<String> outcomes
    ) {
    }
}