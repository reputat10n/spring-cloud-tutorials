package com.example.gateway.route;

import com.alibaba.cloud.nacos.NacosConfigManager;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.config.listener.Listener;
import com.alibaba.nacos.api.exception.NacosException;
import com.example.gateway.config.DynamicRouteProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.cloud.gateway.event.RefreshRoutesEvent;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 以 Nacos Config 为持久化来源的动态路由仓库。
 *
 * <p>静态路由仍由 application.yml 提供；本仓库只管理 DataId
 * {@code gateway-routes.json} 中的动态路由。路由变化后发布
 * {@link RefreshRoutesEvent}，通知 Gateway 重建路由缓存。</p>
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Component
public class NacosRouteDefinitionRepository
        implements RouteDefinitionRepository, InitializingBean, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(NacosRouteDefinitionRepository.class);

    private static final TypeReference<List<RouteDefinition>> ROUTE_LIST_TYPE =
            new TypeReference<>() {
            };

    private final ConfigService configService;

    private final ObjectMapper objectMapper;

    private final ApplicationEventPublisher eventPublisher;

    private final DynamicRouteProperties properties;

    private final Object mutationLock = new Object();

    private final Listener configListener = new Listener() {
        @Override
        public java.util.concurrent.Executor getExecutor() {
            return null;
        }

        @Override
        public void receiveConfigInfo(String configInfo) {
            try {
                replaceRoutes(parseRoutes(configInfo));
                publishRefreshEvent();
                log.info("Nacos 动态路由已更新，dataId={}, group={}",
                        properties.getDataId(), properties.getGroup());
            } catch (RuntimeException exception) {
                log.error("Nacos 动态路由解析失败，保留上一版本，dataId={}, group={}",
                        properties.getDataId(), properties.getGroup(), exception);
            }
        }
    };

    private volatile List<RouteDefinition> routeDefinitions = List.of();

    private volatile boolean listenerRegistered;

    public NacosRouteDefinitionRepository(NacosConfigManager configManager,
                                          ObjectMapper objectMapper,
                                          ApplicationEventPublisher eventPublisher,
                                          DynamicRouteProperties properties) {
        this.configService = configManager.getConfigService();
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        try {
            String configInfo = configService.getConfigAndSignListener(
                    properties.getDataId(),
                    properties.getGroup(),
                    properties.getTimeoutMs(),
                    configListener
            );
            listenerRegistered = true;
            replaceRoutes(parseRoutes(configInfo));
            log.info("已从 Nacos 加载动态路由，dataId={}, group={}, routeCount={}",
                    properties.getDataId(), properties.getGroup(), routeDefinitions.size());
        } catch (NacosException exception) {
            log.warn("连接 Nacos 加载动态路由失败，Gateway 将继续使用静态路由，dataId={}, group={}",
                    properties.getDataId(), properties.getGroup(), exception);
        } catch (RuntimeException exception) {
            log.error("Nacos 动态路由初始化失败，保存的路由不会被应用，dataId={}, group={}",
                    properties.getDataId(), properties.getGroup(), exception);
        }
    }

    @Override
    public Flux<RouteDefinition> getRouteDefinitions() {
        return Flux.defer(() -> Flux.fromIterable(routeDefinitions));
    }

    @Override
    public Mono<Void> save(Mono<RouteDefinition> route) {
        return route.flatMap(candidate -> Mono.fromRunnable(() -> upsertRoute(candidate))
                .subscribeOn(Schedulers.boundedElastic())
                .then());
    }

    @Override
    public Mono<Void> delete(Mono<String> routeId) {
        return routeId.flatMap(id -> Mono.fromRunnable(() -> removeRoute(id))
                .subscribeOn(Schedulers.boundedElastic())
                .then());
    }

    /**
     * 从 Nacos 重新加载路由，并强制刷新 Gateway 路由缓存。
     *
     * @return 重载完成信号
     */
    public Mono<Void> reload() {
        return Mono.fromRunnable(() -> {
                    try {
                        String configInfo;
                        if (listenerRegistered) {
                            configInfo = configService.getConfig(
                                    properties.getDataId(),
                                    properties.getGroup(),
                                    properties.getTimeoutMs()
                            );
                        } else {
                            configInfo = configService.getConfigAndSignListener(
                                    properties.getDataId(),
                                    properties.getGroup(),
                                    properties.getTimeoutMs(),
                                    configListener
                            );
                            listenerRegistered = true;
                        }
                        replaceRoutes(parseRoutes(configInfo));
                        publishRefreshEvent();
                    } catch (NacosException exception) {
                        throw new IllegalStateException("从 Nacos 读取动态路由失败", exception);
                    }
                })
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    public List<RouteDefinition> currentRoutes() {
        return routeDefinitions;
    }

    /**
     * 校验路由定义，供写入接口在进入异步线程前快速失败。
     *
     * @param route 路由定义
     */
    public void validate(RouteDefinition route) {
        if (route == null) {
            throw new IllegalArgumentException("路由定义不能为空");
        }
        if (route.getId() == null || route.getId().isBlank()) {
            throw new IllegalArgumentException("路由 id 不能为空");
        }
        if (route.getUri() == null) {
            throw new IllegalArgumentException("路由 uri 不能为空");
        }
        if (route.getPredicates() == null || route.getPredicates().isEmpty()) {
            throw new IllegalArgumentException("路由至少需要一个 predicate");
        }
        route.getPredicates().forEach(predicate -> {
            if (predicate.getName() == null || predicate.getName().isBlank()) {
                throw new IllegalArgumentException("predicate name 不能为空");
            }
        });
        if (route.getFilters() != null) {
            route.getFilters().forEach(filter -> {
                if (filter.getName() == null || filter.getName().isBlank()) {
                    throw new IllegalArgumentException("filter name 不能为空");
                }
            });
        }
    }

    private void upsertRoute(RouteDefinition route) {
        validate(route);
        synchronized (mutationLock) {
            Map<String, RouteDefinition> routes = routesById(routeDefinitions);
            routes.put(route.getId(), route);
            persistRoutes(routes.values().stream().toList());
            replaceRoutes(List.copyOf(routes.values()));
        }
        publishRefreshEvent();
    }

    private void removeRoute(String routeId) {
        if (routeId == null || routeId.isBlank()) {
            throw new IllegalArgumentException("路由 id 不能为空");
        }
        synchronized (mutationLock) {
            Map<String, RouteDefinition> routes = routesById(routeDefinitions);
            if (routes.remove(routeId) == null) {
                return;
            }
            persistRoutes(routes.values().stream().toList());
            replaceRoutes(List.copyOf(routes.values()));
        }
        publishRefreshEvent();
    }

    private void persistRoutes(List<RouteDefinition> routes) {
        try {
            String content = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(routes);
            boolean published = configService.publishConfig(
                    properties.getDataId(),
                    properties.getGroup(),
                    content,
                    "json"
            );
            if (!published) {
                throw new IllegalStateException("Nacos 返回发布失败");
            }
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("动态路由无法序列化为 JSON", exception);
        } catch (NacosException exception) {
            throw new IllegalStateException("向 Nacos 发布动态路由失败", exception);
        }
    }

    private List<RouteDefinition> parseRoutes(String configInfo) {
        if (configInfo == null || configInfo.isBlank()) {
            return List.of();
        }
        try {
            List<RouteDefinition> parsed = objectMapper.readValue(configInfo, ROUTE_LIST_TYPE);
            Map<String, RouteDefinition> uniqueRoutes = new LinkedHashMap<>();
            for (RouteDefinition route : parsed) {
                validate(route);
                if (uniqueRoutes.put(route.getId(), route) != null) {
                    throw new IllegalArgumentException("存在重复路由 id: " + route.getId());
                }
            }
            return List.copyOf(uniqueRoutes.values());
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("动态路由 JSON 格式非法", exception);
        }
    }

    private Map<String, RouteDefinition> routesById(List<RouteDefinition> routes) {
        Map<String, RouteDefinition> result = new LinkedHashMap<>();
        routes.forEach(route -> result.put(route.getId(), route));
        return result;
    }

    private void replaceRoutes(List<RouteDefinition> routes) {
        routeDefinitions = List.copyOf(routes);
    }

    private void publishRefreshEvent() {
        eventPublisher.publishEvent(new RefreshRoutesEvent(this));
    }

    @Override
    public void destroy() {
        if (listenerRegistered) {
            configService.removeListener(properties.getDataId(), properties.getGroup(), configListener);
        }
    }
}