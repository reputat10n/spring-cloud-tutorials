package com.example.traffic;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Sentinel 与 Resilience4j 流量治理实验启动类。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@SpringBootApplication
public class TrafficLabApplication {

    public static void main(String[] args) {
        SpringApplication.run(TrafficLabApplication.class, args);
    }
}