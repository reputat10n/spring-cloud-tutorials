package com.example.discovery;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * Nacos 注册发现实验应用。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@EnableDiscoveryClient
@SpringBootApplication
public class DiscoveryLabApplication {

    public static void main(String[] args) {
        SpringApplication.run(DiscoveryLabApplication.class, args);
    }
}