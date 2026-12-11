package com.example.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Nacos 动态路由配置项。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Component
@ConfigurationProperties(prefix = "gateway-lab.route-config")
public class DynamicRouteProperties {

    private String dataId = "gateway-routes.json";

    private String group = "DEFAULT_GROUP";

    private long timeoutMs = 5000L;

    public String getDataId() {
        return dataId;
    }

    public void setDataId(String dataId) {
        this.dataId = dataId;
    }

    public String getGroup() {
        return group;
    }

    public void setGroup(String group) {
        this.group = group;
    }

    public long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }
}