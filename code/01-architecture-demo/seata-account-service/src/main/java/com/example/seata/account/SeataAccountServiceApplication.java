package com.example.seata.account;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * Seata 账户服务启动类。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@EnableDiscoveryClient
@SpringBootApplication
public class SeataAccountServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(SeataAccountServiceApplication.class, args);
    }
}