# 第 05 篇：OpenFeign 服务调用

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：理解 OpenFeign 动态代理、声明式 HTTP、LoadBalancer、超时、重试、错误解码与请求头传播  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Spring Cloud OpenFeign 4.3.0、OpenFeign 13.6、Spring Cloud Alibaba 2025.0.0.0、Nacos Server 3.3.0  
> **配套代码**：[code/01-architecture-demo/order-service](code/01-architecture-demo/order-service/) 与 [user-service](code/01-architecture-demo/user-service/)（沿用并扩展现有工程）  
> **完成日期**：2026-12-09  
> **作者**：zhouzj

---

## 0. 本篇目标

Gateway 解决了系统外部如何进入微服务，本篇开始处理系统内部的同步服务调用：

> **一个 Java 接口为什么可以像调用本地方法一样调用远程 HTTP 服务？**

学完本篇应该能够回答：

1. OpenFeign 与 RestTemplate、WebClient、Gateway 的职责边界是什么？
2. `@EnableFeignClients` 和 `@FeignClient` 启动时到底创建了什么？
3. 为什么注入的 Feign 接口对象是 JDK 动态代理，而不是普通实现类？
4. Feign 方法上的 Spring MVC 注解如何变成 HTTP 请求？
5. `name = "user-service"` 如何经过 Nacos 和 LoadBalancer 变成具体实例地址？
6. Feign 的 Encoder、Decoder、Contract、RequestInterceptor 分别在什么时候执行？
7. 连接超时和读取超时有什么区别？
8. 为什么默认不应该盲目重试？如何只重试安全错误？
9. ErrorDecoder 如何把下游错误转换成调用方可以处理的异常？
10. 请求头、租户信息和链路 ID 如何跨服务传播？
11. 生产环境如何治理超时、重试风暴、日志脱敏和线程耗尽？

本篇不是只写一个 `@FeignClient` 注解，而是完整分析一次 Feign 调用从接口方法到 HTTP 响应解码的运行链路，并通过实验验证请求头传播、错误解码、有界重试、超时和双实例负载均衡。

---

## 1. OpenFeign 的定位

### 1.1 Feign 解决什么问题

没有 OpenFeign 时，服务间调用通常需要手写：

```java
String url = "http://user-service/users/" + id;
ResponseEntity<UserResponse> response = restTemplate.getForEntity(url, UserResponse.class);
```

业务代码会混入：

- URL 拼接；
- HTTP 方法；
- 参数编码；
- Header 设置；
- JSON 序列化与反序列化；
- 异常转换；
- 超时；
- 服务发现和负载均衡细节。

OpenFeign 把这些工作收敛到声明式接口：

```java
@FeignClient(name = "user-service")
public interface UserClient {

    @GetMapping("/users/{id}")
    UserResponse getUser(@PathVariable("id") Long id);
}
```

业务层只看到接口方法，HTTP 细节由 Feign 代理生成。

### 1.2 与其他组件的边界

| 组件 | 主要职责 | 典型位置 |
| --- | --- | --- |
| Spring Cloud Gateway | 外部请求路由、鉴权、限流 | 南北向入口 |
| OpenFeign | 声明式同步 HTTP 客户端 | 服务间同步调用 |
| RestTemplate | 阻塞式通用 HTTP 客户端 | 过渡方案、简单调用 |
| WebClient | 响应式非阻塞 HTTP 客户端 | WebFlux、高并发 I/O |
| LoadBalancer | 在多个实例间选择目标 | Feign/Gateway 下层能力 |
| Nacos Discovery | 提供服务实例列表 | 注册中心 |

OpenFeign 不负责业务聚合，不替代消息队列，也不自动保证分布式事务。

### 1.3 同步调用的固有风险

Feign 的常见调用模型是同步阻塞：

```text
订单服务线程
   -> 等待 Feign HTTP 请求
   -> 等待用户服务响应
   -> 继续执行业务
```

调用延迟会占用调用方线程。下游变慢时，上游线程池可能被逐步耗尽，形成级联故障。因此 Feign 生产治理至少包括：

- 连接超时；
- 读取超时；
- 有界重试；
- 熔断和舱壁；
- 线程池隔离；
- 错误分类；
- 指标和链路追踪。

---

## 2. 启动阶段：从接口到 Bean

### 2.1 开启 Feign

```java
@EnableFeignClients
@EnableDiscoveryClient
@SpringBootApplication
public class OrderServiceApplication {
}
```

`@EnableFeignClients` 会导入 Feign 客户端注册器，扫描带有 `@FeignClient` 的接口。

### 2.2 注册过程

简化后的流程：

```text
@EnableFeignClients
    |
    v
FeignClientsRegistrar
    |
    |-- 扫描 @FeignClient 接口
    |-- 注册 FeignClientSpecification 配置
    |-- 注册 FeignClientFactoryBean
    v
Spring BeanFactory
    |
    |-- 注入 UserClient 时调用 FactoryBean.getObject()
    v
JDK Proxy
```

关键类：

- `FeignClientsRegistrar`
- `FeignClientFactoryBean`
- `FeignClientFactory`
- `ReflectiveFeign`

`UserClient` 没有实现类，Spring 最终注入的是 Feign 创建的代理对象。

本次实验实际返回：

```text
jdk.proxy2.$Proxy91
```

### 2.3 FactoryBean 做了什么

`FeignClientFactoryBean` 负责：

1. 读取 `@FeignClient` 的 `name`、`url`、`path`、`contextId`；
2. 组合全局配置和当前客户端配置；
3. 创建 `Feign.Builder`；
4. 配置 Encoder、Decoder、Contract、Retryer、Logger、ErrorDecoder；
5. 对服务名调用设置 LoadBalancer Target；
6. 调用 `Feign.newInstance()` 创建动态代理。

### 2.4 为什么要使用 `contextId`

```java
@FeignClient(name = "user-service", contextId = "userClient")
```

当多个 Feign 接口调用同一个服务、但需要不同超时或拦截器时，必须使用不同的 `contextId` 隔离子上下文。

否则容易出现：

- 同名客户端配置冲突；
- 一个客户端的 Decoder 影响另一个；
- 配置覆盖顺序不清晰；
- Bean 名称冲突。

---

## 3. 接口如何变成 HTTP 请求

### 3.1 声明式接口

本实验中的客户端：

```java
@FeignClient(
        name = "user-service",
        contextId = "userClient",
        configuration = FeignLabConfiguration.class
)
public interface UserClient {

    @GetMapping("/users/{id}")
    UserResponse getUser(@PathVariable("id") Long id);

    @GetMapping("/lab/feign/echo")
    FeignEchoResponse echo();

    @GetMapping("/lab/feign/delay")
    FeignEchoResponse delay(@RequestParam("millis") long millis);
}
```

Spring Cloud OpenFeign 默认使用 Spring MVC Contract，因此可以识别：

- `@GetMapping`
- `@PostMapping`
- `@PathVariable`
- `@RequestParam`
- `@RequestHeader`
- `@RequestBody`
- `@SpringQueryMap`

这些注解在 Feign 中表达“如何构造 HTTP 请求”，而不是“如何暴露 Controller”。

### 3.2 返回值与解码

```java
FeignEchoResponse echo();
```

响应到达后：

1. `Decoder` 读取 HTTP Body；
2. 根据目标返回类型选择 Jackson 解码；
3. 将 JSON 转为 `FeignEchoResponse`；
4. 把对象返回给业务代码。

如果返回类型与 JSON 结构不一致，可能出现：

- 字段为 `null`；
- 反序列化异常；
- `DecodeException`；
- 下游返回错误页面却被当作业务对象解析。

### 3.3 请求体

```java
@PostMapping("/orders")
OrderResponse create(@RequestBody CreateOrderRequest request);
```

请求体经过 Encoder 序列化为 JSON。需要注意：

- GET 请求通常不应带请求体；
- 下游必须使用匹配的 `Content-Type`；
- 大对象会增加序列化和网络成本；
- 敏感字段不能写入日志。

### 3.4 不要直接把 Controller 当客户端接口

虽然 Spring 注解看起来相似，但不建议把一个 Controller 类或包含类级 `@RequestMapping` 的接口直接当作 Feign 接口复用。

原因包括：

- Controller 有服务端语义；
- 类级路径和服务端参数绑定可能不一致；
- Controller 演进会意外破坏客户端；
- 服务端校验注解与客户端契约混杂；
- 两个服务共享接口类会导致强编译耦合。

推荐单独维护客户端契约，并在需要时通过契约测试保证双方一致。

---

## 4. 运行阶段：一次 Feign 调用的完整链路

### 4.1 动态代理入口

```text
Business Code
    |
    | userClient.echo()
    v
JDK Proxy
    |
    v
ReflectiveFeign.FeignInvocationHandler
    |
    v
SynchronousMethodHandler
```

### 4.2 请求构造与执行

```text
SynchronousMethodHandler
    |
    |-- MethodMetadata：方法上的 HTTP 映射
    |-- Contract：解析注解
    |-- Encoder：编码请求体
    |-- RequestInterceptor：追加 Header
    |-- RequestTemplate：生成 URL、Method、Body
    v
Client
    |
    |-- FeignBlockingLoadBalancerClient
    |-- 选择 user-service 实例
    v
Nacos Discovery
    |
    v
HTTP Transport
    |
    v
user-service
    |
    v
Decoder
    |
    v
Business Object
```

### 4.3 Feign 关键组件

| 组件 | 作用 |
| --- | --- |
| `Contract` | 解析接口方法上的注解 |
| `Encoder` | 把 Java 对象编码为请求体 |
| `Decoder` | 把响应体解码为 Java 对象 |
| `RequestInterceptor` | 统一追加请求头 |
| `Retryer` | 决定是否再次执行请求 |
| `ErrorDecoder` | 把非成功响应转换为异常 |
| `Logger` | 记录请求、响应和耗时 |
| `Client` | 真正执行 HTTP 请求 |

### 4.4 为什么代理没有调用本地方法

接口方法没有实现代码。代理根据方法元数据构造 HTTP 请求，再通过 Client 执行，最后使用 Decoder 返回结果。

可以用实验接口观察：

```bash
curl http://localhost:8082/feign-lab/echo
```

返回：

```json
{
  "consumerProxyClass": "jdk.proxy2.$Proxy91",
  "downstream": {
    "traceId": "...",
    "tenantId": "tenant-a",
    "feignLab": "order-service",
    "path": "/lab/feign/echo",
    "instancePort": 18081
  }
}
```

---

## 5. 服务发现与 LoadBalancer

### 5.1 服务名目标

```java
@FeignClient(name = "user-service")
```

默认目标不是固定 URL，而是逻辑服务名。

执行时：

```text
name = user-service
    |
    v
Spring Cloud LoadBalancer
    |
    v
Nacos DiscoveryClient
    |
    v
ServiceInstance(host, port)
    |
    v
http://192.168.x.x:8081
```

### 5.2 Feign LoadBalancer Client

关键类：

- `FeignBlockingLoadBalancerClient`
- `RetryableFeignBlockingLoadBalancerClient`

前者负责把 `http://user-service/...` 解析为具体实例，后者在配置了 LoadBalancer Retry 能力时参与重试。

### 5.3 双实例实验

本次启动两个 User Service：

```bash
java -jar user-service/target/user-service-1.0.0.jar \
  --server.port=18081

java -jar user-service/target/user-service-1.0.0.jar \
  --server.port=18083
```

连续调用：

```bash
for i in {1..8}; do
  curl -s http://localhost:18082/feign-lab/echo
done
```

本次实测实例端口：

```text
1 -> 18081
2 -> 18083
3 -> 18081
4 -> 18083
5 -> 18081
6 -> 18083
7 -> 18081
8 -> 18083
```

说明 Feign 调用的目标选择由 LoadBalancer 完成，并且静态实例列表上默认采用轮询。

### 5.4 指定 URL 的场景

```java
@FeignClient(name = "user-service", url = "${user-service.url}")
```

指定 `url` 后会绕过服务发现，仍可能使用部分 Feign 能力，但不再通过服务名选择实例。适合：

- 对接第三方 HTTP 服务；
- 迁移期临时直连；
- 测试环境固定地址。

正式微服务内部调用通常优先使用服务名，不要硬编码实例 IP。

---
## 6. Feign 配置的两层来源

### 6.1 配置属性

`application.yml`：

```yaml
spring:
  cloud:
    openfeign:
      client:
        config:
          default:
            connect-timeout: 1000
            read-timeout: 800
            logger-level: full

logging:
  level:
    com.example.order.client.UserClient: DEBUG
```

`default` 对所有 Feign 客户端生效，也可以按服务名或 `contextId` 覆盖：

```yaml
spring:
  cloud:
    openfeign:
      client:
        config:
          user-service:
            connect-timeout: 1000
            read-timeout: 800
            logger-level: basic
```

### 6.2 Java 配置

```java
public class FeignLabConfiguration {

    @Bean
    public RequestInterceptor feignHeaderInterceptor() {
        return template -> template.header("X-Feign-Lab", "order-service");
    }

    @Bean
    public ErrorDecoder feignErrorDecoder() {
        return (methodKey, response) -> {
            // 将下游响应转换为调用方异常
        };
    }

    @Bean
    public Retryer feignRetryer() {
        return new Retryer.Default(100, 300, 3);
    }
}
```

通过接口绑定：

```java
@FeignClient(
        name = "user-service",
        contextId = "userClient",
        configuration = FeignLabConfiguration.class
)
```

注意：`FeignLabConfiguration` 故意没有加 `@Configuration`。它由 Feign 子上下文按需加载，避免被主应用组件扫描后影响所有客户端。

### 6.3 配置优先级

同一客户端可能同时受到：

- 全局 Feign 默认值；
- `spring.cloud.openfeign.client.config.default`；
- 服务名配置；
- `@FeignClient.configuration` 中的 Bean；
- 自定义 `FeignBuilderCustomizer`；
- 方法参数中的 `Request.Options`。

排查时应先确定最终生效的 Bean 和配置，而不是只看某一个 YAML 片段。

---

## 7. 超时、重试与错误解码

### 7.1 连接超时与读取超时

```text
Client
  |
  |-- connect-timeout
  |     建立 TCP 连接的最长时间
  |
  |-- read-timeout
        连接建立后等待响应数据的最长时间
```

两者含义不同：

- 连接超时通常表示网络不可达、实例端口错误、连接池耗尽；
- 读取超时通常表示下游正在处理但响应过慢。

本次实验配置：

```text
connect-timeout = 1000ms
read-timeout    = 800ms
```

下游伪造延迟：

```text
GET /lab/feign/delay?millis=1200
```

读取等待超过 800ms，因此触发读超时。

### 7.2 Feign 默认 Retryer

OpenFeign 默认 `Retryer.NEVER_RETRY`，不会自动重试任意失败请求。Spring Cloud LoadBalancer 还可能提供实例级重试能力，但两者不是同一个层次：

| 重试层 | 说明 |
| --- | --- |
| Feign `Retryer` | 对同一次 Feign 调用再次执行 |
| LoadBalancer Retry | 换实例或重新选择实例 |
| Gateway Retry | 网关入口层重试 |
| 业务重试 | 业务代码根据幂等语义决定 |

多层同时重试会造成乘法放大。例如 3 层各重试 3 次，下游可能收到接近 27 次请求。

### 7.3 实验中的有界重试

实验配置：

```java
@Bean
public Retryer feignRetryer() {
    return new Retryer.Default(100, 300, 3);
}
```

含义：

- 首次调用后最多再决定是否重试；
- 初始退避 100ms；
- 最大退避 300ms；
- 最多尝试 3 次。

并非所有错误都应该重试。实验中的 ErrorDecoder 只把 HTTP `503` 转为 `RetryableException`：

```java
if (response.status() == 503) {
    return new RetryableException(
            response.status(),
            message,
            response.request().httpMethod(),
            (Long) null,
            response.request()
    );
}
```

HTTP `500` 返回普通业务异常，不触发 Feign Retryer。

### 7.4 错误解码

默认 Feign 会把非 2xx 响应转为 `FeignException`。生产中通常需要：

- 保留下游状态码；
- 保留业务错误码；
- 脱敏响应体；
- 区分可重试和不可重试；
- 转换成调用方统一异常模型。

本实验的简化实现：

```java
return (methodKey, response) -> {
    String body = readBody(response);
    String message = "下游服务返回 " + response.status() + ": " + body;
    if (response.status() == 503) {
        return new RetryableException(...);
    }
    return new RemoteServiceException(response.status(), message, body);
};
```

调用方：

```java
@ExceptionHandler(RemoteServiceException.class)
public ResponseEntity<Map<String, Object>> handleRemoteError(
        RemoteServiceException exception) {
    return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
            .body(Map.of(
                    "error", "下游服务返回业务错误",
                    "remoteStatus", exception.getRemoteStatus(),
                    "downstreamBody", exception.getResponseBody()
            ));
}
```

### 7.5 重试安全原则

适合重试：

- 幂等 GET；
- 幂等 PUT；
- 明确可重试的基础设施错误；
- 读取超时且业务允许重复读取。

不应盲目重试：

- 创建订单 POST；
- 扣减库存；
- 支付；
- 短信发送；
- 任何没有幂等键的非幂等操作。

生产重试应同时具备：

- 最大次数；
- 退避；
- 抖动；
- 超时预算；
- 幂等键；
- 熔断；
- 指标和告警。

---

## 8. 请求头、认证与上下文传播

### 8.1 为什么不能依赖 ThreadLocal

Feign 通常运行在调用方线程中，但以下场景会切换线程：

- Reactor；
- `@Async`；
- CompletableFuture；
- 线程池；
- 异步 Feign Client；
- 消息消费线程。

因此生产代码应显式传播：

- Trace ID；
- Tenant ID；
- Authorization；
- Locale；
- 灰度标签；
- 调用来源。

### 8.2 RequestInterceptor

本实验：

```java
@Bean
public RequestInterceptor feignHeaderInterceptor() {
    return template -> {
        String traceId = currentHeader("X-Trace-Id");
        String tenantId = currentHeader("X-Tenant-Id");
        template.header(
                "X-Trace-Id",
                traceId == null ? UUID.randomUUID().toString() : traceId
        );
        if (tenantId != null) {
            template.header("X-Tenant-Id", tenantId);
        }
        template.header("X-Feign-Lab", "order-service");
    };
}
```

注意事项：

- 不要传播所有 Header；
- 不要记录 Authorization、Cookie、密码；
- 下游未认证时不要伪造可信身份头；
- Header 名和大小写要与下游契约一致；
- 内部身份头必须由可信网关生成并校验。

### 8.3 实验验证

调用：

```bash
curl http://localhost:18082/feign-lab/echo \
  -H 'X-Trace-Id: trace-05-001' \
  -H 'X-Tenant-Id: tenant-a'
```

返回：

```json
{
  "consumerProxyClass": "jdk.proxy2.$Proxy91",
  "downstream": {
    "traceId": "trace-05-001",
    "tenantId": "tenant-a",
    "feignLab": "order-service",
    "path": "/lab/feign/echo",
    "instancePort": 18081
  }
}
```

证明 RequestInterceptor 已把调用方上下文传播到下游。

---

## 9. 配套实验工程

### 9.1 模块职责

```text
user-service
  /lab/feign/echo    回显 Header、路径和实例端口
  /lab/feign/delay   模拟慢响应
  /lab/feign/fail    模拟 4xx/5xx
  /lab/feign/retry   模拟 503 后恢复

order-service
  /feign-lab/echo    Feign 代理和 Header 传播
  /feign-lab/delay   读取超时实验
  /feign-lab/fail    ErrorDecoder 实验
  /feign-lab/retry   有界重试实验
```

### 9.2 依赖

`order-service/pom.xml`：

```xml
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-starter-openfeign</artifactId>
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

### 9.3 启动类

```java
@EnableFeignClients
@EnableDiscoveryClient
@SpringBootApplication
public class OrderServiceApplication {
}
```

### 9.4 客户端契约

```java
@FeignClient(
        name = "user-service",
        contextId = "userClient",
        configuration = FeignLabConfiguration.class
)
public interface UserClient {

    @GetMapping("/users/{id}")
    UserResponse getUser(@PathVariable("id") Long id);

    @GetMapping("/lab/feign/echo")
    FeignEchoResponse echo();

    @GetMapping("/lab/feign/delay")
    FeignEchoResponse delay(@RequestParam("millis") long millis);

    @GetMapping("/lab/feign/fail")
    Map<String, Object> fail(@RequestParam("status") int status);

    @GetMapping("/lab/feign/retry")
    FeignRetryResponse retry(
            @RequestParam("key") String key,
            @RequestParam("failures") int failures
    );
}
```

### 9.5 Feign 配置

```java
public class FeignLabConfiguration {

    @Bean
    public RequestInterceptor feignHeaderInterceptor() {
        // 复制 Trace ID、Tenant ID
    }

    @Bean
    public ErrorDecoder feignErrorDecoder() {
        // 503 -> RetryableException
        // 其他错误 -> RemoteServiceException
    }

    @Bean
    public Retryer feignRetryer() {
        return new Retryer.Default(100, 300, 3);
    }
}
```

### 9.6 下游模拟接口

```java
@GetMapping("/retry")
public ResponseEntity<RetryResponse> retry(
        @RequestParam String key,
        @RequestParam(defaultValue = "2") int failures) {
    int attempt = retryCounters
            .computeIfAbsent(key, ignored -> new AtomicInteger())
            .incrementAndGet();
    boolean success = attempt > failures;
    RetryResponse response =
            new RetryResponse(key, attempt, failures, serverPort, success);
    return success
            ? ResponseEntity.ok(response)
            : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(response);
}
```

同一个 `key` 的请求会按实例计数，从而验证重试是否真的到达了下游。

### 9.7 日志配置

```yaml
spring:
  cloud:
    openfeign:
      client:
        config:
          default:
            logger-level: full

logging:
  level:
    com.example.order.client.UserClient: DEBUG
```

`Logger.Level` 与日志框架级别是两个维度：

- `Logger.Level` 决定 Feign 记录到什么粒度；
- `logging.level` 决定该 Logger 是否真正输出。

生产不建议长期使用 `FULL`，因为可能记录 Header、Body 和敏感数据。

### 9.8 启动步骤

```bash
mvn clean package -DskipTests
java -jar user-service/target/user-service-1.0.0.jar
java -jar order-service/target/order-service-1.0.0.jar
```

本次实验使用端口：

```text
user-service :18081
order-service:18082
```

---

## 10. 实际实验与结果

### 10.1 基础调用

```bash
curl http://localhost:18082/orders/1001
```

实测响应：

```json
{
  "orderId": 1001,
  "user": {
    "id": 1,
    "name": "张三",
    "instancePort": 18081
  }
}
```

说明：

- `@FeignClient` 代理创建成功；
- LoadBalancer 找到 User Service；
- Nacos 服务发现链路正常；
- 返回值通过 Decoder 转换成 `UserResponse`。

### 10.2 请求头传播

```bash
curl http://localhost:18082/feign-lab/echo \
  -H 'X-Trace-Id: trace-05-001' \
  -H 'X-Tenant-Id: tenant-a'
```

实测返回：

```text
consumerProxyClass = jdk.proxy2.$Proxy91
traceId            = trace-05-001
tenantId           = tenant-a
feignLab           = order-service
path               = /lab/feign/echo
instancePort       = 18081
```

### 10.3 ErrorDecoder：500 不重试

```bash
curl http://localhost:18082/feign-lab/fail?status=500
```

实测结果：

```text
HTTP 502
```

响应：

```json
{
  "error": "下游服务返回业务错误",
  "remoteStatus": 500,
  "downstreamBody": "{\"message\":\"模拟下游失败\",\"instancePort\":18081,\"status\":500}"
}
```

`500` 没有被转换成 `RetryableException`，因此不会触发 Feign Retryer。

### 10.4 Retryer：503 自动恢复

```bash
curl \
  'http://localhost:18082/feign-lab/retry?key=retry-demo&failures=2'
```

实测响应：

```json
{
  "experimentKey": "retry-6e953fc6-30c1-4255-b922-4656e247e3a9",
  "downstream": {
    "key": "retry-6e953fc6-30c1-4255-b922-4656e247e3a9",
    "attempt": 3,
    "configuredFailures": 2,
    "instancePort": 18081,
    "success": true
  }
}
```

日志中同一请求出现 3 次：

```text
[UserClient#retry] ---> GET http://user-service/lab/feign/retry?...
[UserClient#retry] ---> GET http://user-service/lab/feign/retry?...
[UserClient#retry] ---> GET http://user-service/lab/feign/retry?...
```

第 1、2 次下游返回 `503`，第 3 次成功。

### 10.5 重试耗尽

```bash
curl \
  'http://localhost:18082/feign-lab/retry?key=retry-exhaust&failures=5'
```

返回：

```text
HTTP 502
```

服务端最终响应：

```json
{
  "error": "下游服务在重试后仍不可用",
  "feignStatus": 503,
  "message": "下游服务返回 503: {...\"attempt\":3...\"success\":false}"
}
```

最大尝试次数为 3，而不是无限重试。

### 10.6 读取超时被重试放大

```bash
curl http://localhost:18082/feign-lab/delay?millis=1200
```

配置的读取超时是 `800ms`，实测结果：

```text
HTTP 504
总耗时约 2912ms
feignStatus = -1
message = Read timed out executing GET http://user-service/lab/feign/delay?millis=1200
```

日志显示：

```text
GET ... (809ms) -> SocketTimeoutException
RETRYING
GET ... (804ms) -> SocketTimeoutException
RETRYING
GET ... (811ms) -> SocketTimeoutException
```

这说明一次业务请求实际触发了 3 次下游调用，总耗时接近：

```text
3 × 800ms + 两次退避
```

这是 Feign 重试最容易被忽略的生产风险：**超时设置的是单次请求，但重试会放大总延迟。**

### 10.7 双实例负载均衡

两个 User Service 实例：

```text
18081 / 18083
```

连续 8 次调用 `/feign-lab/echo`：

```text
18081
18083
18081
18083
18081
18083
18081
18083
```

说明 Feign Client 调用的是逻辑服务名，实例选择发生在 LoadBalancer 层。

---
## 11. 关键源码与阅读顺序

### 11.1 启动注册链

建议从以下类开始：

```text
FeignClientsRegistrar
  -> FeignClientFactoryBean
  -> FeignClientFactory
  -> FeignAutoConfiguration
```

阅读重点：

- `@EnableFeignClients` 如何导入注册器；
- `@FeignClient` 如何生成 BeanDefinition；
- `contextId` 如何隔离命名上下文；
- 全局配置、客户端配置和 Java 配置如何合并；
- 没有 `url` 时如何进入 LoadBalancer 分支。

### 11.2 动态代理链

OpenFeign 核心：

```text
Feign.Builder
  -> ReflectiveFeign
  -> ReflectiveFeign.newInstance()
  -> JDK Proxy
  -> FeignInvocationHandler
  -> SynchronousMethodHandler
```

`SynchronousMethodHandler` 是同步调用的核心，重点看：

```text
invoke()
executeAndDecode()
targetRequest()
```

它负责：

- 构造 RequestTemplate；
- 执行 RequestInterceptor；
- 调用 Client；
- 根据响应状态执行 ErrorDecoder；
- 调用 Decoder；
- 处理 Retryer。

### 11.3 LoadBalancer 链

```text
FeignBlockingLoadBalancerClient
  -> LoadBalancerClient.choose(serviceId)
  -> NacosServiceInstance
  -> buildRequest(request, chosenUrl)
  -> delegate.execute(...)
```

这里体现了两层职责：

- Feign 管声明式 HTTP；
- LoadBalancer 管实例选择。

### 11.4 调试建议

可以在以下位置打断点：

- `FeignClientFactoryBean.getObject`
- `ReflectiveFeign.newInstance`
- `SynchronousMethodHandler.executeAndDecode`
- `RequestInterceptor.apply`
- `ErrorDecoder.decode`
- `FeignBlockingLoadBalancerClient.execute`

同时打开 Feign DEBUG 日志，观察：

- 实际请求 URL；
- 是否发生 RETRYING；
- 连接与读取耗时；
- 下游状态码；
- Decoder 返回类型。

---

## 12. 生产环境治理

### 12.1 超时预算

不要给所有接口设置相同超时。应按业务链路设计：

```text
订单接口总 SLA 1000ms
  - 订单数据库 100ms
  - 用户服务预算 200ms
  - 库存服务预算 300ms
  - 支付服务预算 200ms
  - 余量 200ms
```

Feign 超时应该小于上游剩余预算，并与重试次数一起计算：

```text
最坏总耗时 = 单次超时 × 最大尝试次数 + 退避时间
```

### 12.2 重试治理

- 默认关闭不必要的重试；
- GET 可以重试，写操作必须有幂等键；
- 重试只针对明确可恢复的错误；
- 使用指数退避和抖动；
- 总超时必须包含所有尝试；
- 监控重试次数、重试成功率和重试后失败率；
- 避免 Feign、LoadBalancer、Gateway 三层同时无限放大。

### 12.3 熔断与隔离

仅靠超时和重试不能防止故障扩散。生产环境还应考虑：

- Resilience4j CircuitBreaker；
- Bulkhead 舱壁隔离；
- 线程池隔离；
- 降级返回；
- 限流；
- 下游健康状态。

下一篇之后再进入 Sentinel/Resilience4j 的完整流量治理。

### 12.4 请求头安全

- 只传播白名单 Header；
- Trace ID 可以生成和透传；
- Authorization 交给统一认证机制；
- 不允许客户端直接伪造内部身份头；
- 日志中禁止输出 Cookie、Token、密码和敏感业务字段；
- `Logger.Level.FULL` 只能临时排障使用。

### 12.5 服务契约治理

推荐：

- Feign 接口单独维护；
- 使用 OpenAPI/契约测试；
- 增加请求和响应兼容性测试；
- 下游 API 变更必须纳入发布流程；
- 避免把 Controller 实现类作为共享依赖。

### 12.6 线程模型

Spring MVC 下 Feign 通常是阻塞调用。需要关注：

- Tomcat 工作线程数量；
- 下游平均和 P99 延迟；
- Feign 连接池；
- 重试占用时间；
- 超时后的线程释放；
- 大量短请求的连接复用。

如果调用链以高并发 I/O 为主，应评估 WebClient 等非阻塞方案。

---

## 13. 常见故障排查

### 13.1 找不到 `@FeignClient` Bean

检查：

- 启动类是否有 `@EnableFeignClients`；
- 扫描包是否覆盖 Feign 接口；
- 接口是否误加 `final` 或不可代理结构；
- `contextId` 是否重复；
- 是否存在多个同名客户端。

### 13.2 服务名无法解析

检查：

- `name` 与 Nacos 服务名是否一致；
- Nacos Namespace、Group、Cluster 是否一致；
- `spring-cloud-starter-loadbalancer` 是否存在；
- User Service 是否成功注册；
- 是否误把实例 IP 填到服务名；
- 本地网络是否能访问实例地址。

### 13.3 Feign 调用超时

检查：

- connect-timeout 与 read-timeout；
- 下游实际 P99；
- 是否发生重试；
- 总超时是否被放大；
- 连接池和线程池；
- DNS 和网络质量。

### 13.4 返回 502 而不是原始下游状态

如果调用方统一使用网关式错误映射，Feign 的下游 `500` 可能被转换成上游 `502`。这是调用方语义，不是 Feign 自动修改了下游状态。

必须检查：

- ErrorDecoder 的转换；
- Controller 的 `@ExceptionHandler`；
- 是否保留 `remoteStatus`；
- 是否把下游业务错误和基础设施错误区分开。

### 13.5 重试没有发生

检查：

- Retryer 是否配置；
- ErrorDecoder 是否返回 `RetryableException`；
- 下游状态是否真的属于可重试错误；
- 是否被 LoadBalancer 或其他层提前捕获；
- Feign 日志是否出现 `RETRYING`。

### 13.6 请求头没有传到下游

检查：

- 是否定义了 RequestInterceptor；
- 是否使用了异步线程导致 RequestContext 丢失；
- Header 是否被安全 Filter 删除；
- 下游是否使用正确名称读取；
- 是否把敏感 Header 传播到了不该访问的系统。

### 13.7 Feign 返回字段全为 null

检查：

- Content-Type；
- JSON 字段命名；
- Jackson 命名策略；
- DTO 字段类型；
- 下游错误响应是否被错误 Decoder 当作成功对象；
- 泛型返回类型是否被擦除。

### 13.8 重试导致重复写入

检查：

- POST/PUT 是否幂等；
- 是否有幂等键；
- Feign Retryer 是否被误配置；
- LoadBalancer Retry 是否开启；
- 业务方是否还额外重试；
- 数据库唯一约束和去重机制是否完善。

---

## 14. 动手练习

### 练习 1：观察代理对象

新增一个 Feign 客户端，在接口调用前输出：

```text
userClient.getClass().getName()
```

解释为什么不是 `UserClientImpl`。

### 练习 2：修改超时

把 `read-timeout` 改为 `1500ms`，再次调用：

```text
/lab/feign/delay?millis=1200
```

观察是否成功，并记录总耗时。

### 练习 3：调整重试次数

把 Retryer 最大尝试次数从 3 改为 1，验证 503 实验是否只会到达第 1 次。

### 练习 4：实现幂等重试

为创建订单接口设计：

- `Idempotency-Key`；
- 下游去重表；
- 重试时使用相同幂等键；
- 重试成功和重复请求的返回规范。

### 练习 5：传播链路上下文

扩展 RequestInterceptor，加入：

- `X-Request-Id`；
- `X-Tenant-Id`；
- `X-Gray-Version`。

要求：

- 不传播 Cookie；
- 不日志输出 Authorization；
- 下游缺失关键租户头时拒绝请求。

### 练习 6：设计 ErrorDecoder

为下游约定统一错误体：

```json
{
  "code": "USER_NOT_FOUND",
  "message": "用户不存在",
  "traceId": "trace-001"
}
```

实现：

- 业务异常；
- 可重试异常；
- 系统异常；
- 统一上游错误响应。

---

## 15. 本篇结论

必须记住：

1. **OpenFeign 的核心不是 HTTP 工具类，而是启动时创建 JDK 动态代理。**
2. **`@FeignClient` 接口由 FactoryBean、Contract、Encoder、Client、Decoder 等组件协作完成调用。**
3. **Feign 负责声明式请求，LoadBalancer 负责实例选择，Nacos 负责实例数据。**
4. **默认不应无条件重试，重试必须结合幂等性、状态码和总超时预算。**
5. **ErrorDecoder 决定下游错误如何进入调用方异常模型。**
6. **RequestInterceptor 是上下文传播入口，但必须做 Header 白名单和敏感信息保护。**
7. **读取超时可能被 Feign Retryer 放大为多次调用和更高总延迟。**
8. **生产 Feign 需要超时、重试、熔断、舱壁、指标、链路追踪和契约治理。**

下一篇将进入：

> **《06 LoadBalancer 负载均衡》**

重点讨论：

- LoadBalancer 的 ServiceInstanceListSupplier；
- 轮询、随机、权重和自定义负载均衡；
- 服务实例缓存与健康检查；
- Feign、Gateway 与 LoadBalancer 的协作；
- 重试、粘性会话和灰度实例；
- 实例下线与负载均衡故障排查。

---

## 参考资料

- [Spring Cloud OpenFeign 官方文档](https://docs.spring.io/spring-cloud-openfeign/reference/)
- [OpenFeign 官方项目](https://github.com/OpenFeign/feign)
- [Spring Cloud LoadBalancer 官方文档](https://docs.spring.io/spring-cloud-commons/reference/spring-cloud-commons/loadbalancer.html)
- [Spring Cloud Alibaba Nacos Discovery](https://sca.aliyun.com/docs/2025.x/user-guide/nacos/quick-start/)
- [Nacos 官方文档](https://nacos.io/docs/latest/)

> **版本提示**：本文结果基于 2026-12-09 的本地实验环境，使用 Spring Cloud OpenFeign 4.3.0 和 OpenFeign 13.6。升级 Spring Boot、Spring Cloud 或 Spring Cloud Alibaba 后，Feign 配置前缀、LoadBalancer 自动配置、Retryer 合并规则和日志行为都可能变化，必须重新核对官方兼容矩阵并重跑本文实验。