package com.example.discovery.dto;

import com.alibaba.cloud.nacos.NacosDiscoveryProperties;
import java.util.Map;

/**
 * Nacos Discovery 关键配置视图。
 *
 * @param serverAddr Nacos 服务端地址
 * @param namespace 命名空间
 * @param group 分组
 * @param clusterName 集群名
 * @param service 服务名
 * @param registerEnabled 是否自动注册
 * @param ephemeral 是否临时实例
 * @param failureToleranceEnabled 是否启用故障容错
 * @param namingLoadCacheAtStart 是否在启动时加载本地服务缓存
 * @param watchDelay 服务监听延迟
 * @param heartBeatInterval 心跳间隔
 * @param heartBeatTimeout 心跳超时
 * @param metadata 元数据
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record DiscoveryPropertiesView(
        String serverAddr,
        String namespace,
        String group,
        String clusterName,
        String service,
        boolean registerEnabled,
        boolean ephemeral,
        boolean failureToleranceEnabled,
        String namingLoadCacheAtStart,
        long watchDelay,
        Integer heartBeatInterval,
        Integer heartBeatTimeout,
        Map<String, String> metadata
) {

    public static DiscoveryPropertiesView from(NacosDiscoveryProperties properties) {
        return new DiscoveryPropertiesView(
                properties.getServerAddr(),
                properties.getNamespace(),
                properties.getGroup(),
                properties.getClusterName(),
                properties.getService(),
                properties.isRegisterEnabled(),
                properties.isEphemeral(),
                properties.isFailureToleranceEnabled(),
                properties.getNamingLoadCacheAtStart(),
                properties.getWatchDelay(),
                properties.getHeartBeatInterval(),
                properties.getHeartBeatTimeout(),
                properties.getMetadata()
        );
    }
}