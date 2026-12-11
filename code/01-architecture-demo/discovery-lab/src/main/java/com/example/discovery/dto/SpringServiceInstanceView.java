package com.example.discovery.dto;

import java.net.URI;
import java.util.Map;
import org.springframework.cloud.client.ServiceInstance;

/**
 * Spring Cloud 服务实例抽象视图。
 *
 * @param serviceId 服务名
 * @param instanceId 实例 ID
 * @param host 主机
 * @param port 端口
 * @param uri 实例 URI
 * @param secure 是否使用安全协议
 * @param metadata 实例元数据
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record SpringServiceInstanceView(
        String serviceId,
        String instanceId,
        String host,
        int port,
        URI uri,
        boolean secure,
        Map<String, String> metadata
) {

    public static SpringServiceInstanceView from(ServiceInstance instance) {
        return new SpringServiceInstanceView(
                instance.getServiceId(),
                instance.getInstanceId(),
                instance.getHost(),
                instance.getPort(),
                instance.getUri(),
                instance.isSecure(),
                instance.getMetadata()
        );
    }
}