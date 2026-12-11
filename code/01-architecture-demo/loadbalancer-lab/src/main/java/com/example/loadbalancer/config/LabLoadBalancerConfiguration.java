package com.example.loadbalancer.config;

import com.example.loadbalancer.lb.WeightedRandomLoadBalancer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.loadbalancer.core.RandomLoadBalancer;
import org.springframework.cloud.loadbalancer.core.ReactorServiceInstanceLoadBalancer;
import org.springframework.cloud.loadbalancer.core.RoundRobinLoadBalancer;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * LoadBalancer 实验策略配置。
 *
 * <p>该类通过 {@code @LoadBalancerClient} 绑定到 user-service 子上下文，
 * 不参与主应用组件扫描。</p>
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public class LabLoadBalancerConfiguration {

    @Bean
    public ReactorServiceInstanceLoadBalancer labLoadBalancer(
            Environment environment,
            LoadBalancerClientFactory loadBalancerClientFactory) {
        String serviceId = environment.getRequiredProperty(LoadBalancerClientFactory.PROPERTY_NAME);
        String strategy = environment.getProperty("loadbalancer-lab.strategy", "round-robin");
        ObjectProvider<ServiceInstanceListSupplier> supplierProvider =
                loadBalancerClientFactory.getLazyProvider(serviceId, ServiceInstanceListSupplier.class);
        return switch (strategy) {
            case "random" -> new RandomLoadBalancer(supplierProvider, serviceId);
            case "weighted" -> new WeightedRandomLoadBalancer(supplierProvider, serviceId);
            default -> new RoundRobinLoadBalancer(supplierProvider, serviceId);
        };
    }
}