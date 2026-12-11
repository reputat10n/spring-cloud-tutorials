package com.example.loadbalancer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import com.example.loadbalancer.config.LabLoadBalancerConfiguration;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClient;

/**
 * Spring Cloud LoadBalancer 实验启动类。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@EnableDiscoveryClient
@LoadBalancerClient(name = "user-service", configuration = LabLoadBalancerConfiguration.class)
@SpringBootApplication
public class LoadBalancerLabApplication {

    public static void main(String[] args) {
        SpringApplication.run(LoadBalancerLabApplication.class, args);
    }
}
