package com.example.discovery.dto;

/**
 * Nacos 客户端连接状态。
 *
 * @param serverStatus Nacos 客户端报告的服务端状态
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record ServerStatusView(String serverStatus) {
}