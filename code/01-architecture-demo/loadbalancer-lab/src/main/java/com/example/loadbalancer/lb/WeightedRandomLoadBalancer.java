package com.example.loadbalancer.lb;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultResponse;
import org.springframework.cloud.client.loadbalancer.EmptyResponse;
import org.springframework.cloud.client.loadbalancer.Request;
import org.springframework.cloud.client.loadbalancer.Response;
import org.springframework.cloud.loadbalancer.core.ReactorServiceInstanceLoadBalancer;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import reactor.core.publisher.Mono;

/**
 * 基于实例 metadata.weight 的加权随机负载均衡器。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public class WeightedRandomLoadBalancer implements ReactorServiceInstanceLoadBalancer {

    private final ObjectProvider<ServiceInstanceListSupplier> supplierProvider;

    private final String serviceId;

    public WeightedRandomLoadBalancer(
            ObjectProvider<ServiceInstanceListSupplier> supplierProvider,
            String serviceId) {
        this.supplierProvider = supplierProvider;
        this.serviceId = serviceId;
    }

    @Override
    public Mono<Response<ServiceInstance>> choose(Request request) {
        ServiceInstanceListSupplier supplier = supplierProvider.getIfAvailable();
        if (supplier == null) {
            return Mono.just(new EmptyResponse());
        }
        return supplier.get(request)
                .next()
                .map(instances -> chooseInstance(instances))
                .defaultIfEmpty(new EmptyResponse());
    }

    private Response<ServiceInstance> chooseInstance(List<ServiceInstance> instances) {
        if (instances == null || instances.isEmpty()) {
            return new EmptyResponse();
        }
        int totalWeight = instances.stream()
                .mapToInt(this::weight)
                .sum();
        int position = ThreadLocalRandom.current().nextInt(totalWeight);
        int cumulative = 0;
        for (ServiceInstance instance : instances) {
            cumulative += weight(instance);
            if (position < cumulative) {
                return new DefaultResponse(instance);
            }
        }
        return new DefaultResponse(instances.getLast());
    }

    private int weight(ServiceInstance instance) {
        String value = instance.getMetadata().get("weight");
        if (value == null) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(value));
        } catch (NumberFormatException exception) {
            return 1;
        }
    }

    public String getServiceId() {
        return serviceId;
    }
}