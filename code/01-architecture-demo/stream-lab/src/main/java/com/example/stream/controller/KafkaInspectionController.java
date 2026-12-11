package com.example.stream.controller;

import com.example.stream.service.KafkaInspectionService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Kafka Topic 与 DLQ 实验接口。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
@RestController
@RequestMapping("/stream/kafka")
public class KafkaInspectionController {

    private final KafkaInspectionService inspectionService;

    public KafkaInspectionController(KafkaInspectionService inspectionService) {
        this.inspectionService = inspectionService;
    }

    @GetMapping("/topics")
    public List<Map<String, Object>> topics() throws Exception {
        return inspectionService.topics();
    }

    @GetMapping("/dlq")
    public Map<String, Object> dlq(@RequestParam(defaultValue = "10") int limit) {
        return inspectionService.dlq(limit);
    }
}