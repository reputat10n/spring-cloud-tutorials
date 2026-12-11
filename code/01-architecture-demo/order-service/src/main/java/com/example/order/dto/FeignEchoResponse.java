package com.example.order.dto;

/**
 * 用户服务请求头回显结果。
 *
 * @param traceId 链路标识
 * @param tenantId 租户标识
 * @param feignLab Feign 实验标记
 * @param path 下游实际请求路径
 * @param instancePort 用户服务实例端口
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record FeignEchoResponse(
        String traceId,
        String tenantId,
        String feignLab,
        String path,
        int instancePort
) {
}