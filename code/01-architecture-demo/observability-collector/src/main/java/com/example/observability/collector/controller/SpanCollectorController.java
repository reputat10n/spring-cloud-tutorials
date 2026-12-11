package com.example.observability.collector.controller;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接收 Zipkin V2 JSON Span 的实验接口。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
@RestController
@RequestMapping("/api/v2")
public class SpanCollectorController {

    private final ConcurrentLinkedQueue<JsonNode> spans = new ConcurrentLinkedQueue<>();

    @PostMapping("/spans")
    public void accept(@RequestBody JsonNode payload) {
        if (payload.isArray()) {
            payload.forEach(spans::add);
        } else {
            spans.add(payload);
        }
    }

    @GetMapping("/spans")
    public List<JsonNode> query(@RequestParam(required = false) String traceId) {
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode span : spans) {
            if (traceId == null || traceId.equals(span.path("traceId").asText())) {
                result.add(span);
            }
        }
        return result;
    }

    @GetMapping("/spans/summary")
    public Map<String, Object> summary(@RequestParam String traceId) {
        List<JsonNode> matched = query(traceId);
        List<Map<String, String>> services = matched.stream()
                .map(span -> Map.of(
                        "service", span.path("localEndpoint").path("serviceName").asText(),
                        "name", span.path("name").asText(),
                        "spanId", span.path("id").asText(),
                        "parentId", span.path("parentId").asText()
                ))
                .toList();
        return Map.of("traceId", traceId, "spanCount", matched.size(), "spans", services);
    }

    @DeleteMapping("/spans")
    public Map<String, Object> clear() {
        int count = spans.size();
        spans.clear();
        return Map.of("cleared", count);
    }
}