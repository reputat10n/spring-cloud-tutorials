package com.example.order.controller;

import com.example.order.client.UserClient;
import com.example.order.dto.UserResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 可观测性实验接口。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
@RestController
@RequestMapping("/observability")
public class ObservabilityController {

    private final UserClient userClient;

    private final ObservationRegistry observationRegistry;

    private final Tracer tracer;

    private final Counter businessSuccessCounter;

    public ObservabilityController(UserClient userClient,
                                   ObservationRegistry observationRegistry,
                                   Tracer tracer,
                                   MeterRegistry meterRegistry) {
        this.userClient = userClient;
        this.observationRegistry = observationRegistry;
        this.tracer = tracer;
        this.businessSuccessCounter = Counter.builder("business.orders.lookups")
                .description("Order user lookup count")
                .tag("result", "success")
                .register(meterRegistry);
    }

    @GetMapping("/orders/{userId}")
    public Map<String, Object> lookupOrderUser(@PathVariable Long userId) {
        UserResponse user = Observation.createNotStarted("order.user.lookup", observationRegistry)
                .lowCardinalityKeyValue("flow", "order-user")
                .observe(() -> {
                    UserResponse response = userClient.getUser(userId);
                    businessSuccessCounter.increment();
                    return response;
                });
        Span currentSpan = tracer.currentSpan();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("traceId", currentSpan == null ? null : currentSpan.context().traceId());
        result.put("spanId", currentSpan == null ? null : currentSpan.context().spanId());
        result.put("user", user);
        return result;
    }
}