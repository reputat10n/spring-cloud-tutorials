# 第 02 篇：Nacos 注册发现与服务治理

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：深入理解 Nacos 服务注册、服务发现、实例模型、缓存和故障行为  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Spring Cloud Alibaba 2025.0.0.0、Nacos Server 3.3.0、Nacos Client 3.0.3  
> **配套代码**：[code/01-architecture-demo/discovery-lab](code/01-architecture-demo/discovery-lab/)（沿用并扩展现有工程）  
> **完成日期**：2026-12-09  
> **作者**：zhouzj

---

## 0. 本篇目标

第 0 篇说明了 Nacos 在整个架构中的位置，第 1 篇已经完成 Nacos 自动注册和基础发现链路。本篇要解决更底层的问题：

1. 一个 Spring Boot 服务启动后，如何注册到 Nacos？
2. `DiscoveryClient` 查询服务时，实际调用了哪些 Nacos API？
3. 临时实例和持久化实例到底有什么区别？
4. 心跳、健康状态、实例上下线和客户端缓存之间是什么关系？
5. 命名空间、分组、集群和元数据分别适合表达什么？
6. Nacos 服务端宕机后，客户端为什么还能继续发现服务？
7. 为什么实例已经注销，调用方仍可能短暂出现连接拒绝？
8. 生产环境如何避免注册风暴、错误摘除和配置失控？

本篇仍然坚持“原理 + 源码 + 实战 + 生产实践”，不会只停留在 `spring.cloud.nacos.discovery.server-addr` 这一项配置。

---

## 1. Nacos 的整体结构

### 1.1 Nacos 不只是注册中心

Nacos 同时提供两类核心能力：

| 能力 | 解决的问题 | 典型接口 |
| --- | --- | --- |
| 服务注册发现 | 服务实例在哪里、是否可用 | `NamingService` |
| 配置管理 | 应用运行时应该使用什么配置 | `ConfigService` |

本系列把配置管理放在下一篇，本篇只关注命名服务。

### 1.2 Nacos 的组成

从学习角度可以把 Nacos 分为三部分：

```text
Nacos Server
  ├── Naming Server      服务注册、实例存储、健康状态、订阅推送
  ├── Config Server      配置管理
  └── Console            控制台和运维入口

Nacos Client
  ├── 服务注册
  ├── 服务发现
  ├── 订阅与缓存
  └── 连接管理

Spring Cloud Alibaba
  ├── 自动配置
  ├── DiscoveryClient 适配
  ├── ServiceRegistry 适配
  └── LoadBalancer 集成
```

### 1.3 Nacos 3.x 的端口

本次实验使用 Nacos 3.3.0，部署时至少需要理解三类端口：

| 端口 | 用途 |
| --- | --- |
| `8848` | Nacos Server API 和客户端主连接端口 |
| `9848` | gRPC 客户端通信端口 |
| `8080` 或自定义端口 | Nacos 3.x 控制台端口 |

实验工程把容器内控制台 `8080` 映射为宿主机 `8849`，避免与 Gateway 的 `8080` 冲突。

---

## 2. Nacos 的核心数据模型

### 2.1 层级关系

Nacos 服务发现可以用下面的层级理解：

```text
Namespace
  └── Group
        └── Service
              └── Cluster
                    └── Instance
```

### 2.2 Namespace：命名空间

命名空间用于做较大范围的隔离，常见用法包括：

- 开发、测试、预发、生产环境隔离；
- 不同租户或不同业务域隔离；
- 同一套 Nacos 集群服务多个团队。

命名空间之间默认不能通过普通服务发现互相查询。因此在生产环境中，**绝不能把测试服务注册到生产命名空间**。

### 2.3 Group：分组

分组位于命名空间内部，用于隔离同一命名空间中的服务集合。

典型设计方式：

```text
namespace = dev / test / prod
group     = trading / member / infrastructure
```

也可以按业务域或系统边界分组，但不建议频繁变动。服务名、分组和命名空间一旦成为调用契约，随意变更会影响所有调用方。

### 2.4 Service：服务

服务是逻辑名称，例如：

```text
user-service
order-service
inventory-service
```

Spring Cloud 默认使用：

```yaml
spring:
  application:
    name: user-service
```

作为 Nacos 服务名。

### 2.5 Cluster：集群

集群通常用于表达物理或逻辑位置，例如：

- 同城机房；
- 可用区；
- 地域；
- 业务隔离集群。

本实验把 `discovery-lab` 注册到 `SH` 集群，把 `user-service` 默认注册到 `DEFAULT` 集群。后续可以通过 Nacos API 按集群过滤实例。

### 2.6 Instance：实例

一个服务可以有多个实例。实例通常包含：

```text
serviceName
ip
port
clusterName
weight
healthy
enabled
ephemeral
metadata
instanceId
```

其中最容易被忽略的是：

- `healthy`：Nacos 认为实例是否健康；
- `enabled`：实例是否允许接收流量；
- `ephemeral`：临时实例还是持久化实例；
- `weight`：负载均衡权重；
- `metadata`：版本、区域、灰度等扩展信息。

### 2.7 Metadata：元数据

元数据适合表达：

```yaml
metadata:
  zone: shanghai
  version: v1
  env: gray
```

这些信息可以用于：

- 灰度路由；
- 同区域优先；
- 版本路由；
- 运维标记。

但不要把密码、Token、身份证号等敏感信息放进元数据。服务元数据通常可以被客户端读取。

---

## 3. 服务注册的完整流程

### 3.1 启动链

Spring Cloud 应用启动时，服务注册大致经历：

```text
Spring Boot 启动
  -> 读取 Nacos Discovery 配置
  -> 创建 NacosServiceManager
  -> 创建 NacosServiceRegistry
  -> 创建 NacosRegistration
  -> NacosAutoServiceRegistration 启动
  -> NacosServiceRegistry.register(...)
  -> NamingService.registerInstance(...)
  -> Nacos Server 保存实例
```

### 3.2 Spring Cloud 与 Nacos 的职责边界

- Spring Cloud 提供 `ServiceRegistry`、`Registration`、`AutoServiceRegistration` 等抽象；
- Spring Cloud Alibaba 提供 Nacos 的实现；
- Nacos Client 负责具体注册、心跳、订阅和本地缓存；
- Nacos Server 负责实例存储、健康状态和集群一致性。

### 3.3 注册实例的关键字段

一个 Spring Cloud 服务实例在 Nacos 中可能表现为：

```json
{
  "serviceName": "user-service",
  "ip": "10.10.203.12",
  "port": 8081,
  "clusterName": "DEFAULT",
  "weight": 1.0,
  "healthy": true,
  "enabled": true,
  "ephemeral": true,
  "metadata": {
    "version": "v1",
    "preserved.register.source": "SPRING_CLOUD"
  }
}
```

`preserved.register.source=SPRING_CLOUD` 是 Spring Cloud Alibaba 注册时保留的来源标记，便于识别实例不是手工注册的。

### 3.4 心跳与健康

本次实验从 Nacos 客户端缓存文件中实际观察到：

```text
instanceHeartBeatInterval = 5000ms
instanceHeartBeatTimeOut  = 15000ms
ipDeleteTimeout           = 30000ms
```

这几个值的含义可以简单理解为：

- 客户端定期发送心跳或保持连接活跃；
- 超过超时阈值没有心跳，实例可能被标记为不健康；
- 更长时间仍未恢复，临时实例可能被删除；
- Nacos Server 最终把变化推送给订阅客户端。

具体时间会受 Nacos 版本、配置和临时/持久化模式影响，不能把默认值当成业务 SLA。

> 注意：`NacosDiscoveryHeartBeatPublisher` 发布的是 Spring Cloud 的 `HeartbeatEvent`，用于 Spring 生态内部事件；它不等同于 Nacos SDK 用来维持实例状态的底层心跳或 gRPC 连接。

### 3.5 优雅下线

应用关闭时，理想流程是：

```text
停止接收新流量
  -> 从 Nacos 注销实例
  -> 等待调用方感知
  -> 处理完存量请求
  -> 关闭 Tomcat / Netty
```

Spring Cloud Alibaba 提供了与优雅关闭相关的配置，例如：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        graceful-shutdown-wait-time: 10000
```

如果直接从操作系统强杀进程，Nacos 只能依靠心跳超时来摘除实例，这个窗口通常比主动注销更长。

---

## 4. 服务发现的完整流程

### 4.1 Spring Cloud 抽象

业务代码通常依赖：

```java
public interface DiscoveryClient {
    List<ServiceInstance> getInstances(String serviceId);
    List<String> getServices();
}
```

Nacos 的实现是：

```text
NacosDiscoveryClient
  -> NacosServiceDiscovery
  -> NamingService.selectInstances(serviceId, group, true)
  -> List<Instance>
  -> List<ServiceInstance>
```

其中 `true` 表示只选择健康实例。

这解释了一个重要现象：

> Nacos 原生查询能看到实例，不代表 Spring Cloud 的 `DiscoveryClient` 一定能看到它。  
> 如果实例 `healthy=false`，Spring Cloud 的默认发现逻辑可能直接过滤掉它。

### 4.2 查询链路

```mermaid
sequenceDiagram
    participant App as Order Service
    participant DC as NacosDiscoveryClient
    participant NSD as NacosServiceDiscovery
    participant NS as NamingService
    participant NC as Nacos Client Cache
    participant Server as Nacos Server

    App->>DC: getInstances("user-service")
    DC->>NSD: getInstances(serviceId)
    NSD->>NS: selectInstances(serviceId, group, true)
    NS->>NC: 读取本地服务缓存
    NC-->>NS: 已缓存的实例列表
    NS->>Server: 订阅/刷新服务信息
    NS-->>NSD: 健康实例
    NSD-->>DC: 转换为 ServiceInstance
    DC-->>App: 实例列表
```

### 4.3 服务列表是如何更新的

Nacos 客户端通常不是每次请求都同步访问 Nacos Server，而是：

1. 首次查询或启动时拉取服务信息；
2. 将结果写入本地内存和本地缓存；
3. 订阅服务变更；
4. 服务端发生实例上下线时推送变化；
5. 客户端更新缓存并触发监听逻辑；
6. LoadBalancer 下次选择实例时使用更新后的列表。

`NacosWatch` 是 Spring Cloud Alibaba 中的关键组件，它实现了 Spring 生命周期接口并负责服务监听相关逻辑。

### 4.4 Gateway 的响应式发现

Gateway 基于 WebFlux，不能直接依赖阻塞式 `DiscoveryClient`，因此还存在：

```text
NacosReactiveDiscoveryClient
```

它把 Nacos 服务列表包装成响应式查询，供 Gateway 和 Reactor 链路使用。

这一点也说明：

> Servlet 服务的发现客户端和 WebFlux 服务的发现客户端，底层数据来源可以相同，但编程模型和调用链不同。

---

## 5. 临时实例与持久化实例

### 5.1 临时实例（Ephemeral）

默认配置：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        ephemeral: true
```

临时实例的特点：

- 依赖客户端连接和心跳；
- 客户端退出或长时间失联后，实例会被删除；
- 更适合普通无状态微服务；
- 强调可用性和最终一致性。

临时实例适合绝大多数 Spring Cloud 业务服务。`user-service`、`order-service` 和 Gateway 默认都应该使用临时实例。

### 5.2 持久化实例（Persistent）

配置：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        ephemeral: false
```

持久化实例的特点：

- 实例信息会保存在 Nacos 数据存储中；
- 不会因为客户端断开就立即被心跳超时删除；
- 需要额外的健康检查机制；
- 更适合有固定地址、需要持久登记的设备或中间件。

### 5.3 实验验证

实验中手工注册了一个持久化实例：

```text
service = manual-service
ip      = 127.0.0.1
port    = 9099
ephemeral = false
cluster = SH
```

Nacos 原生查询返回了实例，但 `healthy=false`：

```json
{
  "serviceName": "DEFAULT_GROUP@@manual-service",
  "ip": "127.0.0.1",
  "port": 9099,
  "clusterName": "SH",
  "ephemeral": false,
  "healthy": false
}
```

而 Spring Cloud `DiscoveryClient` 返回空列表，因为它只选择健康实例。

这说明：

> **持久化注册不等于自动健康。**  
> 手工注册一个持久化实例，如果没有健康检查机制，它可能一直处于不健康状态，无法参与正常的服务发现。

实验中重启 `discovery-lab` 后：

- `manual-service` 持久化实例仍然存在；
- `manual-ephemeral-service` 临时实例的实例列表为空；
- 自动注册的 `discovery-lab` 在新客户端启动后重新注册。

### 5.4 什么时候使用持久化实例

只有在确实需要“实例地址固化、生命周期不由客户端连接决定”时才使用。例如：

- 固定网络设备；
- 传统中间件；
- 需要外部健康检查的节点；
- 特殊迁移场景。

普通 Spring Cloud 微服务不应为了“看起来稳定”而把 `ephemeral` 改成 `false`。这样做可能得到“实例还在、但已经不可用”的假稳定。

---

## 6. Nacos 的 AP / CP 与一致性

### 6.1 不要简单说“Nacos 是 AP 或 CP”

更准确的说法是：

- 临时实例更强调可用性和最终一致性；
- 持久化实例更强调一致性和持久化；
- Nacos 不同类型的服务和数据可能采用不同的数据一致性策略；
- 具体协议实现会随 Nacos 版本变化。

### 6.2 注册中心的一致性与可用性取舍

在注册中心场景中，常见取舍是：

```text
立即返回旧实例列表
  -> 可用性更高，但可能调用到已经下线的实例

等待所有节点达成一致
  -> 数据更一致，但网络分区时可能不可用
```

Spring Cloud 业务调用通常更适合接受短暂不一致，并通过超时、重试、熔断和健康检查处理。金融账务等强一致场景，不能只依赖注册中心保证业务一致性。

### 6.3 生产判断

不要因为“Nacos 支持 AP/CP”就认为可以不做故障设计。真正需要设计的是：

- 注册中心不可用时应用还能否启动；
- 实例列表旧数据还能否安全使用；
- 调用方如何识别并绕过不健康实例；
- 发布过程中如何避免所有实例同时从注册中心消失；
- 控制面和数据面故障是否会互相放大。

---

## 7. 命名空间、分组、集群和元数据的工程实践

### 7.1 推荐模型

```text
Namespace = 环境或租户隔离
Group     = 业务域或系统边界
Service   = 具体微服务
Cluster   = 机房、可用区或物理位置
Metadata  = 版本、区域、灰度、权重等路由信息
```

例如：

```text
namespace: prod
group: trading
service: order-service
cluster: shanghai-zone-a
metadata:
  version: v2
  env: gray
```

### 7.2 实验：分组隔离

实验中把 `grouped-service` 注册到 `LAB_GROUP`：

```text
默认分组查询：[] 
LAB_GROUP 查询：包含 grouped-service
DiscoveryClient 默认分组：[] 
```

这验证了：

- 服务名相同不代表一定能查到；
- 查询必须同时匹配命名空间和分组；
- 配置中的 group 错误会让调用方看到“服务明明注册了却查不到”。

### 7.3 实验：集群隔离

实验观察到：

```text
user-service，cluster=DEFAULT  -> 有实例
user-service，cluster=SH       -> 空
discovery-lab，cluster=SH      -> 有实例
```

集群不是服务名的一部分，但可以作为实例筛选维度。它适合做机房或可用区路由，不适合用来表达应用版本。

### 7.4 元数据设计

推荐使用稳定、可解析的键：

```yaml
metadata:
  version: v1
  zone: shanghai
  env: gray
  weight: "100"
```

不要使用：

- 无结构的超长字符串；
- 频繁变化的临时状态；
- 敏感信息；
- 把整个 JSON 塞进一个 metadata 字段。

---

## 8. 客户端缓存与注册中心故障

### 8.1 本地缓存路径

Nacos Client 会在本地保存服务发现缓存。Windows 上常见路径类似：

```text
C:\Users\<user>\nacos\naming\public\DEFAULT_GROUP%40%40user-service
```

Linux/macOS 通常位于用户目录下的：

```text
~/nacos/naming/<namespace>/<group>@@<service>
```

缓存内容包含逻辑服务名、实例列表、心跳参数和最后刷新时间，不是简单的“临时文件”。

### 8.2 实验：Nacos 服务端不可用

在已经查询过 `user-service` 后停止 Nacos Server，实验得到：

```text
/lab/server-status              -> DOWN
/lab/discovery/user-service     -> 仍返回缓存的 user-service 实例
/lab/registry/user-service      -> 仍返回缓存的 Nacos 原始实例
```

这说明：

1. 服务发现不是永远要求注册中心实时返回；
2. 已加载的客户端缓存可以支撑一段时间的服务发现；
3. 缓存数据可能已经过期；
4. “能查到实例”不等于“注册中心当前健康”。

### 8.3 缓存不是最终一致性保证

缓存适合做故障缓冲，不适合做业务事实来源。使用缓存时必须考虑：

- 缓存里可能有已经下线的实例；
- 新实例可能还没有进入缓存；
- 元数据可能已经变化；
- 实例可能仍显示健康，但业务已经不可用；
- 缓存恢复后可能出现瞬时流量变化。

### 8.4 相关配置

```yaml
spring:
  cloud:
    nacos:
      discovery:
        naming-load-cache-at-start: true
        failure-tolerance-enabled: true
        fail-fast: false
```

需要区分：

- `naming-load-cache-at-start`：启动时是否加载本地命名缓存；
- `failure-tolerance-enabled`：异常时是否启用故障容错；
- `fail-fast`：注册失败时是否直接阻止应用启动。

它们不是同一件事，也不应该在没有验证的情况下同时打开。生产配置需要结合启动依赖、缓存年龄、流量规模和故障恢复流程。

### 8.5 本次实验的重要观察

本次实验中：

- Nacos 停止后，`serverStatus=DOWN`，但 `DiscoveryClient` 仍返回缓存实例；
- 说明本地缓存可以在服务端不可用时继续提供一部分发现能力；
- 但缓存结果不能证明实例仍然健康，调用方仍需要超时、熔断和重试保护。

---

## 9. 关键源码阅读

本节基于：

```text
Spring Cloud Alibaba 2025.0.0.0
Nacos Client 3.0.3
```

不同版本类名可能变化，但调用链思想基本稳定。

### 9.1 自动配置入口

Nacos Discovery Starter 的自动配置导入文件：

```text
META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
```

其中可以找到：

```text
NacosDiscoveryAutoConfiguration
NacosDiscoveryEndpointAutoConfiguration
NacosServiceRegistryAutoConfiguration
NacosDiscoveryClientConfiguration
NacosDiscoveryHeartBeatConfiguration
NacosReactiveDiscoveryClientConfiguration
NacosConfigServerAutoConfiguration
LoadBalancerNacosAutoConfiguration
NacosServiceAutoConfiguration
UtilIPv6AutoConfiguration
```

### 9.2 注册链路

核心类：

```text
NacosServiceRegistryAutoConfiguration
  -> NacosServiceRegistry
  -> NacosRegistration
  -> NacosAutoServiceRegistration
  -> NacosGracefulShutdownDelegate
```

注册调用可以概括为：

```text
AbstractAutoServiceRegistration.start()
  -> NacosAutoServiceRegistration.register()
  -> NacosServiceRegistry.register(registration)
  -> NamingService.registerInstance(serviceId, group, instance)
```

关键点是：注册的不是“Spring Bean”，而是 `Registration` 转换出来的 Nacos `Instance`。

### 9.3 发现链路

核心类：

```text
NacosDiscoveryAutoConfiguration
  -> NacosDiscoveryProperties
  -> NacosServiceDiscovery

NacosDiscoveryClientConfiguration
  -> NacosDiscoveryClient
  -> NacosWatch
```

从字节码可以确认，`NacosServiceDiscovery.getInstances` 最终调用：

```text
NamingService.selectInstances(serviceId, group, true)
```

第三个参数为 `true`，表示只选择健康实例。随后把 Nacos `Instance` 转换为 Spring Cloud `ServiceInstance`，并把 Nacos 信息放入 metadata：

```text
nacos.instanceId
nacos.weight
nacos.cluster
nacos.healthy
nacos.ephemeral
```

### 9.4 响应式发现

```text
NacosReactiveDiscoveryClientConfiguration
  -> NacosReactiveDiscoveryClient
```

Gateway 等 WebFlux 应用应使用响应式发现链路，不能把阻塞式 Nacos 查询直接放到事件循环线程中。

### 9.5 Watch 与本地监听

`NacosWatch` 负责：

- 订阅服务实例变化；
- 检查本地实例状态；
- 处理服务列表变化；
- 在生命周期范围内维持监听。

它不是业务层的“定时拉取任务”，而是 Spring Cloud 与 Nacos 客户端之间的桥接组件。

### 9.6 建议的源码阅读方法

1. 先看 `AutoConfiguration.imports`；
2. 看自动配置创建了哪些 Bean；
3. 从 `NacosServiceRegistry.register` 跟踪注册；
4. 从 `NacosDiscoveryClient.getInstances` 跟踪发现；
5. 查看 `selectInstances(..., true)` 的健康过滤；
6. 最后查看 `NacosWatch` 和缓存实现。

---

## 10. 配套实验工程

### 10.1 工程位置

在原有第 1 篇工程上新增：

```text
discovery-lab/
├── DiscoveryLabApplication.java
├── controller/DiscoveryLabController.java
├── service/InstanceAdminService.java
├── dto/...
└── application.yml
```

服务端口：`8090`。

### 10.2 配置

```yaml
server:
  port: ${SERVER_PORT:8090}

spring:
  application:
    name: discovery-lab
  cloud:
    nacos:
      discovery:
        server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:8848}
        namespace: ${NACOS_NAMESPACE:}
        group: ${NACOS_GROUP:DEFAULT_GROUP}
        cluster-name: ${NACOS_CLUSTER_NAME:SH}
        register-enabled: true
        ephemeral: true
        naming-load-cache-at-start: true
        metadata:
          zone: shanghai
          version: v1
          owner: tutorial
```

这里的配置故意让 `discovery-lab` 使用 `SH` 集群，而 `user-service` 继续使用默认 `DEFAULT` 集群，便于后续做集群过滤实验。

### 10.3 实验接口

| 接口 | 作用 |
| --- | --- |
| `GET /lab/properties` | 查看 Nacos 关键配置 |
| `GET /lab/server-status` | 查看客户端感知的 Nacos 状态 |
| `GET /lab/services` | 查询当前分组服务列表 |
| `GET /lab/discovery/{service}` | 使用 Spring Cloud `DiscoveryClient` 查询 |
| `GET /lab/registry/{service}` | 使用 Nacos `NamingService` 查询 |
| `POST /lab/manual-instances/{service}` | 手工注册实例 |
| `DELETE /lab/manual-instances/{service}` | 手工注销实例 |

### 10.4 手工注册代码

核心逻辑如下：

```java
@Service
public class InstanceAdminService {

    private final NamingService namingService;
    private final NacosDiscoveryProperties properties;

    public InstanceAdminService(NacosServiceManager serviceManager,
                                NacosDiscoveryProperties properties) {
        this.namingService = serviceManager.getNamingService();
        this.properties = properties;
    }

    public Instance register(String serviceName, String group, String ip, int port,
                             boolean ephemeral, String version) throws NacosException {
        Instance instance = new Instance();
        instance.setServiceName(serviceName);
        instance.setIp(ip);
        instance.setPort(port);
        instance.setClusterName(properties.getClusterName());
        instance.setWeight(1.0D);
        instance.setHealthy(true);
        instance.setEnabled(true);
        instance.setEphemeral(ephemeral);
        instance.setMetadata(Map.of(
                "source", "manual",
                "version", version,
                "group", group
        ));
        namingService.registerInstance(serviceName, group, instance);
        return instance;
    }
}
```

这里故意分别使用：

- Spring Cloud 的 `DiscoveryClient`；
- Nacos 原生的 `NamingService`；
- Nacos 原生 `Instance`。

这样可以观察到框架抽象层和注册中心原生模型之间的差异。

### 10.5 启动实验

```bash
# 启动 Nacos 后，编译工程
mvn clean package -DskipTests

# 启动一个用户服务
java -jar user-service/target/user-service-1.0.0.jar

# 启动发现实验服务
java -jar discovery-lab/target/discovery-lab-1.0.0.jar
```

查询配置：

```bash
curl http://localhost:8090/lab/properties
```

查询服务：

```bash
curl http://localhost:8090/lab/services
curl http://localhost:8090/lab/discovery/user-service
curl http://localhost:8090/lab/registry/user-service
```

实际返回中，`DiscoveryClient` 查询会把 Nacos 字段转换成 metadata：

```json
{
  "serviceId": "user-service",
  "instanceId": "10.10.203.12#8081##DEFAULT_GROUP@@user-service",
  "host": "10.10.203.12",
  "port": 8081,
  "metadata": {
    "nacos.weight": "1.0",
    "nacos.cluster": "DEFAULT",
    "nacos.ephemeral": "true",
    "nacos.healthy": "true"
  }
}
```

### 10.6 临时实例实验

```bash
curl -X POST \
  'http://localhost:8090/lab/manual-instances/manual-ephemeral-service?port=9098&ephemeral=true&version=ephemeral-v1'

curl http://localhost:8090/lab/registry/manual-ephemeral-service
curl http://localhost:8090/lab/discovery/manual-ephemeral-service
```

观察：

- 原始查询能看到 `ephemeral=true`；
- Spring Cloud 发现也能看到健康临时实例；
- 客户端停止后，临时实例会从实例列表消失。

### 10.7 持久化实例实验

```bash
curl -X POST \
  'http://localhost:8090/lab/manual-instances/manual-service?port=9099&ephemeral=false&version=persistent-v1'

curl http://localhost:8090/lab/registry/manual-service
curl http://localhost:8090/lab/discovery/manual-service
```

实际观察到：

- 重启客户端后，持久化实例仍然存在；
- 原样手工注册的持久化实例可能显示 `healthy=false`；
- `DiscoveryClient` 因健康过滤返回空；
- 需要额外健康检查或维护逻辑，不能把“持久化”当成“可用”。

注销：

```bash
curl -X DELETE \
  'http://localhost:8090/lab/manual-instances/manual-service?port=9099&ephemeral=false&clusterName=SH'
```

### 10.8 分组隔离实验

```bash
curl -X POST \
  'http://localhost:8090/lab/manual-instances/grouped-service?port=9097&ephemeral=true&group=LAB_GROUP&version=lab-v1'

# 默认分组：空
curl http://localhost:8090/lab/registry/grouped-service

# LAB_GROUP：有实例
curl 'http://localhost:8090/lab/registry/grouped-service?group=LAB_GROUP'
```

### 10.9 集群过滤实验

```bash
# 用户服务在 DEFAULT 集群
curl 'http://localhost:8090/lab/registry/user-service?clusterName=DEFAULT'

# 用户服务不在 SH 集群
curl 'http://localhost:8090/lab/registry/user-service?clusterName=SH'

# discovery-lab 在 SH 集群
curl 'http://localhost:8090/lab/registry/discovery-lab?clusterName=SH'
```

### 10.10 Nacos 宕机实验

先查询一次：

```bash
curl http://localhost:8090/lab/discovery/user-service
```

停止 Nacos Server，再查询：

```bash
curl http://localhost:8090/lab/server-status
curl http://localhost:8090/lab/discovery/user-service
```

实际结果：

```text
serverStatus = DOWN
DiscoveryClient 仍返回 user-service 的本地缓存实例
NamingService 原生查询也返回缓存实例
```

结论：

- 注册中心故障不一定立即导致服务调用全部失败；
- 客户端缓存是重要的故障缓冲；
- 但缓存数据可能过期，必须配合应用层的超时、重试、熔断和健康检查；
- 不能因为缓存存在就把注册中心当作可选组件。

---

## 11. 生产环境治理

### 11.1 Nacos Server 高可用

生产环境至少应做到：

- 3 或 5 个 Nacos 节点；
- 外部 MySQL 或企业级持久化存储；
- 独立部署控制台与 API 访问入口；
- `client.server-addr` 配置多个节点；
- 开放 `8848`、`9848`、`9849` 等必要端口；
- 监控 CPU、内存、连接数、请求延迟、实例数和订阅数；
- 配置备份、升级和回滚流程。

Nacos 3.x 的控制台端口和客户端端口不同，网络策略不能只放通 `8848`。

### 11.2 实例注册治理

- 服务完成数据库、缓存和消息依赖初始化后再注册；
- 通过 readiness 控制“可以接流量”而不是“进程已经启动”；
- 发布时使用滚动更新，避免所有实例同时下线；
- 下线时先注销、等待流量排空，再关闭进程；
- 配置优雅停机等待时间；
- 避免大量实例同时注册造成注册风暴；
- 对实例数量、注册速率和健康率做告警。

### 11.3 注册风暴

注册风暴通常发生在：

- 大规模滚动发布；
- 批量扩容；
- 网络恢复后所有客户端同时重连；
- 配置刷新导致全部实例重新注册；
- Nacos 集群抖动后客户端集中恢复。

治理方向：

- 分批发布和扩容；
- 客户端重连/重试退避；
- 监控实例变更速率；
- 合理设置心跳和监听参数；
- 对注册中心容量做压测；
- 不要把“所有实例同时重启”当作标准发布流程。

### 11.4 命名空间与权限

- 开发、测试、预发、生产使用独立命名空间；
- 不同租户或业务域按需隔离；
- 开启 Nacos 认证和细粒度权限；
- 控制台不要直接暴露公网；
- 生产凭证通过密钥管理系统注入；
- 不在元数据中保存敏感信息。

### 11.5 负载均衡与元数据

Nacos 只负责提供实例目录，不负责业务路由策略。灰度、同机房优先、权重和版本路由通常由：

- Spring Cloud LoadBalancer 自定义策略；
- Gateway 过滤器；
- 业务标签和元数据；
- Service Mesh 或流量治理平台；

共同完成。

### 11.6 监控指标

建议至少监控：

- 服务实例数量及变化；
- 健康实例比例；
- 注册、注销、订阅失败次数；
- Nacos 客户端连接状态；
- 服务查询耗时；
- 本地缓存年龄；
- 实例心跳超时；
- 调用方连接拒绝和 503 数量；
- Nacos 集群节点存活、CPU、内存、磁盘和数据库状态。

---

## 12. 常见故障排查

### 12.1 服务注册了，但调用方查不到

检查顺序：

1. `spring.application.name` 是否一致；
2. 服务是否真的注册成功；
3. namespace 是否一致；
4. group 是否一致；
5. clusterName 是否需要过滤；
6. 实例是否 `enabled=true`；
7. 实例是否 `healthy=true`；
8. 调用方是否只查询健康实例；
9. 是否命中了本地旧缓存。

### 12.2 实例存在，但 DiscoveryClient 返回空

常见原因：

- 实例处于不健康状态；
- 持久化实例没有健康检查；
- group/namespace 不一致；
- 客户端缓存尚未刷新；
- 客户端版本与服务端不兼容；
- 查询链使用了错误的 Discovery 实现。

### 12.3 服务已经下线，调用方仍然报连接拒绝

这是服务实例变化、客户端缓存和调用方负载均衡缓存共同造成的短暂窗口。处理方式：

- 先注销再停机；
- 等待优雅停机时间；
- 调用方有限重试；
- 仅对幂等请求重试；
- 监控连接拒绝；
- 使用 readiness 避免新流量进入未就绪实例。

### 12.4 Nacos 控制台能看见，应用却访问不到

检查：

- 应用和控制台是否连接同一个 Nacos；
- namespace 是否选错；
- group 是否选错；
- 实例 IP 是否是容器内不可达地址；
- 容器网络和宿主机网络是否连通；
- 9848 gRPC 端口是否开放；
- 应用是否使用了错误的 `server-addr`。

### 12.5 关闭应用时出现 Nacos 客户端异常

本次实验在 Windows 下发现 Nacos Client `3.0.3` 注销后优雅关闭阶段出现 `NotifyCenter INSTANCE is null` 的 NPE 日志。处理原则：

- 先确认服务是否已经成功注销；
- 对比不同 Nacos Client/SCA 补丁版本；
- 回归启动、注销、重启和滚动发布；
- 不要仅因为日志中有异常就判断注册失败；
- 也不要把该异常直接忽略，生产升级时要验证关闭行为。

---

## 13. 动手练习

### 练习 1：改变分组

把 `discovery-lab` 的 `group` 改成 `LAB_GROUP`，重启后观察 `user-service` 是否还能被默认配置的 DiscoveryClient 查到。

### 练习 2：改变集群

把 `discovery-lab` 的 `cluster-name` 改成 `BJ`，查询两个集群并比较结果。

### 练习 3：模拟 Nacos 宕机

先查询 `user-service`，然后停止 Nacos，再查询 `/lab/discovery/user-service`，观察缓存结果和缓存更新时间。

### 练习 4：比较临时实例和持久化实例

分别注册 `ephemeral=true` 和 `ephemeral=false` 实例，重启 `discovery-lab`，记录实例是否保留、是否健康。

### 练习 5：观察本地缓存

找到本机的 Nacos naming cache 文件，记录：

- 缓存目录；
- 服务名；
- 实例列表；
- 心跳参数；
- 最后刷新时间；
- 缓存中的 healthy/enabled/ephemeral 字段。

### 练习 6：设计命名模型

为一个电商系统设计 namespace、group、service、cluster 和 metadata 的命名规范，要求能够支持开发、测试、生产三个环境以及同城双机房。

---

## 14. 本篇结论

需要记住的核心结论：

1. **Nacos 提供的是实例目录，不是业务调用本身。**
2. **服务名、namespace、group、cluster 共同决定一次查询能看到哪些实例。**
3. **Spring Cloud `DiscoveryClient` 默认只选择健康实例，原生 Nacos 查询和框架发现结果可能不同。**
4. **临时实例适合普通无状态微服务，持久化实例必须有额外健康检查。**
5. **Nacos 客户端缓存可以提高故障可用性，但缓存可能过期。**
6. **服务注销、客户端推送和调用方负载均衡缓存之间存在最终一致窗口。**
7. **生产环境要把注册中心高可用、优雅停机、注册风暴和可观测性作为架构的一部分。**

下一篇进入配置中心：

> **《03 配置中心与动态配置》**

将重点讨论：

- Nacos Config 的 DataId、Group、Namespace 设计；
- Spring Cloud Config 与 Nacos Config 的差异；
- 配置加载、监听和动态刷新；
- `@RefreshScope` 与 Bean 生命周期；
- 敏感配置、版本回滚和配置中心故障。

---

## 参考资料

- [Nacos 官方文档](https://nacos.io/docs/latest/)
- [Nacos Docker 快速开始](https://nacos.io/docs/latest/quickstart/quick-start-docker/)
- [Spring Cloud Alibaba 版本说明](https://sca.aliyun.com/docs/2025.x/overview/version-explain/)
- [Spring Cloud Alibaba GitHub](https://github.com/alibaba/spring-cloud-alibaba)
- [Spring Cloud 官方项目](https://spring.io/projects/spring-cloud/)

> **版本提示**：本文结果基于 2026-12-09 的本地实验环境。Nacos Server、Nacos Client、Spring Cloud Alibaba 和 Spring Boot 升级后，心跳默认值、缓存行为、自动配置类和关闭流程都可能变化，必须重新验证。