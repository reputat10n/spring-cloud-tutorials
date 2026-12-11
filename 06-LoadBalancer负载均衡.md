# 第 06 篇：LoadBalancer 负载均衡

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：理解 Spring Cloud LoadBalancer 的实例供应、缓存、健康检查、轮询、随机、加权策略及其与 Feign/Gateway 的协作  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Spring Cloud LoadBalancer 4.3.0、Spring Cloud OpenFeign 4.3.0、Spring Cloud Alibaba 2025.0.0.0、Nacos Server 3.3.0  
> **配套代码**：[code/01-architecture-demo/loadbalancer-lab](code/01-architecture-demo/loadbalancer-lab/)（沿用现有 user-service 实例）  
> **完成日期**：2026-12-09  
> **作者**：zhouzj

---

## 0. 本篇目标

上一篇 OpenFeign 已经展示了：

```text
Feign -> LoadBalancer -> Nacos -> User Service Instance
```

本篇把 LoadBalancer 单独拆开，回答以下问题：

1. 负载均衡器选择的对象是什么？
2. `ServiceInstanceListSupplier` 如何从 Nacos 获取服务实例？
3. 为什么 LoadBalancer 默认看到的实例列表可能不是实时的？
4. 轮询、随机、加权和灰度路由分别适合什么场景？
5. `@LoadBalancerClient` 和 Java 配置如何覆盖默认策略？
6. `spring.cloud.loadbalancer.configurations` 与自定义 LoadBalancer Bean 是什么关系？
7. `CachingServiceInstanceListSupplier` 的缓存 TTL 为什么会造成实例下线窗口？
8. 健康检查配置解决什么问题，又带来什么额外请求？
9. Feign 和 Gateway 如何复用同一套 LoadBalancer 基础设施？
10. 生产环境如何避免负载倾斜、缓存延迟、重试风暴和雪崩？

本篇会启动两个 User Service 实例，通过 Nacos metadata 设置权重，并实测：

- 默认轮询；
- 随机策略；
- 加权随机策略；
- 实例列表缓存；
- 实例下线与重新上线窗口。

---

## 1. LoadBalancer 在架构中的位置

### 1.1 负载均衡的对象

Spring Cloud LoadBalancer 选择的不是服务，而是：

```text
ServiceInstance
```

一个 `ServiceInstance` 至少包含：

- serviceId；
- instanceId；
- host；
- port；
- secure；
- URI；
- metadata。

例如 Nacos 中：

```text
serviceId    = user-service
instanceId   = 10.10.203.12#18081##DEFAULT_GROUP@@user-service
host         = 10.10.203.12
port         = 18081
metadata     = {version=v1, weight=1}
```

### 1.2 客户端负载均衡

Spring Cloud LoadBalancer 主要采用客户端负载均衡：

```text
调用方进程
  |
  |-- 从注册中心获取实例列表
  |-- 自己选择实例
  |-- 直接访问目标 IP:Port
  v
目标服务实例
```

对比服务端负载均衡：

| 模式 | 选择实例的位置 | 典型组件 |
| --- | --- | --- |
| 服务端负载均衡 | 独立代理或硬件 | Nginx、云 LB、F5 |
| 客户端负载均衡 | 调用方进程内 | Spring Cloud LoadBalancer |
| DNS 负载均衡 | DNS 解析层 | DNS、服务网格 DNS |

客户端负载均衡避免多一次代理跳转，但需要每个调用方正确处理实例缓存、健康状态和选择策略。

### 1.3 与 Feign、Gateway 的关系

```text
Feign
  -> FeignBlockingLoadBalancerClient
       -> LoadBalancerClientFactory
            -> ServiceInstanceListSupplier
            -> ReactorLoadBalancer
                 -> RoundRobin / Random / Custom

Gateway
  -> ReactiveLoadBalancerClientFilter
       -> LoadBalancerClientFactory
            -> 同一套 ServiceInstanceListSupplier 与策略
```

Feign 和 Gateway 可以复用同一套 LoadBalancer 抽象，但各自的 Client 适配层不同：

- Feign 是阻塞式 `feign.Client`；
- Gateway 是响应式 `GlobalFilter`。

---

## 2. 核心抽象

### 2.1 ServiceInstanceListSupplier

```java
public interface ServiceInstanceListSupplier
        extends Supplier<Flux<List<ServiceInstance>>> {

    String getServiceId();

    Flux<List<ServiceInstance>> get(Request request);
}
```

它回答：

> 当前这个服务有哪些可用实例？

典型实现链：

```text
DiscoveryClientServiceInstanceListSupplier
  -> CachingServiceInstanceListSupplier
       -> HealthCheckServiceInstanceListSupplier
            -> ZonePreferenceServiceInstanceListSupplier
                 -> WeightedServiceInstanceListSupplier
```

实际组合由配置和依赖决定，不一定严格按上述顺序全部启用。

### 2.2 ReactorLoadBalancer

```java
ReactorLoadBalancer<ServiceInstance>
```

负责：

```text
实例列表 -> 选择一个 ServiceInstance
```

常见实现：

- `RoundRobinLoadBalancer`
- `RandomLoadBalancer`
- 自定义 `ReactorServiceInstanceLoadBalancer`

### 2.3 LoadBalancerClientFactory

`LoadBalancerClientFactory` 是每个服务名对应的命名子上下文工厂。

可以按服务名获取：

```java
ReactiveLoadBalancer<ServiceInstance> loadBalancer =
        loadBalancerClientFactory.getInstance("user-service");

ServiceInstanceListSupplier supplier =
        loadBalancerClientFactory.getInstance(
                "user-service",
                ServiceInstanceListSupplier.class
        );
```

这使不同服务可以拥有不同：

- 实例供应器；
- 负载均衡策略；
- 缓存；
- 健康检查；
- 重试配置。

### 2.4 LoadBalancerClient

`LoadBalancerClient` 更接近执行层：

```text
serviceId -> choose instance -> reconstruct URI -> execute request
```

Feign 使用 `FeignBlockingLoadBalancerClient` 将逻辑服务名 URL 替换为具体实例地址。

---

## 3. 完整选择链路

### 3.1 Feign 调用链

```text
UserClient.echo()
    |
    v
Feign Proxy
    |
    v
SynchronousMethodHandler
    |
    v
FeignBlockingLoadBalancerClient
    |
    v
LoadBalancerClient.choose("user-service")
    |
    v
LoadBalancerClientFactory
    |
    v
ServiceInstanceListSupplier
    |
    v
RoundRobinLoadBalancer.choose()
    |
    v
http://10.10.203.12:18081
```

### 3.2 Gateway 调用链

```text
Request /api/users/1
    |
    v
RoutePredicateHandlerMapping
    |
    v
uri = lb://user-service
    |
    v
ReactiveLoadBalancerClientFilter
    |
    v
LoadBalancerClientFactory
    |
    v
ServiceInstanceListSupplier
    |
    v
RoundRobinLoadBalancer.choose()
    |
    v
http://10.10.203.12:18081/users/1
```

### 3.3 选择不等于调用

LoadBalancer 只负责返回实例，不保证：

- 实例一定健康；
- 请求一定成功；
- 网络一定可达；
- 业务一定可用。

真正的连接、超时和错误处理发生在 HTTP Client 层。因此：

```text
LoadBalancer 选择成功 + HTTP 调用失败
```

是完全可能发生的。

---

## 4. 常见负载均衡策略

### 4.1 轮询

```text
实例 A -> 实例 B -> 实例 C -> 实例 A ...
```

优点：

- 简单；
- 分布可预测；
- 相同配置实例下长期均匀；
- 便于排查。

缺点：

- 不感知实例真实负载；
- 慢实例仍会周期性收到请求；
- 不同规格实例无法按能力分流。

Spring Cloud LoadBalancer 默认使用 `RoundRobinLoadBalancer`。

### 4.2 随机

```text
每次选择都从当前实例列表随机取一个
```

优点：

- 实现简单；
- 无固定顺序；
- 大规模实例下长期近似均匀。

缺点：

- 短时间可能明显倾斜；
- 测试结果不可重复；
- 不利于需要粘性或固定顺序的场景。

### 4.3 加权

根据实例能力分配选择概率：

```text
实例 A：weight = 1
实例 B：weight = 3
```

理想比例：

```text
A 约 25%
B 约 75%
```

适合：

- 不同 CPU/内存规格；
- 新老机器混部；
- 灰度实例；
- 容量差异明显的实例。

Spring Cloud LoadBalancer 提供 `WeightedServiceInstanceListSupplier`，它读取实例 metadata 中的 `weight`。也可以像本文实验一样实现自己的加权选择器。

### 4.4 健康检查

`HealthCheckServiceInstanceListSupplier` 会周期性探测实例：

```text
Discovery 实例列表
  -> 周期健康检查
  -> 仅保留健康实例
```

优点：

- 比单纯依赖注册中心健康状态更贴近实际；
- 可过滤应用已经不可用的实例。

代价：

- 额外探测流量；
- 健康检查本身会占用连接和线程；
- 探测频率过高会增加压力；
- 探测成功不一定代表业务接口成功。

### 4.5 区域优先与提示路由

Spring Cloud LoadBalancer 还提供：

- `ZonePreferenceServiceInstanceListSupplier`
- `HintBasedServiceInstanceListSupplier`
- `SubsetServiceInstanceListSupplier`
- `SameInstancePreferenceServiceInstanceListSupplier`

适合：

- 同可用区优先；
- 灰度标签过滤；
- 会话粘性；
- 特定版本子集。

这些能力需要明确的实例 metadata 和业务标签设计，不能只开配置而缺少治理规则。

---

## 5. 实例缓存

### 5.1 为什么需要缓存

每次请求都访问 Nacos 获取实例列表会产生巨大压力：

```text
每秒 10000 请求 × 每次查询注册中心
```

因此 Spring Cloud LoadBalancer 默认使用：

```text
CachingServiceInstanceListSupplier
```

包装底层 Discovery 供应器。

### 5.2 默认 TTL

当前版本 `LoadBalancerCacheProperties` 默认：

```text
ttl      = 35 秒
capacity = 256
```

这意味着实例下线后，调用方可能在一段时间内继续看到旧实例。

### 5.3 实验缩短缓存

为了观察，本文将 TTL 设置为：

```yaml
spring:
  cloud:
    loadbalancer:
      cache:
        ttl: 3s
```

生产环境应根据：

- 实例变化频率；
- 下线窗口容忍度；
- 注册中心压力；
- 故障恢复速度；

共同决定 TTL，而不是简单复制实验值。

### 5.4 缓存与重试

缓存可能选择刚刚下线的实例：

```text
缓存中仍有实例 B
  -> LoadBalancer 选择 B
  -> 连接失败
  -> 重试选择实例 A
```

因此重试能力需要与缓存和实例下线策略协同设计。

---

## 6. 自定义负载均衡策略

### 6.1 使用 `@LoadBalancerClient`

启动类：

```java
@EnableDiscoveryClient
@LoadBalancerClient(
        name = "user-service",
        configuration = LabLoadBalancerConfiguration.class
)
@SpringBootApplication
public class LoadBalancerLabApplication {
}
```

注意：

- 配置类应只作用于对应服务子上下文；
- 不要把该配置类放到会被主应用组件扫描的位置；
- 不同服务可以指定不同策略。

### 6.2 策略配置

```java
public class LabLoadBalancerConfiguration {

    @Bean
    public ReactorServiceInstanceLoadBalancer labLoadBalancer(
            Environment environment,
            LoadBalancerClientFactory loadBalancerClientFactory) {

        String serviceId = environment.getRequiredProperty(
                LoadBalancerClientFactory.PROPERTY_NAME
        );
        String strategy = environment.getProperty(
                "loadbalancer-lab.strategy",
                "round-robin"
        );
        ObjectProvider<ServiceInstanceListSupplier> supplierProvider =
                loadBalancerClientFactory.getLazyProvider(
                        serviceId,
                        ServiceInstanceListSupplier.class
                );
        return switch (strategy) {
            case "random" -> new RandomLoadBalancer(supplierProvider, serviceId);
            case "weighted" -> new WeightedRandomLoadBalancer(supplierProvider, serviceId);
            default -> new RoundRobinLoadBalancer(supplierProvider, serviceId);
        };
    }
}
```

### 6.3 加权随机实现

```java
private Response<ServiceInstance> chooseInstance(List<ServiceInstance> instances) {
    int totalWeight = instances.stream()
            .mapToInt(this::weight)
            .sum();
    int position = ThreadLocalRandom.current().nextInt(totalWeight);
    int cumulative = 0;
    for (ServiceInstance instance : instances) {
        cumulative += weight(instance);
        if (position < cumulative) {
            return new DefaultResponse(instance);
        }
    }
    return new DefaultResponse(instances.getLast());
}
```

权重来自：

```text
serviceInstance.metadata.weight
```

缺少或非法时回退为 1。

### 6.4 配置切换

默认：

```yaml
loadbalancer-lab:
  strategy: round-robin
```

随机：

```yaml
loadbalancer-lab:
  strategy: random
```

加权：

```yaml
loadbalancer-lab:
  strategy: weighted
```

实验中通过 Spring Profile 切换：

```bash
--spring.profiles.active=random
--spring.profiles.active=weighted
```

### 6.5 `configurations` 与自定义 Bean 的区别

`spring.cloud.loadbalancer.configurations` 可以启用框架内置的实例供应器组合，但它主要影响 `ServiceInstanceListSupplier` 的组装。

自定义 `ReactorServiceInstanceLoadBalancer` Bean 则控制“拿到实例列表后如何选择”。两者解决的不是同一个问题，也需要注意配置覆盖关系：

| 配置 | 作用 |
| --- | --- |
| `configurations` | 组装实例列表供应器 |
| 自定义 LoadBalancer Bean | 决定选择算法 |

---

## 7. 配套实验工程

### 7.1 工程结构

```text
loadbalancer-lab/
  src/main/java/com/example/loadbalancer/
    LoadBalancerLabApplication.java
    config/
      LabLoadBalancerConfiguration.java
    controller/
      LoadBalancerLabController.java
    lb/
      WeightedRandomLoadBalancer.java
  src/main/resources/
    application.yml
    application-random.yml
    application-weighted.yml
```

### 7.2 依赖

```xml
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-starter-loadbalancer</artifactId>
</dependency>
<dependency>
    <groupId>com.alibaba.cloud</groupId>
    <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
</dependency>
```

### 7.3 核心配置

```yaml
spring:
  application:
    name: loadbalancer-lab
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        register-enabled: true
    loadbalancer:
      cache:
        enabled: true
        ttl: 3s

loadbalancer-lab:
  service-id: user-service
  strategy: round-robin
```

### 7.4 实验接口

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| `GET` | `/lb/instances` | 查看当前实例供应器返回的实例 |
| `GET` | `/lb/runtime` | 查看策略、负载均衡器和供应器类型 |
| `GET` | `/lb/choose?count=10` | 连续执行 10 次实例选择 |

---

## 8. 实际实验

### 8.1 启动实例

启动两个 User Service：

```bash
java -jar user-service/target/user-service-1.0.0.jar \
  --server.port=18081 \
  --spring.cloud.nacos.discovery.metadata.weight=1

java -jar user-service/target/user-service-1.0.0.jar \
  --server.port=18083 \
  --spring.cloud.nacos.discovery.metadata.weight=3
```

启动实验模块：

```bash
java -jar loadbalancer-lab/target/loadbalancer-lab-1.0.0.jar \
  --server.port=18094
```

### 8.2 查看实例

```bash
curl http://localhost:18094/lb/instances
```

实测：

```json
{
  "serviceId": "user-service",
  "supplierClass": "org.springframework.cloud.loadbalancer.core.CachingServiceInstanceListSupplier",
  "instances": [
    {
      "port": 18083,
      "weight": "3",
      "metadata": {
        "version": "v1",
        "weight": "3"
      }
    },
    {
      "port": 18081,
      "weight": "1",
      "metadata": {
        "version": "v1",
        "weight": "1"
      }
    }
  ]
}
```

说明：

- 实例来自 Nacos Discovery；
- 当前供应器被缓存层包装；
- metadata 中的权重已经进入 LoadBalancer 视野。

### 8.3 默认轮询

```bash
curl http://localhost:18094/lb/runtime
curl 'http://localhost:18094/lb/choose?count=10'
```

运行时：

```json
{
  "strategy": "round-robin",
  "loadBalancerClass": "org.springframework.cloud.loadbalancer.core.RoundRobinLoadBalancer",
  "supplierClass": "org.springframework.cloud.loadbalancer.core.CachingServiceInstanceListSupplier"
}
```

选择结果：

```text
18081
18083
18081
18083
18081
18083
18081
18083
18081
18083
```

计数：

```json
{
  "18081": 5,
  "18083": 5
}
```

虽然两个实例权重是 1 和 3，但默认轮询不读取权重，因此仍然各 50%。

### 8.4 随机策略

以 random Profile 重启：

```bash
java -jar loadbalancer-lab/target/loadbalancer-lab-1.0.0.jar \
  --server.port=18094 \
  --spring.profiles.active=random
```

连续选择 50 次，本次实测：

```json
{
  "18083": 27,
  "18081": 23
}
```

运行时类：

```text
org.springframework.cloud.loadbalancer.core.RandomLoadBalancer
```

随机策略在一次实验中接近均匀，但短序列可能出现明显偏斜。

### 8.5 加权策略

以 weighted Profile 重启：

```bash
java -jar loadbalancer-lab/target/loadbalancer-lab-1.0.0.jar \
  --server.port=18094 \
  --spring.profiles.active=weighted
```

连续选择 100 次，本次实测：

```json
{
  "18083": 78,
  "18081": 22
}
```

理论比例：

```text
18081：1 / (1 + 3) = 25%
18083：3 / (1 + 3) = 75%
```

实测 `22%/78%` 接近理论分布，差异来自随机波动。

### 8.6 实例下线缓存窗口

实验将缓存 TTL 设置为 `3s`。

停止 `18083` 后查询：

```text
约 0.3s：实例仍为 18083,18081
约 2.4s：实例仍为 18083,18081
约 4.4s：实例只剩 18081
```

这证明：

```text
Nacos 已经感知实例下线
    !=
调用方 LoadBalancer 立即看不到该实例
```

生产环境中，这个窗口还可能与：

- Nacos 客户端订阅延迟；
- Discovery 缓存；
- LoadBalancer 缓存；
- 连接池中的旧连接；

叠加。

### 8.7 实例重新上线

重新启动 `18083` 后：

```text
约 4 秒：实例列表重新出现 18083 和 18081
约 8 秒：列表保持稳定
```

实例恢复也需要经过注册、Discovery 更新和 LoadBalancer 缓存刷新。

### 8.8 没有可用实例

停止所有 User Service 后，`RoundRobinLoadBalancer` 会返回空响应，日志中出现：

```text
No servers available for service: user-service
```

上层 Feign 或 Gateway 通常会转换为连接失败、503 或统一错误响应。需要区分：

- 没有实例；
- 实例存在但连接失败；
- 实例存在但业务报错。

---

## 9. 关键源码与阅读顺序

### 9.1 自动配置

建议阅读：

```text
LoadBalancerAutoConfiguration
LoadBalancerClientConfiguration
LoadBalancerClientConfigurationRegistrar
```

重点观察：

- 默认供应器如何创建；
- 缓存层如何包装供应器；
- `@LoadBalancerClient` 如何注册子上下文；
- 自定义 LoadBalancer Bean 如何覆盖默认策略。

### 9.2 实例供应链

```text
DiscoveryClientServiceInstanceListSupplier
  -> CachingServiceInstanceListSupplier
```

查看：

- 底层 `DiscoveryClient.getInstances`；
- 缓存 key；
- TTL；
- 空列表处理。

### 9.3 轮询算法

`RoundRobinLoadBalancer`：

```text
AtomicInteger position
    |
    v
position.incrementAndGet() % instanceCount
```

需要关注：

- 实例列表顺序；
- 动态实例数变化；
- 原子整数溢出；
- 空实例列表。

### 9.4 Gateway 与 Feign 适配

Gateway：

```text
ReactiveLoadBalancerClientFilter
```

Feign：

```text
FeignBlockingLoadBalancerClient
```

两者最终都会通过 `LoadBalancerClientFactory` 获取对应服务的实例选择器。

---

## 10. 生产环境治理

### 10.1 缓存 TTL

根据业务选择：

- 实例频繁扩缩容：短 TTL；
- 注册中心压力大：适当增加 TTL；
- 故障恢复要求高：短 TTL + 主动健康检查；
- 已经有重试：可允许短暂陈旧列表，但必须限制重试。

### 10.2 健康检查

健康检查要避免：

- 检查接口过重；
- 检查频率过高；
- 只检查 TCP 端口；
- 忽略业务依赖状态；
- 检查失败后仍继续接收流量。

### 10.3 权重治理

权重不应由服务实例自行随意设置。生产中需要：

- 配置审核；
- 权重上限；
- 规格与权重映射；
- 滚动变更；
- 指标验证；
- 快速回滚。

### 10.4 灰度与实例标签

推荐 metadata：

```text
version=v2
zone=sh
tenant=tenant-a
weight=10
canary=true
```

但必须明确：

- 谁来打标签；
- 网关和 Feign 是否传播；
- 不匹配标签时如何回退；
- 标签组合是否会导致无实例。

### 10.5 指标

建议采集：

- 每个 serviceId 的实例数量；
- 每个实例选择次数；
- 实际请求成功率和延迟；
- 缓存命中率；
- 实例上下线事件；
- 空实例次数；
- 健康检查成功率；
- 重试次数和最终失败率。

### 10.6 常见故障模式

```text
缓存陈旧
  -> 请求旧实例
  -> 连接拒绝
  -> 重试放大

健康检查过重
  -> 实例被探测流量压垮

权重配置错误
  -> 小实例过载

标签过滤错误
  -> 所有实例被过滤
  -> No servers available
```

---

## 11. 常见故障排查

### 11.1 实例列表为空

检查：

- Nacos 服务名；
- Namespace、Group、Cluster；
- 实例是否注册；
- DiscoveryClient 是否能查询；
- LoadBalancer 缓存是否仍在旧状态；
- 是否被健康检查或标签过滤。

### 11.2 轮询不均匀

检查：

- 是否真的使用 RoundRobin；
- 请求是否都发往同一个调用方实例；
- 是否有连接保持或粘性策略；
- 是否有实例被健康检查剔除；
- 是否有权重策略生效；
- 是否只观察了很短的请求窗口。

### 11.3 权重没有生效

检查：

- 当前 LoadBalancer 是否读取 weight；
- metadata key 是否为 `weight`；
- 权重值是否为有效整数；
- 是否仍使用默认轮询；
- 是否被 `CachingServiceInstanceListSupplier` 返回旧 metadata。

### 11.4 实例下线后仍被调用

检查：

- LoadBalancer 缓存 TTL；
- Nacos 客户端缓存；
- 连接池中的旧连接；
- 是否有重试把请求发回旧实例；
- 实例是否优雅下线。

### 11.5 所有请求打到同一实例

检查：

- 是否配置了粘性会话；
- `SameInstancePreference` 是否生效；
- 是否有权重极端偏置；
- 是否只有一个健康实例；
- 是否每个请求都创建了新的调用上下文，导致状态未共享。

### 11.6 自定义策略类没有生效

检查：

- `@LoadBalancerClient` 的 serviceId；
- 配置类是否被父上下文扫描；
- 自定义 Bean 是否类型正确；
- 是否同时存在多个 `ReactorServiceInstanceLoadBalancer`；
- 是否被其他配置覆盖。

---

## 12. 动手练习

### 练习 1：改变权重

把两个 User Service 的权重改为 1 和 9，连续选择 200 次并统计比例。

### 练习 2：改变缓存 TTL

把 TTL 从 3s 改为 10s，重复实例下线实验，记录实例消失时间。

### 练习 3：实现平滑加权轮询

当前实验实现的是加权随机。请实现平滑加权轮询，使权重 1:3 的实例尽量均匀错开，而不是短时间内连续命中重实例。

### 练习 4：按版本过滤

为两个 User Service 设置不同 `version`，实现只选择 `version=v2` 的 LoadBalancer，并设计无匹配实例时的回退策略。

### 练习 5：健康检查

在 `ServiceInstanceListSupplier` 链上增加 `HealthCheckServiceInstanceListSupplier`，观察：

- 健康检查请求频率；
- 实例下线感知时间；
- 多实例下的额外请求数；
- 业务接口慢时健康检查是否误判。

### 练习 6：Feign 与 Gateway 对比

分别通过 Feign 和 Gateway 调用两个 User Service 实例，记录：

- 选择顺序；
- 是否共用缓存；
- 实例变化后的收敛时间；
- 错误码和重试行为。

---

## 13. 本篇结论

必须记住：

1. **LoadBalancer 选择的是 ServiceInstance，不是服务名。**
2. **ServiceInstanceListSupplier 负责提供实例，ReactorLoadBalancer 负责选择实例。**
3. **Feign 和 Gateway 共享 LoadBalancer 抽象，但使用不同的 Client/Filter 适配。**
4. **默认轮询不读取 metadata.weight。**
5. **加权策略需要实例元数据、权重审核和指标验证。**
6. **实例列表缓存会造成下线窗口，默认 TTL 在当前版本为 35 秒。**
7. **健康检查和缓存是不同层的能力，不能互相替代。**
8. **LoadBalancer 选择成功不代表 HTTP 调用一定成功。**
9. **生产治理必须同时考虑实例缓存、连接池、重试、健康检查和降级。**

下一篇将进入：

> **《07 Sentinel 与 Resilience4j 流量治理》**

重点讨论：

- 限流、熔断、舱壁和降级；
- Sentinel 规则模型与动态规则；
- Resilience4j 与 Feign/Gateway 集成；
- 超时、重试和熔断的组合边界；
- 生产流量治理与故障演练。

---

## 参考资料

- [Spring Cloud LoadBalancer 官方文档](https://docs.spring.io/spring-cloud-commons/reference/spring-cloud-commons/loadbalancer.html)
- [Spring Cloud OpenFeign 官方文档](https://docs.spring.io/spring-cloud-openfeign/reference/)
- [Spring Cloud Gateway 官方文档](https://docs.spring.io/spring-cloud-gateway/reference/)
- [Spring Cloud Alibaba Nacos Discovery](https://sca.aliyun.com/docs/2025.x/user-guide/nacos/quick-start/)
- [Nacos 官方文档](https://nacos.io/docs/latest/)

> **版本提示**：本文结果基于 2026-12-09 的本地实验环境，使用 Spring Cloud LoadBalancer 4.3.0。升级 Spring Boot、Spring Cloud 或 Spring Cloud Alibaba 后，默认缓存 TTL、供应器组合、策略配置和 Feign/Gateway 适配方式都可能变化，必须重新核对官方兼容矩阵并重跑本文实验。
