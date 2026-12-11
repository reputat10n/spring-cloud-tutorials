package com.example.discovery.service;

import com.alibaba.cloud.nacos.NacosDiscoveryProperties;
import com.alibaba.cloud.nacos.NacosServiceManager;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 直接基于 Nacos NamingService 的实例管理服务。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Service
public class InstanceAdminService {

    private final NamingService namingService;
    private final NacosDiscoveryProperties properties;

    public InstanceAdminService(NacosServiceManager serviceManager, NacosDiscoveryProperties properties) {
        this.namingService = serviceManager.getNamingService();
        this.properties = properties;
    }

    public List<Instance> getInstances(String serviceName, String group, String clusterName) throws NacosException {
        if (clusterName == null || clusterName.isBlank()) {
            return namingService.getAllInstances(serviceName, group);
        }
        return namingService.getAllInstances(serviceName, group, List.of(clusterName));
    }

    public Instance register(String serviceName, String group, String ip, int port,
                             boolean ephemeral, String version) throws NacosException {
        Instance instance = new Instance();
        instance.setServiceName(serviceName);
        instance.setIp(ip);
        instance.setPort(port);
        instance.setClusterName(properties.getClusterName());
        instance.setWeight(1.0D);
        instance.setHealthy(true);
        instance.setEnabled(true);
        instance.setEphemeral(ephemeral);
        instance.setMetadata(Map.of(
                "source", "manual",
                "version", version,
                "group", group
        ));
        namingService.registerInstance(serviceName, group, instance);
        return instance;
    }

    public void deregister(String serviceName, String group, String ip, int port,
                           boolean ephemeral, String clusterName) throws NacosException {
        Instance instance = new Instance();
        instance.setServiceName(serviceName);
        instance.setIp(ip);
        instance.setPort(port);
        instance.setClusterName(clusterName == null || clusterName.isBlank()
                ? properties.getClusterName()
                : clusterName);
        instance.setEphemeral(ephemeral);
        namingService.deregisterInstance(serviceName, group, instance);
    }

    public String getServerStatus() {
        return namingService.getServerStatus();
    }
}