package com.example.order.dto;

/**
 * 用户服务响应模型。
 *
 * @param id 用户编号
 * @param name 用户姓名
 * @param instancePort 响应请求的用户服务实例端口
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public record UserResponse(Long id, String name, int instancePort) {
}