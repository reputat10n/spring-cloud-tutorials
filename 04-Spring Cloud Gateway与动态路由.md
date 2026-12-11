# 第 04 篇：Spring Cloud Gateway 与动态路由

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：理解 Gateway 路由模型、请求处理链、服务发现路由、动态路由刷新与生产网关治理  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Spring Cloud Gateway 4.3.0、Spring Cloud Alibaba 2025.0.0.0、Nacos Server 3.3.0、Nacos Client 3.0.3  
> **配套代码**：[code/01-architecture-demo/gateway-service](code/01-architecture-demo/gateway-service/)（沿用并扩展现有工程）  
> **完成日期**：2026-12-09  
> **作者**：zhouzj

---

## 0. 本篇目标

前三篇解决了服务发现、配置加载和动态配置刷新。本篇进入微服务的统一入口：

> **外部请求如何进入系统，如何被匹配、过滤、转发，并在不重启网关的情况下安全改变路由？**

学完本篇应该能够回答：

1. Spring Cloud Gateway、Nginx 和 Kubernetes Ingress 各自解决什么问题？
2. `Route`、`Predicate`、`Filter`、`RouteDefinition` 之间是什么关系？
3. 一次请求从进入 Gateway 到访问后端服务，完整经过哪些组件？
4. 为什么 Predicate 之间是“与”，多个 Route 之间又按什么规则选择？
5. `StripPrefix`、`RewritePath`、全局 Filter 和路由 Filter 有什么区别？
6. `lb://user-service` 如何最终变成某个实例的 IP 和端口？
7. “服务实例变化”和“路由规则变化”为什么不是一回事？
8. 修改 Nacos 中的路由配置后，为什么必须刷新 Gateway 的路由缓存？
9. Nacos 不可用时，已加载的路由和尚未加载的路由分别会怎样？
10. 动态路由在生产环境如何做鉴权、校验、灰度、回滚和审计？

本篇不仅实现一个路由 CRUD 接口，还会把路由持久化到 Nacos Config，验证外部发布、热刷新、重启恢复、非法配置保护、Nacos 故障和恢复重载。

---

## 1. Spring Cloud Gateway 的定位

### 1.1 南北向流量与东西向流量

微服务系统通常有两类流量：

```text
互联网用户 / 移动端 / 第三方系统
                |
                | 南北向流量
                v
          API Gateway
                |
                | 东西向流量
                v
        Order / User / Payment ...
```

- **南北向流量**：系统外部进入系统内部；
- **东西向流量**：系统内部服务之间互相调用。

Gateway 主要处理南北向流量，负责：

- 统一入口；
- 路由转发；
- 鉴权与令牌校验；
- 限流与访问控制；
- 跨域；
- 请求/响应头处理；
- 灰度路由；
- 协议适配；
- 日志、指标和链路追踪。

OpenFeign 和 LoadBalancer 主要处理东西向流量。Gateway 不应该替代服务间 RPC，也不是业务聚合层。

### 1.2 Gateway、Nginx、Ingress 的边界

| 能力 | Nginx | Kubernetes Ingress | Spring Cloud Gateway |
| --- | --- | --- | --- |
| 主要定位 | 高性能反向代理/负载均衡 | Kubernetes 七层入口规范 | JVM 微服务 API 网关 |
| 动态服务发现 | 需额外集成 | 依赖 Ingress Controller | 原生支持 Spring Cloud LoadBalancer |
| 业务鉴权 | 通常需 Lua/外部服务 | Controller 能力差异较大 | Filter 可直接接入 Spring 生态 |
| 编程模型 | C/Lua/配置 | Kubernetes 资源 | Java + Reactor |
| 适合位置 | 边缘入口 | 集群入口 | 微服务统一业务网关 |
| 性能特点 | 极高、资源占用低 | 取决于 Controller | 开发效率高，但受 JVM 和 Reactor 模型影响 |

常见生产架构不是三选一，而是组合：

```text
CDN / WAF
   -> Nginx / 云负载均衡
   -> Kubernetes Ingress
   -> Spring Cloud Gateway
   -> 微服务
```

Spring Cloud Gateway 的优势在 Spring 生态和业务治理，不是取代所有边缘代理。

### 1.3 WebFlux 技术栈

当前依赖：

```xml
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-starter-gateway-server-webflux</artifactId>
</dependency>
```

Spring Cloud Gateway Server WebFlux 基于：

- Spring WebFlux；
- Project Reactor；
- Netty；
- 非阻塞 I/O。

因此 Gateway 模块不能同时引入传统 Spring MVC Web 应用依赖，否则自动配置会冲突。需要 Servlet 的应用应作为普通微服务部署，而不是塞进 Gateway 进程。

---

## 2. Route、Predicate、Filter 与 RouteDefinition

### 2.1 四个核心对象

| 对象 | 作用 |
| --- | --- |
| `Route` | 运行时的一条完整路由 |
| `Predicate` | 判断当前请求是否匹配该路由 |
| `Filter` | 在转发前后修改请求、响应或执行治理逻辑 |
| `RouteDefinition` | Route 的可配置、可序列化定义 |

它们的关系可以表示成：

```text
RouteDefinition
  ├─ id
  ├─ uri
  ├─ order
  ├─ predicates[]
  │    └─ PredicateDefinition
  ├─ filters[]
  │    └─ FilterDefinition
  └─ metadata

        convertToRoute()
                |
                v

Route
  ├─ id
  ├─ uri
  ├─ order
  ├─ AsyncPredicate<ServerWebExchange>
  ├─ GatewayFilter[]
  └─ metadata
```

`RouteDefinition` 是“配置态”，`Route` 是“运行态”。

例如：

```yaml
spring:
  cloud:
    gateway:
      server:
        webflux:
          routes:
            - id: user-service-route
              uri: lb://user-service
              predicates:
                - Path=/api/users/**
              filters:
                - StripPrefix=1
```

上述 YAML 最终会被转换为 `RouteDefinition`，再转换为 `Route`。

### 2.2 一条路由的字段

| 字段 | 说明 | 生产注意点 |
| --- | --- | --- |
| `id` | 路由唯一标识 | 必须稳定、可读，不能由请求方任意覆盖 |
| `uri` | 转发目标 | 可以是 `lb://service`、`http://host`、`https://host`、`ws://host` |
| `order` | 路由顺序 | 数值越小越先参与匹配，冲突路由要明确优先级 |
| `predicates` | 匹配条件 | 同一路由的多个 Predicate 是 AND 关系 |
| `filters` | 路由级过滤器 | 只作用于当前 Route |
| `metadata` | 扩展元数据 | 可用于灰度、审计、路由标签，但不要存放敏感信息 |

### 2.3 匹配规则

同一 Route 内：

```text
Path AND Method AND Header ...
```

多个 Route 之间：

1. 按 `order` 排序；
2. 依次计算 Predicate；
3. 选择第一个完整匹配的 Route；
4. 进入该 Route 的 Filter Chain。

因此路由冲突通常不是“所有匹配路由都执行”，而是“先匹配到的 Route 生效”。例如：

```yaml
- id: special-user-route
  order: 0
  uri: lb://user-v2
  predicates:
    - Path=/api/users/**
    - Header=X-Canary,true

- id: normal-user-route
  order: 10
  uri: lb://user-v1
  predicates:
    - Path=/api/users/**
```

带灰度 Header 的请求先匹配 v2 路由，普通请求匹配 v1 路由。

---

## 3. 一次请求的完整处理链

### 3.1 主流程

```text
HTTP Request
    |
    v
HttpWebHandlerAdapter
    |
    v
RoutePredicateHandlerMapping
    |
    |-- 遍历 Route，执行 Predicate
    |-- 找到第一条匹配路由
    v
FilteringWebHandler
    |
    |-- 合并 GlobalFilter + Route GatewayFilter
    |-- 按 order 排序
    v
Pre Filter
    |
    v
ReactiveLoadBalancerClientFilter
    |
    |-- 解析 lb://user-service
    |-- 选择 User Service 实例
    v
NettyRoutingFilter
    |
    |-- 发起真实 HTTP 请求
    v
User Service
    |
    v
Response Filter（反向执行）
    |
    v
HTTP Response
```

核心类：

- `RoutePredicateHandlerMapping`：路由匹配；
- `FilteringWebHandler`：执行过滤器链；
- `ReactiveLoadBalancerClientFilter`：把 `lb://` 解析为具体实例；
- `NettyRoutingFilter`：真正发起下游 HTTP 请求；
- `CachingRouteLocator`：缓存 Route Locator 的结果；
- `RefreshRoutesEvent`：通知缓存失效并重建路由。

### 3.2 Predicate 与 Filter 的执行时机

Predicate 只负责回答：

> 这个请求是否应该进入当前 Route？

Filter 才负责：

- 修改路径；
- 增加或删除 Header；
- 鉴权；
- 限流；
- 重试；
- 熔断；
- 记录日志；
- 修改请求体或响应体。

不要在 Predicate 中写复杂业务调用。Predicate 在每次路由查找时执行，要求快速、无副作用。

### 3.3 Filter 的顺序

Filter 分为：

- `GlobalFilter`：全局生效；
- `GatewayFilter`：绑定在某个 Route 上。

二者合并后按 `Ordered` 排序。请求阶段按顺序执行，响应阶段沿调用链反向执行。

```text
Filter A pre
  Filter B pre
    下游请求
  Filter B post
Filter A post
```

这也是鉴权 Filter 通常应在路由 Filter 之前执行、响应头处理 Filter 通常会在返回阶段生效的原因。

### 3.4 Reactor 模型下不要使用 ThreadLocal

Gateway 请求可能在不同 Reactor 线程上继续处理。传统基于 `ThreadLocal` 的上下文传递方式并不可靠，应使用：

- `ServerWebExchange` attributes；
- Reactor Context；
- 链路追踪库提供的上下文传播机制。

阻塞数据库查询、同步远程调用和 `Thread.sleep()` 都可能拖垮 Netty Event Loop。本文的动态路由写入使用 `Schedulers.boundedElastic()` 隔离 Nacos 的阻塞调用，只是一个实验级做法；生产代码仍应严格控制阻塞任务和线程池容量。

---
## 4. 常用 Predicate

| Predicate | 典型配置 | 用途 |
| --- | --- | --- |
| `Path` | `Path=/api/users/**` | 按路径匹配 |
| `Method` | `Method=GET,POST` | 按 HTTP 方法匹配 |
| `Header` | `Header=X-Tenant,tenant-a` | 按请求头匹配 |
| `Query` | `Query=debug` | 按查询参数匹配 |
| `Cookie` | `Cookie=sessionId,.*` | 按 Cookie 匹配 |
| `Host` | `Host=**.example.com` | 按域名匹配 |
| `Weight` | `Weight=gray,80` | 按权重灰度 |
| `After` | `After=2026-12-09T00:00:00+08:00[Asia/Shanghai]` | 指定时间之后匹配 |
| `Before` | `Before=...` | 指定时间之前匹配 |
| `Between` | `Between=...,...` | 时间窗口 |
| `RemoteAddr` | `RemoteAddr=192.168.0.0/16` | 按来源地址匹配 |

### 4.1 Path 匹配

```yaml
predicates:
  - Path=/api/orders/**,/api/payments/**
```

路径模板支持变量，例如：

```yaml
predicates:
  - Path=/api/users/{userId}
filters:
  - SetPath=/users/{userId}
```

### 4.2 Header 与 Query 组合

```yaml
predicates:
  - Path=/api/reports/**
  - Method=GET
  - Header=X-Tenant,tenant-a
  - Query=format,pdf
```

该路由要求四个条件全部满足。

### 4.3 灰度权重

```yaml
- id: user-gray-v2
  uri: lb://user-v2
  predicates:
    - Path=/api/users/**
    - Weight=user-gray,20

- id: user-gray-v1
  uri: lb://user-v1
  predicates:
    - Path=/api/users/**
    - Weight=user-gray,80
```

生产灰度不能只依赖随机权重，还应结合用户、租户、设备、地域和版本标签，并保证可观测、可回滚。

---

## 5. 常用 Filter

### 5.1 路由 Filter

| Filter | 作用 |
| --- | --- |
| `StripPrefix=n` | 删除前 n 个路径段 |
| `PrefixPath=/api` | 增加路径前缀 |
| `RewritePath=regex,replacement` | 正则重写路径 |
| `SetPath=/users/{id}` | 设置目标路径 |
| `AddRequestHeader` | 增加请求头 |
| `AddResponseHeader` | 增加响应头 |
| `RemoveRequestHeader` | 删除请求头 |
| `DedupeResponseHeader` | 去除重复响应头 |
| `RequestSize` | 限制请求体大小 |
| `Retry` | 重试下游请求 |
| `CircuitBreaker` | 熔断 |
| `RequestRateLimiter` | 限流 |

### 5.2 StripPrefix 的路径计算

配置：

```text
Path=/dynamic/users/**
StripPrefix=1
```

请求：

```text
/dynamic/users/1
```

删除前 1 段后：

```text
/users/1
```

如果配置成：

```text
StripPrefix=2
```

则变成：

```text
/1
```

实验中最容易出现的 404 不是 Gateway 没有匹配路由，而是 `StripPrefix` 计算错误，导致下游收到的路径不存在。

### 5.3 全局 Filter 与路由 Filter

全局 Filter 适合：

- 统一认证；
- 请求 ID；
- 统一日志；
- 安全响应头；
- 全局限流；
- 灰度标记。

路由 Filter 适合：

- 某个服务的路径重写；
- 某个接口的超时/重试；
- 某个业务域的特殊协议适配。

不要把某个服务特有的路径改写规则放进全局 Filter。

---

## 6. `lb://`、服务发现与 LoadBalancer

### 6.1 服务名路由

```yaml
uri: lb://user-service
```

不是“访问名为 user-service 的 DNS 主机”，而是：

```text
lb://user-service
   |
   v
ReactiveLoadBalancerClientFilter
   |
   v
LoadBalancer
   |
   v
DiscoveryClient / Nacos
   |
   v
某个实例：192.168.1.20:8081
```

依赖中必须有 Spring Cloud LoadBalancer 和服务发现客户端，否则可能出现：

- 找不到 `user-service`；
- 路由没有可用实例；
- `503 Service Unavailable`。

### 6.2 实例变化与路由变化

必须区分：

| 变化 | 示例 | 负责组件 |
| --- | --- | --- |
| 服务实例变化 | User Service 从 2 个实例变成 3 个 | Nacos Discovery + LoadBalancer |
| 路由规则变化 | `/api/users/**` 改成 `/users/**` | Gateway RouteDefinition + 路由刷新 |

实例变化通常不需要重启 Gateway；路由规则变化则必须让 Gateway 的 Route Locator/缓存重新读取配置。

这就是本文单独实现动态 RouteDefinition Repository 的原因。只把 YAML 从 Nacos 拉下来，并不等于 Gateway 会自动知道路由定义已经变化。

### 6.3 503 的典型原因

- `lb://user-service` 没有可用实例；
- LoadBalancer 依赖缺失；
- Nacos 命名空间、Group、集群不一致；
- 服务实例健康检查失败；
- 路由 uri 拼写错误；
- 动态路由已写入，但刷新事件没有触发；
- Gateway 与目标服务的网络不可达。

---

## 7. 动态路由的几种方案

### 7.1 方案对比

| 方案 | 优点 | 风险 |
| --- | --- | --- |
| `application.yml` | 简单、可审查、随应用发布 | 修改需重启或重新发布 |
| Gateway Actuator 管理接口 | 可在线增删 | 安全边界、持久化、审计需要额外建设 |
| Nacos/Config Center | 持久化、版本化、统一治理 | 需要显式刷新、校验和故障降级 |
| 数据库 | 易做管理后台和权限 | 网关强依赖数据库，数据库故障影响配置 |
| Redis | 读写性能好、适合集群共享 | 数据治理、版本和回滚能力需自建 |
| DiscoveryLocator | 按服务名自动生成路由 | 路由规则难精细化，生产通常不直接开启 |

### 7.2 推荐的分层

```text
管理控制面（Control Plane）
  配置平台 / 管理后台 / CI 审核
          |
          | 发布、校验、审计、回滚
          v
Nacos Config / Database
          |
          | 配置通知
          v
Gateway 数据面（Data Plane）
  RouteDefinitionRepository
          |
          | RefreshRoutesEvent
          v
  CachingRouteLocator -> Route
```

Nacos 负责配置存储和变更通知，Gateway 负责把配置转换成运行时路由。

### 7.3 为什么不能直接改 `GatewayProperties`

`GatewayProperties` 是配置属性对象，绑定的是 `spring.cloud.gateway...routes`。即使 Nacos 刷新了属性值，也不代表：

- `RouteDefinitionLocator` 已经重新读取；
- `CachingRouteLocator` 的缓存已经失效；
- 已创建的运行时 `Route` 和 Filter 链已经重建。

最可靠的做法是：

1. 自定义 `RouteDefinitionRepository`；
2. 从 Nacos 读取并校验 RouteDefinition；
3. 更新内存中的 RouteDefinition 快照；
4. 发布 `RefreshRoutesEvent`；
5. 让 `CachingRouteLocator` 重新获取 Route。

### 7.4 实验结果证明

实验中出现过以下现象：

- Nacos 中已经出现 `gateway-routes.json`，但 Gateway 内存动态路由数量仍为 0；
- 外部发布配置并等待监听器回调后，路由数量自动变成 1；
- Nacos 宕机后，已经加载的路由仍可访问；
- Nacos 宕机时冷启动 Gateway，动态路由数量为 0；
- Nacos 恢复后，执行重载接口，路由重新出现。

这说明“配置存在”和“运行时路由已生效”是两个不同状态。

---

## 8. 配套实验工程

### 8.1 工程结构

```text
gateway-service/
  src/main/java/com/example/gateway/
    GatewayServiceApplication.java
    config/
      DynamicRouteProperties.java
    route/
      NacosRouteDefinitionRepository.java
    controller/
      GatewayLabController.java
  src/main/resources/
    application.yml
  samples/
    gateway-routes.json
```

沿用现有工程：

```text
code/01-architecture-demo
```

### 8.2 依赖

`gateway-service/pom.xml` 增加：

```xml
<dependency>
    <groupId>com.alibaba.cloud</groupId>
    <artifactId>spring-cloud-starter-alibaba-nacos-config</artifactId>
</dependency>
```

已有的依赖继续保留：

```xml
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-starter-gateway-server-webflux</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-starter-loadbalancer</artifactId>
</dependency>
<dependency>
    <groupId>com.alibaba.cloud</groupId>
    <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
</dependency>
```

### 8.3 `application.yml`

关键配置：

```yaml
spring:
  application:
    name: gateway-service
  config:
    import:
      - "optional:nacos:gateway-service.yaml?group=${NACOS_CONFIG_GROUP:DEFAULT_GROUP}&refreshEnabled=true"
  cloud:
    nacos:
      discovery:
        server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:8848}
        register-enabled: true
      config:
        server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:8848}
        group: ${NACOS_CONFIG_GROUP:DEFAULT_GROUP}
        timeout: 5000
        max-retry: 3
    gateway:
      server:
        webflux:
          routes:
            - id: user-service-route
              uri: lb://user-service
              predicates:
                - Path=/api/users/**
              filters:
                - StripPrefix=1

gateway-lab:
  route-config:
    data-id: ${GATEWAY_ROUTE_DATA_ID:gateway-routes.json}
    group: ${NACOS_CONFIG_GROUP:DEFAULT_GROUP}
    timeout-ms: 5000
```

注意版本差异：

- 当前使用 `spring.cloud.gateway.server.webflux.routes`；
- 旧版本教程中常见的 `spring.cloud.gateway.routes` 可能已经不适用；
- 升级时不要直接复制旧文章配置，应以当前版本官方文档和实际自动配置为准。

### 8.4 Nacos 路由仓库

核心设计：

```java
@Component
public class NacosRouteDefinitionRepository
        implements RouteDefinitionRepository, InitializingBean, DisposableBean {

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
}
```

路由变更后：

```java
eventPublisher.publishEvent(new RefreshRoutesEvent(this));
```

同时实现 Nacos 监听器：

```java
private final Listener configListener = new Listener() {
    @Override
    public Executor getExecutor() {
        return null;
    }

    @Override
    public void receiveConfigInfo(String configInfo) {
        try {
            replaceRoutes(parseRoutes(configInfo));
            publishRefreshEvent();
        } catch (RuntimeException exception) {
            // 保留上一版本路由，并记录告警
        }
    }
};
```

设计要点：

1. RouteDefinition 列表使用 `AtomicReference` 或 volatile 快照；
2. 写入 Nacos 前先做格式、ID、URI、Predicate 校验；
3. Nacos 发布失败时不替换本地路由；
4. 非法 JSON 保留上一版本路由；
5. 变更成功后发布 `RefreshRoutesEvent`；
6. 写入接口应限制在管理网络中，不能暴露到公网。

### 8.5 管理接口

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| `GET` | `/gateway-lab/routes` | 查看 Nacos 中的动态 RouteDefinition |
| `GET` | `/gateway-lab/effective-routes` | 查看 Gateway 当前生效的路由 |
| `GET` | `/gateway-lab/status` | 查看 Nacos 状态和动态路由数量 |
| `POST` | `/gateway-lab/routes` | 新增或更新路由 |
| `DELETE` | `/gateway-lab/routes/{routeId}` | 删除路由 |
| `POST` | `/gateway-lab/reload` | 从 Nacos 强制重载并刷新缓存 |

这些接口仅用于学习实验，不是生产管理后台。生产环境应增加：

- 管理身份认证；
- RBAC；
- CSRF/防重放；
- 独立管理端口或管理网络；
- 操作审计；
- 配置审核和灰度发布。

### 8.6 示例路由

`gateway-service/samples/gateway-routes.json`：

```json
[
  {
    "id": "dynamic-user-route",
    "uri": "lb://user-service",
    "predicates": [
      {
        "name": "Path",
        "args": {
          "_genkey_0": "/dynamic/users/**"
        }
      }
    ],
    "filters": [
      {
        "name": "StripPrefix",
        "args": {
          "_genkey_0": "1"
        }
      }
    ],
    "order": 0,
    "enabled": true
  }
]
```

请求：

```text
GET /dynamic/users/1
```

经过 `StripPrefix=1` 后转发：

```text
GET /users/1
```

---
## 9. 实际动态路由实验

### 9.1 编译

```bash
mvn -B -DskipTests clean package
```

本次实测：

```text
[INFO] BUILD SUCCESS
```

### 9.2 启动

先启动 Nacos Server 3.3.0，再启动服务：

```bash
java -jar user-service/target/user-service-1.0.0.jar
java -jar gateway-service/target/gateway-service-1.0.0.jar
```

为避免与本机其他进程冲突，本次实验使用了：

```bash
java -jar user-service/target/user-service-1.0.0.jar \
  --server.port=18081

java -jar gateway-service/target/gateway-service-1.0.0.jar \
  --server.port=18080
```

Nacos 使用：

```text
http://127.0.0.1:8848
```

### 9.3 查看初始状态

```bash
curl http://localhost:18080/gateway-lab/status
```

初始结果：

```json
{
  "dataId": "gateway-routes.json",
  "group": "DEFAULT_GROUP",
  "nacosServerStatus": "UP",
  "dynamicRouteCount": 0
}
```

查看生效路由：

```bash
curl http://localhost:18080/gateway-lab/effective-routes
```

可以看到静态路由：

```json
[
  {
    "id": "user-service-route",
    "uri": "lb://user-service",
    "predicates": [
      {
        "name": "Path",
        "args": {
          "_genkey_0": "/api/users/**"
        }
      }
    ]
  },
  {
    "id": "order-service-route",
    "uri": "lb://order-service"
  }
]
```

这说明静态路由由 `application.yml` 提供，动态路由仓库初始为空。

### 9.4 通过 Gateway 管理接口发布动态路由

```bash
curl -X POST http://localhost:18080/gateway-lab/routes \
  -H 'Content-Type: application/json' \
  -d '{
    "id": "dynamic-user-route",
    "uri": "lb://user-service",
    "predicates": [
      {
        "name": "Path",
        "args": {
          "_genkey_0": "/dynamic/users/**"
        }
      }
    ],
    "filters": [
      {
        "name": "StripPrefix",
        "args": {
          "_genkey_0": "1"
        }
      }
    ],
    "order": 0,
    "enabled": true
  }'
```

立即查看：

```bash
curl http://localhost:18080/gateway-lab/effective-routes
```

路由 ID 中可以看到：

```text
dynamic-user-route
user-service-route
order-service-route
```

访问：

```bash
curl http://localhost:18080/dynamic/users/1
```

本次实测响应：

```json
{
  "id": 1,
  "name": "张三",
  "instancePort": 18081
}
```

这证明：

- 动态 RouteDefinition 已写入仓库；
- `RefreshRoutesEvent` 已触发；
- Gateway 已完成路由缓存刷新；
- `lb://user-service` 已通过 LoadBalancer 找到 User Service；
- `StripPrefix=1` 和下游路径均正确。

如果错误配置成 `StripPrefix=2`，请求 `/dynamic/users/1` 会被转发成 `/1`，本次实验中实际得到：

```json
{
  "status": 404,
  "path": "/1"
}
```

### 9.5 从 Nacos 外部发布路由

为了模拟配置平台直接修改 Nacos，而不是调用 Gateway 的 CRUD 接口，本次实验启动 `config-lab` 的发布接口：

```bash
java -jar config-lab/target/config-lab-1.0.0.jar \
  --server.port=18091
```

向同一个 Nacos DataId 发布：

```text
DataId: gateway-routes.json
Group: DEFAULT_GROUP
Type: json
```

内容：

```json
[
  {
    "id": "dynamic-user-route-v2",
    "uri": "lb://user-service",
    "predicates": [
      {
        "name": "Path",
        "args": {
          "_genkey_0": "/v2/users/**"
        }
      }
    ],
    "filters": [
      {
        "name": "StripPrefix",
        "args": {
          "_genkey_0": "1"
        }
      }
    ],
    "order": 0,
    "enabled": true
  }
]
```

无需重启 Gateway，等待 Nacos Listener 回调后再次查询：

```json
[
  {
    "id": "dynamic-user-route-v2",
    "uri": "lb://user-service"
  }
]
```

访问新路径：

```bash
curl http://localhost:18080/v2/users/2
```

实测响应：

```json
{
  "id": 2,
  "name": "李四",
  "instancePort": 18081
}
```

旧路径：

```bash
curl -i http://localhost:18080/dynamic/users/1
```

返回 `404`，说明旧 RouteDefinition 已被新配置替换，而不是新旧路由同时残留。

### 9.6 验证重启恢复

重启 Gateway 后再次访问：

```bash
curl http://localhost:18080/gateway-lab/routes
curl http://localhost:18080/v2/users/2
```

本次实测动态路由仍然存在，代理请求仍返回 User Service 的响应。这说明路由已经持久化到 Nacos，而不是只存在 Gateway 进程内存中。

Nacos 在这里承担“持久化配置源”，Gateway 进程内只保存运行时快照。

### 9.7 验证非法配置保护

向 `gateway-routes.json` 发布非法 JSON：

```json
[{]
```

Nacos 发布接口会返回成功，因为配置中心通常只负责保存文本，不一定理解 Gateway 路由语义。Gateway Listener 解析失败后应保留上一版本。

本次实测：

- 动态路由仍然是 `dynamic-user-route-v2`；
- `/v2/users/2` 仍然正常；
- 日志中出现 JSON 解析失败；
- 没有用非法配置覆盖内存路由。

这是一个非常重要的安全属性：**配置中心发布成功，不代表业务配置有效。**

### 9.8 验证删除或清空

发布：

```json
[]
```

监听器收到配置后会把动态路由列表替换为空：

```bash
curl http://localhost:18080/gateway-lab/routes
```

返回：

```json
[]
```

业务请求随即变成 `404`，而 `application.yml` 中的静态路由仍然存在。这验证了：

- 动态路由和静态路由是两个独立来源；
- 清空动态配置只影响动态 RouteDefinition；
- 已缓存的 Route 必须通过 `RefreshRoutesEvent` 才会失效。

### 9.9 验证 Nacos 故障

在动态路由已经加载的前提下停止 Nacos。

查看状态：

```json
{
  "nacosServerStatus": "DOWN",
  "dynamicRouteCount": 1
}
```

已经加载的动态路由仍然可以访问，原因包括：

- RouteDefinition 已保存在 Gateway 内存；
- LoadBalancer 和 Nacos Discovery 仍可能使用本地服务实例缓存；
- 路由缓存不会因为 Nacos 短暂不可用而立即清空。

此时尝试新增路由，管理接口返回：

```text
503 Service Unavailable
```

实验响应：

```json
{
  "error": "Nacos 返回发布失败"
}
```

这个行为是正确的：无法持久化到权威配置源时，不应该悄悄只写本地内存，否则网关重启后路由会丢失，集群实例之间也会不一致。

### 9.10 验证 Nacos 宕机时冷启动

停止 Nacos 后重启 Gateway：

```text
dynamicRouteCount = 0
```

访问 `/v2/users/2` 返回 `404`。

这说明“运行中缓存”和“冷启动可恢复”不是同一件事：

- 运行中：路由已经进入 JVM，Nacos 短暂损坏通常不会立刻丢失；
- 冷启动：需要重新从 Nacos 读取配置，读取不到时动态路由为空；
- 静态 YAML 路由不依赖 Nacos Config，仍然可以被加载。

因此生产环境必须：

1. 对 Nacos 做高可用；
2. 为动态路由设计安全的本地快照；
3. 有启动失败或降级策略；
4. 在配置源恢复后自动或人工触发重载。

### 9.11 Nacos 恢复后的重载

Nacos 恢复后，实验先观察到：

```text
nacosServerStatus = UP
dynamicRouteCount = 0
```

执行：

```bash
curl -X POST http://localhost:18080/gateway-lab/reload
```

返回：

```json
{
  "reloaded": true,
  "dynamicRouteCount": 1
}
```

再次访问 `/v2/users/2` 成功。

仓库在重载时会检查 Listener 是否已经成功注册；如果首次启动时 Nacos 不可用，恢复后的重载会重新执行 `getConfigAndSignListener`，避免“只读到一次配置，但后续修改收不到通知”。

生产实现还应该加入有上限的自动重试、退避和告警，而不是只依赖管理员手工调用重载接口。

---

## 10. 关键源码与阅读顺序

### 10.1 自动配置入口

可以从以下类开始：

- `GatewayAutoConfiguration`
- `GatewayLoadBalancerAutoConfiguration`
- `GatewayRedisAutoConfiguration`（使用 Redis 路由仓库时）

重点观察：

- `RouteDefinitionLocator` 如何组合；
- `PropertiesRouteDefinitionLocator` 如何读取配置；
- 用户自定义的 `RouteDefinitionRepository` 如何进入组合链；
- `RouteLocator` 如何由 RouteDefinition 转换而来；
- `CachingRouteLocator` 如何注册监听器。

### 10.2 RouteDefinition 转换

核心类：

```text
RouteDefinitionRouteLocator
```

重点方法：

```text
getRoutes()
convertToRoute()
loadGatewayFilters()
```

它负责：

- 遍历 RouteDefinition；
- 根据 PredicateDefinition.name 找到 RoutePredicateFactory；
- 根据 FilterDefinition.name 找到 GatewayFilterFactory；
- 构造 AsyncPredicate 和 GatewayFilter；
- 生成运行时 Route。

路由配置中的：

```text
Path
StripPrefix
```

本质上是工厂名。拼写错误会导致 RouteDefinition 转换失败或路由不可用。

### 10.3 路由刷新

核心类：

```text
CachingRouteLocator
```

它监听：

```text
RefreshRoutesEvent
```

处理逻辑可以概括为：

1. 清除 routes 缓存；
2. 重新调用 delegate RouteLocator；
3. 重新收集 Route；
4. 让后续请求使用新路由。

这解释了为什么只修改 Nacos 配置还不够，必须让 Gateway 收到刷新事件。

### 10.4 请求匹配与执行

建议按以下顺序阅读：

```text
RoutePredicateHandlerMapping
  -> RoutePredicateHandlerMapping.lookupRoute
  -> FilteringWebHandler.handle
  -> FilteringWebHandler.getCombinedFilters
  -> ReactiveLoadBalancerClientFilter
  -> NettyRoutingFilter
```

调试时可以观察：

- 当前请求匹配了哪个 Route；
- Route 的 order；
- Predicate 的返回结果；
- Filter 链顺序；
- `lb://` 被解析成哪个实例；
- 下游实际收到什么路径。

---

## 11. 生产环境治理

### 11.1 路由 ID 规范

建议使用：

```text
业务域-服务名-版本或用途
```

例如：

```text
member-user-v1
member-user-canary
trade-order-v2
trade-order-gray
```

不要使用：

- 随机 UUID 作为长期路由 ID；
- 用户输入直接作为路由 ID；
- 频繁变化的实例 IP 作为路由 ID。

### 11.2 配置发布流程

推荐：

```text
开发提交变更
  -> Schema/语义校验
  -> 自动测试
  -> 审批
  -> 小流量实例发布
  -> 指标观察
  -> 全量发布
  -> 旧版本保留可回滚
```

至少校验：

- JSON/YAML 语法；
- Route ID 唯一；
- URI 协议允许；
- Predicate 和 Filter 工厂存在；
- 路径模板合法；
- 目标服务存在；
- Filter 参数类型正确；
- 不允许公网管理接口。

### 11.3 管理接口安全

生产环境不要把本文的 `/gateway-lab/**` 直接暴露到公网。

建议：

- 独立管理端口；
- Spring Security 认证；
- RBAC；
- IP 白名单；
- mTLS；
- 操作审计；
- 发布幂等；
- 变更审批；
- 防止任意 `http://` URI 形成 SSRF；
- 禁止动态添加危险 Filter。

### 11.4 路由冲突

检查：

- `order` 是否明确；
- 是否有过宽的 `/**`；
- 是否有多个 Path 重叠；
- Header/Query 条件是否足够具体；
- 灰度路由和兜底路由是否成对存在；
- 删除灰度路由后是否有回退路径。

### 11.5 超时与重试

Gateway 层要统一考虑：

- 连接超时；
- 响应超时；
- 重试次数；
- 幂等性；
- 重试风暴；
- 熔断；
- 连接池；
- 下游限流。

不要对非幂等 POST 请求盲目开启重试。

### 11.6 可观测性

建议采集：

- 路由 ID；
- 下游服务名；
- 实例地址；
- HTTP 状态码；
- 延迟分布；
- Filter 执行耗时；
- 限流/熔断次数；
- 路由刷新次数和结果；
- 配置版本；
- Nacos 连接状态。

特别注意动态路由发布的审计：

```text
谁在什么时间发布
旧版本是什么
新版本是什么
影响哪些路由
是否成功刷新
是否出现 404/503 突增
```

### 11.7 网关高可用

- 至少两个 Gateway 实例；
- 前面部署负载均衡；
- 配置中心高可用；
- 管理接口与业务端口隔离；
- 发布时滚动更新；
- 路由配置保持向后兼容；
- 灰度先影响少部分网关实例或请求。

---
## 12. 常见故障排查

### 12.1 返回 404

按顺序检查：

1. 请求路径是否满足 Path Predicate；
2. Predicate 是否多个条件全部满足；
3. Route order 是否让其他路由先匹配；
4. 动态 Route 是否真的进入 effective routes；
5. `StripPrefix` 是否删除过多或过少；
6. 下游服务自身是否存在对应路径。

### 12.2 返回 503

检查：

- `lb://` 服务名是否与注册中心一致；
- Nacos Namespace、Group、Cluster 是否一致；
- User Service 是否成功注册；
- LoadBalancer 是否存在；
- 目标实例是否健康；
- Gateway 是否能访问目标 IP 和端口。

### 12.3 修改 Nacos 后没有刷新

检查：

- Gateway 是否注册了 Nacos Listener；
- Nacos 是否恢复了但首次监听注册失败；
- DataId、Group 是否一致；
- 配置内容是否合法；
- 是否发布 `RefreshRoutesEvent`；
- 是否查询了缓存中的旧路由；
- 是否调用了重载接口并观察返回结果。

### 12.4 Nacos 发布成功但路由无效

配置中心成功只代表文本发布成功，不代表 Gateway 语义正确。

检查：

- JSON/YAML 格式；
- `PredicateDefinition.name` 是否为有效工厂；
- `FilterDefinition.name` 是否有效；
- `args` 键名是否正确；
- `StripPrefix` 参数是否合理；
- Route ID 是否重复；
- URI 是否合法。

### 12.5 Nacos 宕机后冷启动

检查：

- Nacos 是否高可用；
- `optional:` 是否导致静默降级；
- 是否有本地路由快照；
- 静态兜底路由是否覆盖关键流量；
- 是否有启动告警；
- 恢复后是否重新加载并重新注册 Listener。

### 12.6 Gateway 启动报 Web MVC 冲突

Gateway WebFlux 模块不要同时引入：

- `spring-boot-starter-web`；
- Servlet MVC 控制器；
- 与 WebFlux 冲突的过滤器/自动配置。

如果同一个工程既要提供管理后台又要做 Gateway，建议拆分进程或采用明确的 WebFlux 方案。

---

## 13. 动手练习

### 练习 1：修改路由目标

把动态路由从 `lb://user-service` 改成直接地址：

```text
http://127.0.0.1:8081
```

比较：

- 直连地址与 `lb://` 的区别；
- 服务实例增减是否会影响路由；
- 生产环境为什么通常使用 `lb://`。

### 练习 2：制造路由冲突

增加两条都匹配 `/api/users/**` 的路由，设置不同 `order` 和 URI，验证实际选择哪一条。然后用 Header 或 `Weight` 做灰度隔离。

### 练习 3：验证 StripPrefix

分别使用 `StripPrefix=1`、`StripPrefix=2`、`RewritePath`，记录下游实际收到的路径。

### 练习 4：发布非法配置

发布缺字段、重复 ID、非法 URI、错误 Filter 名称的配置，验证：

- 哪个阶段报错；
- 旧路由是否保留；
- 是否需要回滚；
- 管理接口返回什么状态码。

### 练习 5：模拟 Nacos 故障

先加载路由，再停止 Nacos，验证：

- 已有路由是否仍可访问；
- 新路由能否发布；
- 重启 Gateway 后动态路由是否还在；
- 恢复后如何处理。

### 练习 6：设计生产方案

为你当前的业务设计：

- 路由 ID 命名；
- Nacos DataId/Group；
- 管理接口权限；
- 配置审核；
- 灰度；
- 回滚；
- 监控；
- 故障降级。

---

## 14. 本篇结论

必须记住：

1. **Gateway 处理南北向流量，OpenFeign/LoadBalancer 处理东西向流量。**
2. **Predicate 决定是否匹配，Filter 决定进入路由之后怎么处理。**
3. **同一 Route 的 Predicate 是 AND，多个 Route 按 order 竞争匹配。**
4. **`lb://service-name` 依赖服务发现和 LoadBalancer。**
5. **服务实例变化不等于路由规则变化。**
6. **动态路由必须有 RouteDefinition 存储、校验、刷新和缓存失效机制。**
7. **Nacos 发布成功不等于路由语义有效。**
8. **Nacos 短暂故障时运行中的路由可能继续工作，但冷启动和重新加载是另一条链路。**
9. **动态路由管理接口属于高风险管理面，不能直接暴露到公网。**

下一篇将进入：

> **《05 OpenFeign 服务调用》**

重点讨论：

- `@FeignClient` 代理对象如何创建；
- 接口方法如何变成 HTTP 请求；
- Feign 与 LoadBalancer、Nacos 的协作；
- 超时、重试、错误解码和日志；
- 请求头传播、认证和链路追踪；
- Feign 生产治理与故障排查。

---

## 参考资料

- [Spring Cloud Gateway 官方文档](https://docs.spring.io/spring-cloud-gateway/reference/)
- [Spring Cloud Gateway Server WebFlux](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux.html)
- [Spring Cloud LoadBalancer 官方文档](https://docs.spring.io/spring-cloud-commons/reference/spring-cloud-commons/loadbalancer.html)
- [Spring Cloud Alibaba Nacos Discovery](https://sca.aliyun.com/docs/2025.x/user-guide/nacos/quick-start/)
- [Spring Cloud Alibaba Nacos Config](https://sca.aliyun.com/docs/2025.x/user-guide/nacos/config/quick-start/)
- [Nacos 官方文档](https://nacos.io/docs/latest/)

> **版本提示**：本文结果基于 2026-12-09 的本地实验环境。Spring Cloud Gateway 4.3.0 使用 `spring.cloud.gateway.server.webflux` 配置前缀；升级 Spring Boot、Spring Cloud 或 Spring Cloud Alibaba 后，配置前缀、路由仓库自动配置、Actuator 端点和 WebFlux 依赖名称都可能变化，必须重新核对官方兼容矩阵并重跑本文实验。