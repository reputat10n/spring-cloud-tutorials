package com.example.stream.service;

import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 消息消费幂等状态服务。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
@Service
public class OrderEventStateService {

    private final JdbcTemplate jdbcTemplate;

    public OrderEventStateService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean processOnce(String eventId, String orderId, String consumerName) {
        try {
            jdbcTemplate.update(
                    "INSERT INTO processed_event (event_id, order_id, consumer_name) VALUES (?, ?, ?)",
                    eventId,
                    orderId,
                    consumerName
            );
            return true;
        } catch (DuplicateKeyException exception) {
            return false;
        }
    }

    public Map<String, Object> state(String eventId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT consumer_name, order_id, processed_at " +
                        "FROM processed_event WHERE event_id = ? ORDER BY consumer_name",
                eventId
        );
        return Map.of(
                "eventId", eventId,
                "processedCount", rows.size(),
                "consumers", rows
        );
    }

    public int totalProcessed() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM processed_event",
                Integer.class
        );
        return count == null ? 0 : count;
    }
}