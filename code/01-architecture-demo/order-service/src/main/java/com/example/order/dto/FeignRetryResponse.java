package com.example.order.dto;

/**
 * 用户服务重试实验结果。
 *
 * @param key 实验键
 * @param attempt 当前实例收到的请求次数
 * @param configuredFailures 预期失败次数
 * @param instancePort 用户服务实例端口
 * @param success 是否成功
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record FeignRetryResponse(
        String key,
        int attempt,
        int configuredFailures,
        int instancePort,
        boolean success
) {
}