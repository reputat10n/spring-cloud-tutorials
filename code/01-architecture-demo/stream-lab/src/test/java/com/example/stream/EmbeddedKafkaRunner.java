package com.example.stream;

import java.util.concurrent.CountDownLatch;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

/**
 * 本机实验用 Kafka KRaft 单节点启动器。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
public final class EmbeddedKafkaRunner {

    private EmbeddedKafkaRunner() {
    }

    public static void main(String[] args) throws Exception {
        EmbeddedKafkaKraftBroker broker = new EmbeddedKafkaKraftBroker(
                1,
                3,
                "order-events",
                "order-events-dlq"
        );
        broker.kafkaPorts(9092);
        broker.afterPropertiesSet();
        Runtime.getRuntime().addShutdownHook(new Thread(broker::destroy));
        System.out.println("EMBEDDED_KAFKA_BROKERS=" + broker.getBrokersAsString());
        System.out.flush();
        new CountDownLatch(1).await();
    }
}