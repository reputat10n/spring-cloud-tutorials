package com.example.traffic.exception;

/**
 * Sentinel 拦截请求时抛出的运行时异常。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public class TrafficBlockedException extends RuntimeException {

    private final String resource;

    public TrafficBlockedException(String resource, String message) {
        super(message);
        this.resource = resource;
    }

    public String getResource() {
        return resource;
    }
}