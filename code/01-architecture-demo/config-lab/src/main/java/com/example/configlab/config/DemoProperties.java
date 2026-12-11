package com.example.configlab.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.stereotype.Component;

/**
 * 可动态刷新的业务配置。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Component
@RefreshScope
@ConfigurationProperties(prefix = "demo")
public class DemoProperties {

    private String greeting = "local-default";

    private Duration timeout = Duration.ofSeconds(1);

    private boolean featureEnabled;

    private String release = "local";

    private int maxRetries = 2;

    public String getGreeting() {
        return greeting;
    }

    public void setGreeting(String greeting) {
        this.greeting = greeting;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }

    public boolean isFeatureEnabled() {
        return featureEnabled;
    }

    public void setFeatureEnabled(boolean featureEnabled) {
        this.featureEnabled = featureEnabled;
    }

    public String getRelease() {
        return release;
    }

    public void setRelease(String release) {
        this.release = release;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }
}