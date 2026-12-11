package com.example.gateway.controller;

import com.alibaba.cloud.nacos.NacosConfigManager;
import com.example.gateway.config.DynamicRouteProperties;
import com.example.gateway.route.NacosRouteDefinitionRepository;
import java.util.List;
import java.util.Map;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Spring Cloud Gateway 动态路由实验接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/gateway-lab")
public class GatewayLabController {

    private final NacosRouteDefinitionRepository routeRepository;

    private final RouteDefinitionLocator routeDefinitionLocator;

    private final NacosConfigManager configManager;

    private final DynamicRouteProperties properties;

    public GatewayLabController(NacosRouteDefinitionRepository routeRepository,
                                RouteDefinitionLocator routeDefinitionLocator,
                                NacosConfigManager configManager,
                                DynamicRouteProperties properties) {
        this.routeRepository = routeRepository;
        this.routeDefinitionLocator = routeDefinitionLocator;
        this.configManager = configManager;
        this.properties = properties;
    }

    @GetMapping("/routes")
    public List<RouteDefinition> dynamicRoutes() {
        return routeRepository.currentRoutes();
    }

    @GetMapping("/effective-routes")
    public Flux<RouteDefinition> effectiveRoutes() {
        return routeDefinitionLocator.getRouteDefinitions();
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of(
                "dataId", properties.getDataId(),
                "group", properties.getGroup(),
                "nacosServerStatus", configManager.getConfigService().getServerStatus(),
                "dynamicRouteCount", routeRepository.currentRoutes().size()
        );
    }

    @PostMapping("/routes")
    public Mono<RouteDefinition> save(@RequestBody RouteDefinition route) {
        validate(route);
        return routeRepository.save(Mono.just(route)).thenReturn(route);
    }

    @DeleteMapping("/routes/{routeId}")
    public Mono<Map<String, Object>> delete(@PathVariable String routeId) {
        return routeRepository.delete(Mono.just(routeId))
                .thenReturn(Map.of("deleted", routeId));
    }

    @PostMapping("/reload")
    public Mono<Map<String, Object>> reload() {
        return routeRepository.reload()
                .then(Mono.fromSupplier(() -> Map.of(
                        "reloaded", true,
                        "dynamicRouteCount", routeRepository.currentRoutes().size()
                )));
    }

    private void validate(RouteDefinition route) {
        try {
            routeRepository.validate(route);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleUnavailable(IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadRequest(IllegalArgumentException exception) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", exception.getMessage()));
    }
}