package com.example.order.config;

import com.example.order.exception.RemoteServiceException;
import feign.RequestInterceptor;
import feign.RetryableException;
import feign.Retryer;
import feign.Util;
import feign.codec.ErrorDecoder;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * OpenFeign 实验客户端配置。
 *
 * <p>该类通过 {@code @FeignClient(configuration = ...)} 引入，不会被主应用
 * 全局扫描，因此不会无意影响工程内的其他 Feign 客户端。</p>
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public class FeignLabConfiguration {

    @Bean
    public RequestInterceptor feignHeaderInterceptor(Tracer tracer) {
        return template -> {
            String traceId = currentHeader("X-Trace-Id");
            String tenantId = currentHeader("X-Tenant-Id");
            template.header("X-Trace-Id", traceId == null ? UUID.randomUUID().toString() : traceId);
            if (tenantId != null) {
                template.header("X-Tenant-Id", tenantId);
            }
            Span span = tracer.currentSpan();
            if (span != null) {
                String currentTraceId = span.context().traceId();
                String spanId = span.context().spanId();
                template.header("b3", currentTraceId + "-" + spanId + "-1");
                template.header("traceparent", "00-" + currentTraceId + "-" + spanId + "-01");
            }
            template.header("X-Feign-Lab", "order-service");
        };
    }

    @Bean
    public ErrorDecoder feignErrorDecoder() {
        return (methodKey, response) -> {
            String body = readBody(response);
            String message = "下游服务返回 " + response.status() + ": " + body;
            if (response.status() == 503) {
                return new RetryableException(
                        response.status(),
                        message,
                        response.request().httpMethod(),
                        (Long) null,
                        response.request()
                );
            }
            return new RemoteServiceException(response.status(), message, body);
        };
    }

    @Bean
    public Retryer feignRetryer() {
        return new Retryer.Default(100, 300, 3);
    }

    private static String currentHeader(String name) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest().getHeader(name);
        }
        return null;
    }

    private static String readBody(feign.Response response) {
        if (response.body() == null) {
            return "";
        }
        try {
            return Util.toString(response.body().asReader(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            return "<读取响应体失败: " + exception.getMessage() + ">";
        }
    }
}