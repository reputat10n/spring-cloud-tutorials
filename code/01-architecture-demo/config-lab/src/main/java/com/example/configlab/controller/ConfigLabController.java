package com.example.configlab.controller;

import com.alibaba.cloud.nacos.NacosConfigManager;
import com.alibaba.cloud.nacos.NacosConfigProperties;
import com.alibaba.cloud.nacos.refresh.NacosContextRefresher;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import com.example.configlab.config.DemoProperties;
import com.example.configlab.dto.DemoConfigView;
import com.example.configlab.dto.PublishConfigRequest;
import com.example.configlab.dto.RawConfigView;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Nacos 配置中心实验接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/config-lab")
public class ConfigLabController {

    private static final String DEFAULT_DATA_ID = "config-lab.yaml";

    private final DemoProperties properties;
    private final ConfigService configService;
    private final NacosConfigProperties configProperties;

    public ConfigLabController(DemoProperties properties,
                               NacosConfigManager configManager,
                               NacosConfigProperties configProperties) {
        this.properties = properties;
        this.configService = configManager.getConfigService();
        this.configProperties = configProperties;
    }

    @GetMapping("/current")
    public DemoConfigView current() {
        return DemoConfigView.from(properties, NacosContextRefresher.getRefreshCount());
    }

    @GetMapping("/raw")
    public RawConfigView raw(
            @RequestParam(defaultValue = DEFAULT_DATA_ID) String dataId,
            @RequestParam(required = false) String group) {
        String targetGroup = normalizeGroup(group);
        try {
            String content = configService.getConfig(dataId, targetGroup, 5000);
            return new RawConfigView(dataId, targetGroup, content, configService.getServerStatus());
        } catch (NacosException exception) {
            throw unavailable("读取 Nacos 配置失败", exception);
        }
    }

    @GetMapping("/properties")
    public Map<String, Object> properties() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("serverAddr", configProperties.getServerAddr());
        result.put("namespace", configProperties.getNamespace());
        result.put("group", configProperties.getGroup());
        result.put("prefix", configProperties.getPrefix());
        result.put("fileExtension", configProperties.getFileExtension());
        result.put("refreshEnabled", configProperties.isRefreshEnabled());
        result.put("timeout", configProperties.getTimeout());
        result.put("maxRetry", configProperties.getMaxRetry());
        result.put("configLongPollTimeout", configProperties.getConfigLongPollTimeout());
        result.put("configRetryTime", configProperties.getConfigRetryTime());
        return result;
    }

    @GetMapping("/refresh-count")
    public Map<String, Object> refreshCount() {
        return Map.of("refreshCount", NacosContextRefresher.getRefreshCount());
    }

    @PostMapping("/publish")
    public Map<String, Object> publish(@RequestBody PublishConfigRequest request) {
        String dataId = request.dataId() == null || request.dataId().isBlank()
                ? DEFAULT_DATA_ID
                : request.dataId();
        String group = normalizeGroup(request.group());
        String type = request.type() == null || request.type().isBlank()
                ? "yaml"
                : request.type();
        try {
            boolean published = configService.publishConfig(dataId, group, request.content(), type);
            return Map.of(
                    "published", published,
                    "dataId", dataId,
                    "group", group,
                    "type", type
            );
        } catch (NacosException exception) {
            throw unavailable("发布 Nacos 配置失败", exception);
        }
    }

    @DeleteMapping("/config")
    public Map<String, Object> remove(
            @RequestParam(defaultValue = DEFAULT_DATA_ID) String dataId,
            @RequestParam(required = false) String group) {
        String targetGroup = normalizeGroup(group);
        try {
            boolean removed = configService.removeConfig(dataId, targetGroup);
            return Map.of("removed", removed, "dataId", dataId, "group", targetGroup);
        } catch (NacosException exception) {
            throw unavailable("删除 Nacos 配置失败", exception);
        }
    }

    private String normalizeGroup(String group) {
        return group == null || group.isBlank() ? configProperties.getGroup() : group;
    }

    private ResponseStatusException unavailable(String message, NacosException exception) {
        return new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                message + ": " + exception.getErrMsg(),
                exception
        );
    }
}