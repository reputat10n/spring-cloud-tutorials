package com.example.configlab.dto;

/**
 * 发布配置请求。
 *
 * @param dataId DataId
 * @param group 分组
 * @param content 配置内容
 * @param type 配置类型
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record PublishConfigRequest(
        String dataId,
        String group,
        String content,
        String type
) {
}