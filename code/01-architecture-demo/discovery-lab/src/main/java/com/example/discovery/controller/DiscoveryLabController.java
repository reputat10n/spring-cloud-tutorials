package com.example.discovery.controller;

import com.alibaba.cloud.nacos.NacosDiscoveryProperties;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.pojo.Instance;
import com.example.discovery.dto.DiscoveryPropertiesView;
import com.example.discovery.dto.NacosInstanceView;
import com.example.discovery.dto.ServerStatusView;
import com.example.discovery.dto.SpringServiceInstanceView;
import com.example.discovery.service.InstanceAdminService;
import java.util.List;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Nacos 注册发现实验接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/lab")
public class DiscoveryLabController {

    private final DiscoveryClient discoveryClient;
    private final NacosDiscoveryProperties properties;
    private final InstanceAdminService instanceAdminService;

    public DiscoveryLabController(DiscoveryClient discoveryClient,
                                  NacosDiscoveryProperties properties,
                                  InstanceAdminService instanceAdminService) {
        this.discoveryClient = discoveryClient;
        this.properties = properties;
        this.instanceAdminService = instanceAdminService;
    }

    @GetMapping("/properties")
    public DiscoveryPropertiesView properties() {
        return DiscoveryPropertiesView.from(properties);
    }

    @GetMapping("/server-status")
    public ServerStatusView serverStatus() {
        return new ServerStatusView(instanceAdminService.getServerStatus());
    }

    @GetMapping("/services")
    public List<String> services() {
        return discoveryClient.getServices().stream().sorted().toList();
    }

    @GetMapping("/discovery/{serviceName}")
    public List<SpringServiceInstanceView> discovery(@PathVariable String serviceName) {
        List<ServiceInstance> instances = discoveryClient.getInstances(serviceName);
        return instances.stream().map(SpringServiceInstanceView::from).toList();
    }

    @GetMapping("/registry/{serviceName}")
    public List<NacosInstanceView> registry(
            @PathVariable String serviceName,
            @RequestParam(required = false) String group,
            @RequestParam(required = false) String clusterName) {
        String targetGroup = normalizeGroup(group);
        try {
            List<Instance> instances = instanceAdminService.getInstances(serviceName, targetGroup, clusterName);
            return instances.stream().map(NacosInstanceView::from).toList();
        } catch (NacosException exception) {
            throw unavailable("查询 Nacos 实例失败", exception);
        }
    }

    @PostMapping("/manual-instances/{serviceName}")
    public NacosInstanceView registerManualInstance(
            @PathVariable String serviceName,
            @RequestParam(defaultValue = "127.0.0.1") String ip,
            @RequestParam int port,
            @RequestParam(defaultValue = "false") boolean ephemeral,
            @RequestParam(required = false) String group,
            @RequestParam(defaultValue = "manual-v1") String version) {
        String targetGroup = normalizeGroup(group);
        try {
            Instance instance = instanceAdminService.register(
                    serviceName, targetGroup, ip, port, ephemeral, version);
            return NacosInstanceView.from(instance);
        } catch (NacosException exception) {
            throw unavailable("手工注册实例失败", exception);
        }
    }

    @DeleteMapping("/manual-instances/{serviceName}")
    public void deregisterManualInstance(
            @PathVariable String serviceName,
            @RequestParam(defaultValue = "127.0.0.1") String ip,
            @RequestParam int port,
            @RequestParam(defaultValue = "false") boolean ephemeral,
            @RequestParam(required = false) String group,
            @RequestParam(required = false) String clusterName) {
        String targetGroup = normalizeGroup(group);
        try {
            instanceAdminService.deregister(
                    serviceName, targetGroup, ip, port, ephemeral, clusterName);
        } catch (NacosException exception) {
            throw unavailable("手工注销实例失败", exception);
        }
    }

    private String normalizeGroup(String group) {
        return group == null || group.isBlank() ? properties.getGroup() : group;
    }

    private ResponseStatusException unavailable(String message, NacosException exception) {
        return new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                message + ": " + exception.getErrMsg(),
                exception
        );
    }
}