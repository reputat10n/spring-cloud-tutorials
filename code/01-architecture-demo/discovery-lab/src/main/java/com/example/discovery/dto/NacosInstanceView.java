package com.example.discovery.dto;

import com.alibaba.nacos.api.naming.pojo.Instance;
import java.util.Map;

/**
 * Nacos 原生实例视图。
 *
 * @param serviceName 服务名
 * @param instanceId 实例 ID
 * @param ip IP 地址
 * @param port 端口
 * @param clusterName 集群名
 * @param weight 权重
 * @param healthy 是否健康
 * @param enabled 是否启用
 * @param ephemeral 是否临时实例
 * @param metadata 元数据
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record NacosInstanceView(
        String serviceName,
        String instanceId,
        String ip,
        int port,
        String clusterName,
        double weight,
        boolean healthy,
        boolean enabled,
        boolean ephemeral,
        Map<String, String> metadata
) {

    public static NacosInstanceView from(Instance instance) {
        return new NacosInstanceView(
                instance.getServiceName(),
                instance.getInstanceId(),
                instance.getIp(),
                instance.getPort(),
                instance.getClusterName(),
                instance.getWeight(),
                instance.isHealthy(),
                instance.isEnabled(),
                instance.isEphemeral(),
                instance.getMetadata()
        );
    }
}