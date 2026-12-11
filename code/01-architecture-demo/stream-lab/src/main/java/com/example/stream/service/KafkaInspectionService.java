package com.example.stream.service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Kafka Topic 和 DLQ 检查服务。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
@Service
public class KafkaInspectionService {

    private static final String DLQ_TOPIC = "order-events-dlq";

    private final String brokers;

    public KafkaInspectionService(
            @Value("${spring.cloud.stream.kafka.binder.brokers:127.0.0.1:9092}") String brokers) {
        this.brokers = brokers;
    }

    public List<Map<String, Object>> topics() throws Exception {
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        try (AdminClient admin = AdminClient.create(properties)) {
            Collection<String> names = admin.listTopics().names().get();
            List<Map<String, Object>> result = new ArrayList<>();
            Map<String, TopicDescription> descriptions = admin.describeTopics(names).allTopicNames().get();
            descriptions.values().stream()
                    .sorted((left, right) -> left.name().compareTo(right.name()))
                    .forEach(description -> result.add(Map.of(
                            "name", description.name(),
                            "partitions", description.partitions().size()
                    )));
            return result;
        }
    }

    public Map<String, Object> dlq(int limit) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "dlq-inspector-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        List<Map<String, Object>> messages = new ArrayList<>();
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(properties)) {
            consumer.subscribe(List.of(DLQ_TOPIC));
            long deadline = System.currentTimeMillis() + 3000;
            while (messages.size() < limit && System.currentTimeMillis() < deadline) {
                ConsumerRecords<byte[], byte[]> records = consumer.poll(Duration.ofMillis(300));
                for (ConsumerRecord<byte[], byte[]> record : records) {
                    Map<String, Object> message = new HashMap<>();
                    message.put("partition", record.partition());
                    message.put("offset", record.offset());
                    message.put("key", record.key() == null ? null :
                            new String(record.key(), StandardCharsets.UTF_8));
                    message.put("payload", record.value() == null ? null :
                            new String(record.value(), StandardCharsets.UTF_8));
                    message.put("timestamp", record.timestamp());
                    messages.add(message);
                    if (messages.size() >= limit) {
                        break;
                    }
                }
            }
        }
        return Map.of("topic", DLQ_TOPIC, "count", messages.size(), "messages", messages);
    }
}