package com.example.stream.controller;

import com.example.stream.model.OrderEvent;
import com.example.stream.service.OrderEventStateService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Spring Cloud Stream 消息实验接口。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
@RestController
@RequestMapping("/stream")
public class StreamLabController {

    private static final String OUTPUT_BINDING = "orderEventProducer-out-0";

    private final StreamBridge streamBridge;

    private final OrderEventStateService stateService;

    private final ConcurrentMap<String, OrderEvent> sentEvents = new ConcurrentHashMap<>();

    public StreamLabController(StreamBridge streamBridge, OrderEventStateService stateService) {
        this.streamBridge = streamBridge;
        this.stateService = stateService;
    }

    @PostMapping("/orders")
    public Map<String, Object> publish(
            @RequestParam(required = false) String orderId,
            @RequestParam(defaultValue = "100") BigDecimal amount,
            @RequestParam(defaultValue = "false") boolean fail) {
        String targetOrderId = orderId == null || orderId.isBlank()
                ? UUID.randomUUID().toString()
                : orderId;
        OrderEvent event = new OrderEvent(
                UUID.randomUUID().toString(),
                targetOrderId,
                amount,
                fail
        );
        boolean sent = streamBridge.send(
                OUTPUT_BINDING,
                MessageBuilder.withPayload(event)
                        .setHeader(KafkaHeaders.KEY, targetOrderId.getBytes(StandardCharsets.UTF_8))
                        .build()
        );
        sentEvents.put(event.eventId(), event);
        return Map.of(
                "sent", sent,
                "eventId", event.eventId(),
                "orderId", event.orderId(),
                "fail", event.fail()
        );
    }

    @PostMapping("/replay/{eventId}")
    public Map<String, Object> replay(@PathVariable String eventId) {
        OrderEvent event = sentEvents.get(eventId);
        if (event == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "事件不存在: " + eventId);
        }
        boolean sent = streamBridge.send(
                OUTPUT_BINDING,
                MessageBuilder.withPayload(event)
                        .setHeader(KafkaHeaders.KEY, event.orderId().getBytes(StandardCharsets.UTF_8))
                        .build()
        );
        return Map.of("sent", sent, "eventId", eventId, "replayed", true);
    }

    @GetMapping("/events/{eventId}")
    public Map<String, Object> eventState(@PathVariable String eventId) {
        return stateService.state(eventId);
    }

    @GetMapping("/state")
    public Map<String, Object> state() {
        return Map.of("totalProcessed", stateService.totalProcessed());
    }
}