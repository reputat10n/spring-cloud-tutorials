package com.example.configlab.dto;

import com.example.configlab.config.DemoProperties;
import java.time.Duration;

/**
 * 当前动态配置视图。
 *
 * @param greeting 问候语
 * @param timeout 超时时间
 * @param featureEnabled 功能开关
 * @param release 发布标识
 * @param maxRetries 最大重试次数
 * @param refreshCount 动态刷新计数
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record DemoConfigView(
        String greeting,
        Duration timeout,
        boolean featureEnabled,
        String release,
        int maxRetries,
        long refreshCount
) {

    public static DemoConfigView from(DemoProperties properties, long refreshCount) {
        return new DemoConfigView(
                properties.getGreeting(),
                properties.getTimeout(),
                properties.isFeatureEnabled(),
                properties.getRelease(),
                properties.getMaxRetries(),
                refreshCount
        );
    }
}