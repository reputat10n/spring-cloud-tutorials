package com.example.configlab.dto;

/**
 * Nacos 原始配置内容。
 *
 * @param dataId DataId
 * @param group 分组
 * @param content 配置内容
 * @param serverStatus Nacos 客户端状态
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record RawConfigView(
        String dataId,
        String group,
        String content,
        String serverStatus
) {
}