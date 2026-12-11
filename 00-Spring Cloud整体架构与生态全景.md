# 第 00 篇：Spring Cloud 整体架构与生态全景

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：只建立全局认知，理解组件边界、运行链路和版本体系，不展开工程搭建  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Spring Cloud Alibaba 2025.0.0.0、Nacos Server 3.3.0  
> **下一篇**：[第 01 篇：最小微服务工程搭建](01-最小微服务工程搭建.md)  
> **完成日期**：2026-12-10  
> **作者**：zhouzj

---

## 0. 本篇要达到什么目标

很多人学习 Spring Cloud 时，会陷入“组件清单式学习”：

- 学完 Nacos 学 Gateway；
- 学完 Gateway 学 OpenFeign；
- 学完 OpenFeign 学 Sentinel；
- 每个组件都能跑一个 Demo，但无法解释它们在完整系统中的位置。

本篇不先追求组件细节，而是先建立完整的架构地图。本篇只描述概览、组件边界和运行链路，不包含工程创建、依赖复制和启动命令。读完后应能独立回答：

1. Spring Boot、Spring Cloud 和 Spring Cloud Alibaba 的职责边界是什么？
2. 一次外部请求如何经过 Gateway、业务服务和注册中心？
3. Nacos、Gateway、OpenFeign、LoadBalancer 分别解决什么问题？
4. 注册中心的“实例变化”和网关的“路由变化”为什么不是同一件事？
5. 一个最小 Spring Cloud 系统为什么需要 `gateway-service`、`order-service`、`user-service` 三个进程？
6. 为什么版本管理、网络超时和局部失败必须从架构阶段就纳入设计？

---

## 1. 先理解：为什么需要微服务和 Spring Cloud

### 1.1 单体应用不是天然落后的

一个典型的单体 Spring Boot 应用具有很多优点：

- 开发、调试和部署简单；
- 模块之间通过方法调用通信，不存在网络不确定性；
- 数据通常在一个数据库中，事务处理简单；
- 早期团队规模小，迭代速度快；
- 日志、监控和排障路径短。

因此，不能因为“微服务很流行”就把所有系统拆成微服务。微服务不是架构目标，而是一种在特定组织、业务和规模下解决复杂度的手段。

### 1.2 微服务引入的新问题

当单体被拆成多个独立进程后，原本的方法调用变成了网络调用，系统会突然面对：

| 单体中的问题 | 微服务中的新问题 |
| --- | --- |
| 方法调用 | HTTP/RPC 调用、序列化、超时 |
| 本地对象查找 | 服务实例发现 |
| 配置文件 | 配置中心、动态刷新、版本管理 |
| 本地事务 | 分布式事务、最终一致性 |
| 进程内异常 | 网络超时、重试、熔断、流量放大 |
| 单一日志 | 跨服务 TraceId、集中式日志 |
| 单体部署 | 多实例、健康检查、滚动发布 |
| 单点数据库 | 数据拆分、缓存、消息队列 |

微服务架构的核心难点可以概括为三个词：

> **网络不可靠、局部会失败、整体要可治理。**

### 1.3 Spring Cloud 的价值

Spring Cloud 并不是一个“替代 Spring Boot 的框架”，也不是一个必须统一使用某家厂商组件的封闭平台。它更准确的定义是：

> 一套面向分布式系统的开发工具集和集成规范，用统一的编程模型把注册发现、配置、负载均衡、网关、容错、消息、追踪等能力接入 Spring 应用。

它主要提供三类价值：

1. **统一抽象**：例如 `DiscoveryClient`、`LoadBalancerClient`、`CircuitBreaker`；
2. **统一集成**：通过 Starter、自动配置和 BOM 把第三方组件接入 Spring Boot；
3. **统一治理入口**：让不同基础设施能够以相似方式被业务代码使用。

---

## 2. Spring Boot、Spring Cloud、Spring Cloud Alibaba 的边界

### 2.1 三者不是同一层的东西

| 名称 | 主要职责 | 解决的问题 |
| --- | --- | --- |
| Spring Boot | 应用开发与自动配置 | 如何快速构建、启动和配置一个 Java 应用 |
| Spring Cloud | 分布式系统基础设施集成 | 多个应用之间如何发现、调用、路由和治理 |
| Spring Cloud Alibaba | Spring Cloud 的扩展生态 | 如何接入 Nacos、Sentinel、Seata 等 Alibaba 生态组件 |

可以把它们理解为：

```text
Spring Boot
  = 单个应用的开发底座

Spring Cloud
  = 微服务之间协作的通用能力层

Spring Cloud Alibaba
  = 在 Spring Cloud 能力层上增加 Alibaba 生态实现
```

### 2.2 Spring Cloud Alibaba 不是 Spring Cloud 的替代品

Spring Cloud Alibaba 并不是要把 Spring Cloud 官方组件全部替换掉。它更像是：

- Nacos 替代或补充 Eureka、部分 Config 能力；
- Sentinel 补充熔断、限流和流量治理；
- Seata 补充分布式事务；
- RocketMQ 等组件补充消息通信。

因此完全可以采用混合架构：

```text
Nacos                 注册中心 + 配置中心
Spring Cloud Gateway  统一入口
OpenFeign             声明式服务调用
LoadBalancer          客户端负载均衡
Sentinel              流量治理
Seata                 分布式事务
```

“混合架构”不是妥协，而是 Spring Cloud 生态的正常使用方式。真正需要避免的是版本和组件关系不匹配。

### 2.3 Spring Cloud 不是 RPC 框架

Spring Cloud 自己不负责定义一种新的远程调用协议。它通常将 HTTP、OpenFeign、WebClient、消息队列、gRPC 等能力统一接入 Spring 编程模型。

所以要把“通信方式”和“治理能力”分开看：

- OpenFeign 是声明式 HTTP 调用方式；
- LoadBalancer 决定调用哪一个服务实例；
- Nacos 提供服务实例目录；
- Sentinel 负责限制、熔断和降级；
- Micrometer/OpenTelemetry 负责观测调用链。

---

## 3. Spring Cloud 组件全景

### 3.1 按功能域划分

| 功能域 | Spring Cloud 官方生态 | Spring Cloud Alibaba | 典型职责 |
| --- | --- | --- | --- |
| 服务注册发现 | Eureka、Consul、ZooKeeper | Nacos Discovery | 服务实例注册、发现和上下线 |
| 配置中心 | Spring Cloud Config、Consul Config | Nacos Config | 集中配置、环境隔离、动态刷新 |
| API 网关 | Spring Cloud Gateway | 直接使用 Gateway | 统一入口、路由、过滤和鉴权 |
| 服务调用 | OpenFeign、RestClient、WebClient | 可使用 OpenFeign | 服务间 HTTP 调用 |
| 负载均衡 | Spring Cloud LoadBalancer | 可使用官方方案 | 从实例列表中选择目标实例 |
| 熔断限流 | Resilience4j、CircuitBreaker | Sentinel | 熔断、限流、降级、隔离 |
| 分布式事务 | 无统一内置实现 | Seata | 跨服务事务协调 |
| 消息通信 | Spring Cloud Stream | RocketMQ 等 | 解耦、异步和最终一致性 |
| 链路追踪 | Micrometer Tracing、OpenTelemetry | 可配合使用 | Trace、Span 和上下文传播 |

### 3.2 组件之间的关系

不要孤立地记忆组件。可以先记住下面这条最常用的主链路：

```text
客户端
  -> Gateway
  -> Order Service
  -> OpenFeign
  -> LoadBalancer
  -> User Service
```

支撑这条链路的横向能力是：

```text
Nacos Discovery 提供“有哪些 User Service 实例”
LoadBalancer    决定“这次调用哪个实例”
OpenFeign       把 Java 方法调用翻译成 HTTP 请求
Gateway         负责从外部进入系统后的统一路由
Sentinel        在下游异常或流量过大时保护系统
Tracing         把一次请求在多个服务中的日志串起来
```

### 3.3 不要混淆三组概念

#### 第一组：注册中心与配置中心

Nacos 同时提供服务发现和配置管理，但它内部仍然是两个不同能力：

- 服务注册发现：回答“服务实例在哪里”；
- 配置中心：回答“应用应该使用什么配置”。

Spring Cloud Config 不是注册中心；Eureka 也不负责完整的配置中心职责；Consul 的 KV 存储可以用于配置，但它和 Spring Cloud Config 是不同实现路线。

#### 第二组：网关与负载均衡

Gateway 是请求进入系统后的统一入口，负责路由、过滤、鉴权等；LoadBalancer 负责在多个下游实例之间选择一个实例。

Gateway 可以使用 LoadBalancer，但二者不能互相替代。

#### 第三组：服务实例变化与路由规则变化

这是生产环境中最容易混淆的一点：

- **服务实例变化**：`user-service` 从 2 个实例变成 3 个实例。使用 `lb://user-service` 时，路由规则通常不需要变化，LoadBalancer 会从最新实例列表中选取。
- **路由规则变化**：新增了一条 `/api/payment/**` 的路由，或者将 `/api/order/**` 改成 `/api/orders/**`。这是 Gateway 的路由定义发生了变化，需要单独的动态路由机制。

---

## 4. 一张完整的运行时架构图

下面是一个典型的 Spring Cloud 系统：

```mermaid
flowchart LR
    C[浏览器 / 移动端] --> G[Spring Cloud Gateway]
    G --> O[order-service]
    G --> U[user-service]
    O --> F[OpenFeign]
    F --> L[Spring Cloud LoadBalancer]
    L --> U2[user-service 实例 1]
    L --> U3[user-service 实例 2]
    G --> N[Nacos Discovery]
    O --> N
    U --> N
    O --> S[Sentinel]
    U --> S
    G --> M[Micrometer / OpenTelemetry]
    O --> M
    U --> M
```

### 4.1 南北向流量

从外部进入系统的请求通常经过：

```text
客户端 -> DNS / 公网负载均衡 -> Gateway -> 内部服务
```

Gateway 的职责包括：

- 统一路径和协议入口；
- 身份认证和权限校验；
- 路由断言；
- 请求过滤和响应过滤；
- 限流、灰度、日志和跨域处理。

### 4.2 东西向流量

微服务之间的调用通常经过：

```text
order-service -> OpenFeign -> LoadBalancer -> user-service 实例
```

这里的关键不是“写一个 HTTP 客户端”，而是：

- 如何通过服务名找到实例；
- 如何选择实例；
- 实例不可用时如何处理；
- 如何避免重试把故障放大；
- 如何把 TraceId、用户上下文和请求头传递下去。

### 4.3 控制面与数据面

虽然 Spring Cloud 不是 Service Mesh，但可以借用控制面和数据面的思维方式理解：

- **控制面**：Nacos 保存服务目录和配置，Gateway 保存路由定义；
- **数据面**：具体请求经过 Gateway、LoadBalancer、HTTP Client 和业务服务。

控制面配置错误，数据面通常无法正常工作；控制面本身也可能故障，因此必须设计缓存、降级、重试和告警策略。

---

## 5. 一次请求的完整生命周期

以 `GET /api/orders/1001` 为例：

### 阶段一：系统启动

1. `gateway-service`、`order-service`、`user-service` 启动。
2. 各服务读取本地配置，并从 Nacos 获取相应远程配置。
3. 服务实例向 Nacos 注册服务名、IP、端口和元数据。
4. Nacos 维护实例列表并通过心跳、健康状态判断实例是否可用。
5. Gateway 和 Order Service 从 Nacos 获取服务实例列表，并在本地缓存。

### 阶段二：外部请求进入

1. 请求到达 Gateway 的 `8080` 端口。
2. Gateway 的 `RoutePredicateHandlerMapping` 根据路径匹配路由。
3. `Path=/api/orders/**` 命中订单路由。
4. Gateway 执行路由过滤器，例如 `StripPrefix=1`。
5. 路由的目标 URI 是 `lb://order-service`。
6. `ReactiveLoadBalancerClientFilter` 识别 `lb` 协议，向 LoadBalancer 请求一个订单服务实例。
7. Gateway 将请求转发到选中的 `order-service` 实例。

### 阶段三：服务间调用

1. `order-service` 收到订单查询请求。
2. 业务代码调用 `UserClient.getUser(1L)`。
3. OpenFeign 根据接口定义生成 HTTP 请求。
4. OpenFeign 的负载均衡客户端再次向 LoadBalancer 请求 `user-service` 实例。
5. LoadBalancer 选择一个用户服务实例，例如 `8081`。
6. `user-service` 返回用户信息。
7. Order Service 聚合订单和用户信息后返回 Gateway。
8. Gateway 把响应返回给客户端。

### 阶段四：异常与治理

如果下游变慢或失败，需要进一步处理：

- 超时：避免请求无限等待；
- 重试：只对幂等请求和可恢复错误进行有限重试；
- 熔断：一段时间内快速失败，防止故障扩散；
- 降级：返回缓存、默认值或可理解的业务错误；
- 限流：保护自身和下游不被突发流量打垮；
- 观测：通过 TraceId、指标和日志定位是哪一段链路出了问题。

---

## 6. Spring Cloud 的核心设计思想

### 6.1 面向接口的抽象

Spring Cloud 通常不要求业务代码直接依赖某个注册中心客户端，而是依赖统一抽象。例如：

```java
public interface DiscoveryClient {
    List<ServiceInstance> getInstances(String serviceId);
}
```

业务代码关注的是“获取某个服务的实例列表”，而不是“如何调用 Nacos HTTP API”。

### 6.2 Starter + 自动配置

一个 Starter 通常包含：

- 依赖集合；
- 自动配置类；
- 默认配置；
- 条件装配逻辑；
- 配置元数据。

Spring Boot 3.x 之后，自动配置主要通过以下文件注册：

```text
META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
```

例如 Nacos Discovery 的自动配置会包含服务注册、服务发现、负载均衡和端点相关配置。理解这个机制，排障时就能判断“为什么引入了 Starter，但某个 Bean 没有生效”。

### 6.3 约定优于配置

Spring Cloud 使用大量默认约定降低接入成本：

- 默认通过 `spring.application.name` 作为服务名；
- 默认使用 HTTP 和服务端端口；
- 默认使用轮询负载均衡；
- 默认提供健康检查和指标端点。

但生产环境必须明确配置，不能把“默认能跑”当成“默认适合生产”。

### 6.4 BOM 管理依赖版本

Spring Cloud 通过 BOM 统一管理一组组件版本。常见 BOM 包括：

- `spring-boot-dependencies`
- `spring-cloud-dependencies`
- `spring-cloud-alibaba-dependencies`

BOM 解决的是“版本组合”问题，不是“任意版本都能互相兼容”。Spring Boot、Spring Cloud 和 Spring Cloud Alibaba 必须按照官方兼容矩阵组合。

---

## 7. 关键源码与调用链视角

本节不做逐行源码注释，而是建立阅读源码的入口。具体版本中类包名可能变化，但调用思想基本一致。

### 7.1 服务发现：从注册到查询

Nacos Discovery 的自动配置入口可以关注：

```text
com.alibaba.cloud.nacos.discovery.NacosDiscoveryAutoConfiguration
com.alibaba.cloud.nacos.registry.NacosServiceRegistryAutoConfiguration
com.alibaba.cloud.nacos.discovery.NacosDiscoveryClient
com.alibaba.cloud.nacos.discovery.reactive.NacosReactiveDiscoveryClient
```

可以把核心流程简化为：

```text
Spring 容器启动
  -> NacosDiscoveryAutoConfiguration
  -> 创建 ServiceRegistry / DiscoveryClient
  -> 应用注册到 Nacos
  -> 业务或框架调用 getInstances(serviceId)
  -> 结合本地缓存和 Nacos 服务端数据返回实例列表
```

需要区分：

- `NacosServiceRegistry`：负责注册、注销和实例状态；
- `NacosDiscoveryClient`：负责查询服务实例；
- `NacosReactiveDiscoveryClient`：为 WebFlux/Gateway 提供响应式发现能力。

### 7.2 LoadBalancer：服务名如何变成 IP 和端口

当 URI 是下面这种形式时：

```text
lb://user-service
```

`lb` 不是普通 HTTP 协议，而是 Spring Cloud 的负载均衡标记。框架会：

```text
解析 URI
  -> 识别 lb scheme
  -> 取出 serviceId = user-service
  -> 调用 LoadBalancerClientFactory
  -> 获取该服务对应的 ReactorLoadBalancer
  -> 从 ServiceInstance 列表中选择一个实例
  -> 重写为 http://ip:port
```

常见入口包括：

- `LoadBalancerClientFactory`
- `ReactorLoadBalancer`
- `ReactiveLoadBalancerClientFilter`
- `FeignBlockingLoadBalancerClient`

默认实现通常是轮询策略，但生产环境往往需要结合权重、版本、区域、灰度标签和实例健康状态做自定义选择。

### 7.3 Gateway：路由匹配与过滤链

Spring Cloud Gateway 的核心概念是：

```text
Route = Predicate + Filter + URI
```

请求经过 Gateway 时可以关注以下链路：

```text
RoutePredicateHandlerMapping
  -> 根据 Predicate 选出 Route
  -> FilteringWebHandler
  -> 执行 GatewayFilter / GlobalFilter
  -> ReactiveLoadBalancerClientFilter
  -> 转发到目标服务实例
```

几个容易混淆的类：

| 类/概念 | 作用 |
| --- | --- |
| `RouteDefinitionLocator` | 从哪里读取路由定义 |
| `RouteDefinitionRouteLocator` | 将定义转换为可执行 Route |
| `CachingRouteLocator` | 缓存 Route，避免每次请求重新计算 |
| `RoutePredicateHandlerMapping` | 根据请求选择路由 |
| `FilteringWebHandler` | 执行路由对应的过滤器链 |
| `ReactiveLoadBalancerClientFilter` | 处理 `lb://` 并选择实例 |

动态路由的本质是让 `RouteDefinitionLocator` 能感知外部配置变化，并在安全的前提下刷新 Route 缓存。Nacos 中服务实例变化和 Gateway 路由定义变化，仍然要走不同的刷新路径。

### 7.4 OpenFeign：接口如何变成 HTTP 请求

`@FeignClient(name = "user-service")` 的接口不会由业务开发者手写实现，Spring Cloud 会通过工厂和动态代理生成实现。

核心过程：

```text
FeignClientFactoryBean
  -> 创建 Feign 客户端
  -> 解析接口上的 @GetMapping 等注解
  -> 生成方法元数据
  -> 创建代理对象
  -> 调用时编码请求
  -> 通过 Feign Client 发起 HTTP 调用
  -> 解码响应
```

当 classpath 中存在 LoadBalancer 时，调用链会加入负载均衡客户端：

```text
Feign 代理
  -> FeignBlockingLoadBalancerClient
  -> 选择 ServiceInstance
  -> 替换请求 URL
  -> HTTP Client
```

这就解释了为什么 OpenFeign 接口里通常只写服务名，不需要写死 IP。

### 7.5 源码阅读建议

建议按照下面的顺序阅读，而不是从某个大型自动配置类开始逐行翻：

1. 先看自动配置导入文件，确认哪些类被装配；
2. 找到创建核心 Bean 的方法；
3. 打印或断点观察 Bean 的实际类型；
4. 跟踪一次请求的调用链；
5. 再看缓存、重试、健康检查等边界逻辑；
6. 最后看版本差异和扩展点。

---

## 8. 版本体系：Spring Cloud 最容易踩的坑

### 8.1 Spring Cloud 使用 Release Train 版本

Spring Cloud 常使用 `2025.0.x`、`2025.1.x` 这样的 Release Train 版本。它和单个组件的版本不是同一层级：

```text
Spring Cloud Release Train
  -> 管理 Spring Cloud Gateway 版本
  -> 管理 OpenFeign 版本
  -> 管理 LoadBalancer 版本
  -> 管理 Commons 版本
```

Spring Cloud Alibaba 又维护自己的版本体系，例如 `2025.0.0.0`。不能只看 Spring Boot 版本就推断 Alibaba 也有对应版本。

### 8.2 兼容矩阵示例

以下表格用于说明匹配关系，实际项目必须以启动时的官方兼容矩阵为准：

| Spring Boot | Spring Cloud | Spring Cloud Alibaba |
| --- | --- | --- |
| 4.0.x | 2025.1.x | 2025.1.x |
| 3.5.x | 2025.0.x | 2025.0.x |
| 3.2.x | 2023.x | 2023.x |

本文配套示例使用：

```text
Java 21
Spring Boot 3.5.0
Spring Cloud 2025.0.0
Spring Cloud Alibaba 2025.0.0.0
Nacos Server 3.3.0（本地 standalone）
```

> Spring Boot、Spring Cloud、Spring Cloud Alibaba 三者必须一起验证，不能只升级其中一个依赖。升级前先查官方兼容矩阵，再执行完整的编译、启动和接口回归。

### 8.3 BOM 到底管理了什么

父工程通常会有类似配置：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-dependencies</artifactId>
            <version>${spring-boot.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.cloud</groupId>
            <artifactId>spring-cloud-dependencies</artifactId>
            <version>${spring-cloud.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
        <dependency>
            <groupId>com.alibaba.cloud</groupId>
            <artifactId>spring-cloud-alibaba-dependencies</artifactId>
            <version>${spring-cloud-alibaba.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

需要强调：

- BOM 管理的是版本，不负责替你解决所有兼容性问题；
- 不要在子模块中随意覆盖 Nacos Client、Spring Cloud Commons 等基础依赖版本；
- 发生冲突时使用依赖树、有效 POM 和启动日志确认实际版本；
- 版本升级要在测试环境验证配置绑定、自动配置和序列化行为。

### 8.4 排查版本问题的常用命令

```bash
mvn dependency:tree
mvn help:effective-pom
mvn dependency:tree -Dincludes=com.alibaba.nacos:nacos-client
mvn dependency:tree -Dverbose
```

---

## 9. 本篇总结

### 9.1 必须记住的五句话

1. **Spring Boot 解决单个应用如何运行，Spring Cloud 解决多个应用如何协作。**
2. **Nacos 提供实例目录，LoadBalancer 选择实例，OpenFeign 发起调用，Gateway 接收外部流量。**
3. **服务实例变化由注册发现和负载均衡处理，路由规则变化由 Gateway 处理。**
4. **网络调用一定存在超时、重试、局部失败和一致性问题，不能按本地方法调用思考。**
5. **先确定版本基线和组件边界，再开始写工程；否则后续配置和排错成本会快速放大。**

### 9.2 与下一篇的边界

第 0 篇只回答“系统由什么组成、请求如何流动”。

第 1 篇开始实际操作：创建 Maven 多模块父工程，搭建 `user-service`、`order-service` 和 `gateway-service`，启动 Nacos，并完成一条可以访问的完整调用链。

---

## 10. 下一篇

继续阅读：[第 01 篇：最小微服务工程搭建](01-最小微服务工程搭建.md)。

