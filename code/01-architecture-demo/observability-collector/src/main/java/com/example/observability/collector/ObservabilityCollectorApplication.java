package com.example.observability.collector;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Zipkin Span 收集器实验启动类。
 *
 * @author zhouzj
 * @since 2026-12-10
 * @version 1.0
 */
@SpringBootApplication
public class ObservabilityCollectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(ObservabilityCollectorApplication.class, args);
    }
}