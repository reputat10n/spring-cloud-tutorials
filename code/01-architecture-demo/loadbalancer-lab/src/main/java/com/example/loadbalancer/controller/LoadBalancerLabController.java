package com.example.loadbalancer.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultRequest;
import org.springframework.cloud.client.loadbalancer.reactive.ReactiveLoadBalancer;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Spring Cloud LoadBalancer 实验接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/lb")
public class LoadBalancerLabController {

    private final LoadBalancerClientFactory loadBalancerClientFactory;

    private final Environment environment;

    private final String defaultServiceId;

    public LoadBalancerLabController(LoadBalancerClientFactory loadBalancerClientFactory,
                                     Environment environment,
                                     @Value("${loadbalancer-lab.service-id:user-service}") String defaultServiceId) {
        this.loadBalancerClientFactory = loadBalancerClientFactory;
        this.environment = environment;
        this.defaultServiceId = defaultServiceId;
    }

    @GetMapping("/instances")
    public Mono<Map<String, Object>> instances(
            @RequestParam(required = false) String serviceId) {
        String targetServiceId = targetServiceId(serviceId);
        ServiceInstanceListSupplier supplier = loadBalancerClientFactory
                .getInstance(targetServiceId, ServiceInstanceListSupplier.class);
        if (supplier == null) {
            return Mono.just(Map.of("serviceId", targetServiceId, "instances", List.of()));
        }
        return supplier.get()
                .next()
                .map(list -> Map.<String, Object>of(
                        "serviceId", targetServiceId,
                        "supplierClass", supplier.getClass().getName(),
                        "instances", list.stream().map(this::toInstanceView).toList()
                ))
                .defaultIfEmpty(Map.of("serviceId", targetServiceId, "instances", List.of()));
    }

    @GetMapping("/choose")
    public Mono<SelectionView> choose(
            @RequestParam(required = false) String serviceId,
            @RequestParam(defaultValue = "10") int count) {
        if (count < 1 || count > 100) {
            throw new IllegalArgumentException("count 必须在 1 到 100 之间");
        }
        String targetServiceId = targetServiceId(serviceId);
        ReactiveLoadBalancer<ServiceInstance> loadBalancer =
                loadBalancerClientFactory.getInstance(targetServiceId);
        ServiceInstanceListSupplier supplier = loadBalancerClientFactory
                .getInstance(targetServiceId, ServiceInstanceListSupplier.class);
        return Flux.range(0, count)
                .concatMap(index -> loadBalancer.choose(new DefaultRequest<>()))
                .map(response -> response.hasServer() ? String.valueOf(response.getServer().getPort()) : "NONE")
                .collectList()
                .map(sequence -> new SelectionView(
                        targetServiceId,
                        strategy(),
                        loadBalancer.getClass().getName(),
                        supplier == null ? "NONE" : supplier.getClass().getName(),
                        sequence,
                        countByPort(sequence)
                ));
    }

    @GetMapping("/runtime")
    public Map<String, Object> runtime() {
        String serviceId = targetServiceId(null);
        ReactiveLoadBalancer<ServiceInstance> loadBalancer =
                loadBalancerClientFactory.getInstance(serviceId);
        ServiceInstanceListSupplier supplier = loadBalancerClientFactory
                .getInstance(serviceId, ServiceInstanceListSupplier.class);
        return Map.of(
                "serviceId", serviceId,
                "strategy", strategy(),
                "loadBalancerClass", loadBalancer.getClass().getName(),
                "supplierClass", supplier == null ? "NONE" : supplier.getClass().getName(),
                "cacheEnabled", environment.getProperty("spring.cloud.loadbalancer.cache.enabled", "true"),
                "cacheTtl", environment.getProperty("spring.cloud.loadbalancer.cache.ttl", "35s")
        );
    }

    private String targetServiceId(String serviceId) {
        return serviceId == null || serviceId.isBlank() ? defaultServiceId : serviceId;
    }

    private String strategy() {
        return environment.getProperty("loadbalancer-lab.strategy", "round-robin");
    }

    private InstanceView toInstanceView(ServiceInstance instance) {
        return new InstanceView(
                instance.getInstanceId(),
                instance.getHost(),
                instance.getPort(),
                instance.getMetadata().getOrDefault("weight", "1"),
                instance.getMetadata()
        );
    }

    private Map<String, Integer> countByPort(List<String> sequence) {
        Map<String, AtomicInteger> counters = new LinkedHashMap<>();
        sequence.forEach(port -> counters.computeIfAbsent(port, ignored -> new AtomicInteger()).incrementAndGet());
        Map<String, Integer> result = new LinkedHashMap<>();
        counters.forEach((port, counter) -> result.put(port, counter.get()));
        return result;
    }

    /**
     * 服务实例视图。
     *
     * @param instanceId 实例编号
     * @param host 主机地址
     * @param port 端口
     * @param weight 权重
     * @param metadata 实例元数据
     * @author zhouzj
     * @since 2026-12-09
     * @version 1.0
     */
    public record InstanceView(
            String instanceId,
            String host,
            int port,
            String weight,
            Map<String, String> metadata
    ) {
    }

    /**
     * 负载均衡选择结果。
     *
     * @param serviceId 服务名
     * @param strategy 负载均衡策略
     * @param loadBalancerClass 负载均衡器类型
     * @param supplierClass 实例供应器类型
     * @param sequence 选择顺序
     * @param counts 各实例命中次数
     * @author zhouzj
     * @since 2026-12-09
     * @version 1.0
     */
    public record SelectionView(
            String serviceId,
            String strategy,
            String loadBalancerClass,
            String supplierClass,
            List<String> sequence,
            Map<String, Integer> counts
    ) {
    }
}