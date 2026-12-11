# 第 07 篇：Sentinel 与 Resilience4j 流量治理

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：理解限流、熔断、舱壁、重试和降级，掌握 Sentinel 与 Resilience4j 的模型、规则和工程边界  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Sentinel 1.8.6、Resilience4j 2.2.0、Spring Cloud Alibaba 2025.0.0.0  
> **配套代码**：[code/01-architecture-demo/traffic-lab](code/01-architecture-demo/traffic-lab/)  
> **完成日期**：2026-12-09  
> **作者**：zhouzj

---

## 0. 本篇目标

前六篇解决了服务发现、配置、入口路由、同步调用和实例选择。本篇解决另一个问题：

> **当流量超过容量、下游开始变慢或故障时，系统如何主动保护自己？**

学完本篇应该能够回答：

1. 限流、熔断、舱壁、重试、降级分别解决什么问题？
2. Sentinel 的 Resource、Slot Chain、FlowRule、DegradeRule 是什么关系？
3. QPS 限流和并发线程数限流有什么区别？
4. 异常比例熔断和慢调用比例熔断如何触发？
5. Resilience4j 的 CircuitBreaker、RateLimiter、Bulkhead、Retry 如何组合？
6. 为什么重试可能放大故障，而熔断可以切断故障？
7. Sentinel 和 Resilience4j 应该如何选型？
8. 规则中心不可用时，规则和阈值的最后一道保护是什么？
9. Feign、Gateway 和服务自身分别适合在哪一层做治理？
10. 生产环境如何做规则灰度、监控、演练和回滚？

本篇使用 `traffic-lab` 同时完成两组实验：

- Sentinel 手工规则：QPS 限流、异常比例熔断；
- Resilience4j 编程式治理：熔断、限流、舱壁和重试。

实验不依赖外部 Dashboard，先看清底层行为，再讨论 Dashboard、Nacos 动态规则和 Spring 适配。

---

## 1. 为什么需要流量治理

### 1.1 没有治理时会发生什么

假设一个下游服务正常处理能力是 200 QPS：

```text
上游流量 100 QPS  -> 正常
上游流量 300 QPS  -> 排队、延迟升高
上游流量 1000 QPS -> 线程耗尽、连接池耗尽
```

服务过载不是简单线性变慢，而是可能进入正反馈故障：

```text
请求变多
  -> 队列变长
  -> 延迟升高
  -> 上游超时并重试
  -> 请求更多
  -> 线程/连接耗尽
  -> 整体不可用
```

### 1.2 六类基础能力

| 能力 | 核心问题 | 典型动作 |
| --- | --- | --- |
| 限流 | 请求是不是太多 | 拒绝、排队、预热 |
| 熔断 | 下游是不是持续失败 | 快速失败、半开探测 |
| 舱壁 | 一个依赖是否占满全部资源 | 隔离线程/信号量 |
| 超时 | 请求是否等待太久 | 中断、释放资源 |
| 重试 | 暂时性错误是否值得再试 | 有界重试、退避 |
| 降级 | 失败后能否返回可用结果 | 缓存、默认值、简化响应 |

这些能力不是互相替代，而是从不同维度控制风险。

### 1.3 治理必须靠近失败点

```text
浏览器
  -> Gateway
       -> Order Service
            -> User Service
            -> Payment Service
```

- Gateway 适合入口流量控制；
- Feign 适合服务间调用保护；
- 服务自身适合保护本地线程池和关键依赖；
- 数据库、缓存、消息队列也应有客户端侧超时和并发限制。

只在最外层做限流，无法保护被多个调用方同时访问的共享下游。

---

## 2. 故障模式

### 2.1 流量突增

例如活动开始、爬虫、重试风暴。

治理手段：

- QPS/并发限流；
- 排队；
- 预热；
- 热点参数限流；
- 系统自适应保护。

### 2.2 下游变慢

下游仍然响应，但延迟持续升高。

治理手段：

- 超时；
- 慢调用熔断；
- 舱壁；
- 降低并发；
- 缓存和降级。

### 2.3 下游持续报错

例如数据库不可用、第三方接口 500。

治理手段：

- 异常比例/异常数熔断；
- 半开探测；
- 有界重试；
- 幂等降级。

### 2.4 单个依赖挤占全部资源

一个慢依赖占满 Tomcat 线程或连接池，导致其他正常接口也不可用。

治理手段：

- 线程池隔离；
- 信号量舱壁；
- 每个依赖独立连接池；
- 独立超时和限流。

---

## 3. Sentinel 核心模型

### 3.1 Resource

Sentinel 以 Resource 为治理对象：

```java
SphU.entry("traffic-lab-flow");
```

资源可以是：

- URL；
- 接口方法；
- 业务代码块；
- Feign 调用；
- Gateway Route；
- 自定义资源名。

### 3.2 Slot Chain

一次 Sentinel 资源访问会经过责任链：

```text
Resource Entry
  -> NodeSelectorSlot
  -> ClusterBuilderSlot
  -> LogSlot
  -> StatisticSlot
  -> AuthoritySlot
  -> SystemSlot
  -> FlowSlot
  -> DegradeSlot
  -> ParamFlowSlot
```

Slot 分别完成：

- 调用树与资源节点；
- 实时统计；
- 系统保护；
- 流量规则；
- 熔断规则；
- 热点参数规则。

### 3.3 FlowRule

FlowRule 控制流量，常用维度：

- QPS；
- 并发线程数；
- 直接/关联/链路；
- 快速失败；
- 预热；
- 匀速排队。

示例：

```java
FlowRule rule = new FlowRule("traffic-lab-flow")
        .setGrade(RuleConstant.FLOW_GRADE_QPS)
        .setCount(2)
        .setControlBehavior(RuleConstant.CONTROL_BEHAVIOR_DEFAULT);
FlowRuleManager.loadRules(List.of(rule));
```

### 3.4 DegradeRule

DegradeRule 用于熔断：

- 慢调用比例；
- 异常比例；
- 异常数。

本实验使用异常比例：

```java
DegradeRule rule = new DegradeRule("traffic-lab-degrade")
        .setGrade(RuleConstant.DEGRADE_GRADE_EXCEPTION_RATIO)
        .setCount(0.5)
        .setTimeWindow(10)
        .setMinRequestAmount(3)
        .setStatIntervalMs(1000);
DegradeRuleManager.loadRules(List.of(rule));
```

含义：

- 统计窗口 1 秒；
- 至少 3 次请求；
- 异常比例达到 50%；
- 熔断 10 秒；
- 熔断期间请求被 BlockException 拦截。

### 3.5 手工埋点

```java
Entry entry = null;
try {
    entry = SphU.entry("traffic-lab-flow");
    return "flow-pass";
} catch (BlockException exception) {
    throw new TrafficBlockedException("traffic-lab-flow", "Sentinel QPS 限流");
} finally {
    if (entry != null) {
        entry.exit();
    }
}
```

熔断资源还需要记录异常：

```java
catch (RuntimeException exception) {
    Tracer.traceEntry(exception, entry);
    throw exception;
}
```

### 3.6 Sentinel 主要能力

| 能力 | 典型场景 |
| --- | --- |
| 流控 | QPS、线程数、热点参数 |
| 熔断 | 慢调用、异常比例、异常数 |
| 系统自适应 | Load、CPU、RT、线程数、入口 QPS |
| 热点参数 | 某个商品、用户或接口参数过热 |
| 集群流控 | 多实例共享阈值 |
| 授权规则 | 黑白名单 |
| Gateway 适配 | Route/API 分组流控 |
| Feign 适配 | 服务调用降级与流控 |

---

## 4. Resilience4j 核心模型

### 4.1 CircuitBreaker

Resilience4j 熔断器使用滑动窗口统计：

```text
CLOSED
  -> 失败率达到阈值
OPEN
  -> 等待时间结束
HALF_OPEN
  -> 允许少量探测
  -> 成功则 CLOSED
  -> 失败则重新 OPEN
```

本实验配置：

```java
CircuitBreakerConfig.custom()
        .slidingWindowSize(4)
        .minimumNumberOfCalls(4)
        .failureRateThreshold(50)
        .waitDurationInOpenState(Duration.ofSeconds(5))
        .permittedNumberOfCallsInHalfOpenState(2)
        .automaticTransitionFromOpenToHalfOpenEnabled(true)
        .build();
```

### 4.2 RateLimiter

Resilience4j RateLimiter 基于令牌/许可模型：

```text
每秒刷新 2 个许可
timeoutDuration = 0
```

超出许可的请求立即抛出 `RequestNotPermitted`。

### 4.3 Bulkhead

Bulkhead 用于限制并发：

```text
maxConcurrentCalls = 2
maxWaitDuration = 0
```

适合隔离：

- 慢接口；
- 第三方服务；
- 文件/图片处理；
- 重型查询。

超出并发限制立即抛出 `BulkheadFullException`。

### 4.4 Retry

```java
RetryConfig.custom()
        .maxAttempts(3)
        .waitDuration(Duration.ofMillis(50))
        .build();
```

重试只适用于：

- 暂时性错误；
- 明确幂等的操作；
- 总预算允许的场景。

### 4.5 编程式装饰

```java
Supplier<String> supplier =
        CircuitBreaker.decorateSupplier(circuitBreaker, () -> callDownstream());
```

优点：

- 行为清晰；
- 便于测试；
- 不依赖 AOP 代理；
- 可以精确控制组合顺序。

Spring 项目也常用注解：

```java
@CircuitBreaker(name = "backend", fallbackMethod = "fallback")
@RateLimiter(name = "backend")
@Bulkhead(name = "backend")
@Retry(name = "backend")
```

使用注解时必须理解代理、顺序和 fallback 匹配规则。

---

## 5. Sentinel 与 Resilience4j 对比

| 维度 | Sentinel | Resilience4j |
| --- | --- | --- |
| 生态 | Spring Cloud Alibaba、阿里中间件生态 | Spring Cloud CircuitBreaker、独立函数式库 |
| 流控 | 能力丰富，QPS/线程/热点/系统/集群 | RateLimiter 较专注 |
| 熔断 | 规则丰富，支持多种降级策略 | CircuitBreaker 模型清晰 |
| 舱壁 | 可通过并发线程规则实现 | Bulkhead 原生提供信号量/线程池 |
| Retry | 不是核心能力 | Retry 原生提供 |
| Dashboard | Sentinel Dashboard | 主要依赖 Actuator/指标系统 |
| 动态规则 | Nacos、Apollo、ZooKeeper 等 | 可自行接配置中心 |
| 学习成本 | 规则模型较多 | 组件函数化、较易局部使用 |
| 常见位置 | Gateway、Feign、服务方法 | 服务方法、Feign、响应式链 |

选择建议：

- 已经在 Spring Cloud Alibaba 体系：优先 Sentinel；
- 组件需要轻量、函数式、细粒度组合：Resilience4j；
- 不要在同一调用点同时叠加多套重复限流和熔断；
- 如果两者都用，必须明确分层和优先级。

---

## 6. 组合顺序

### 6.1 不要直接堆叠

错误示例：

```text
Gateway 重试 3 次
  -> Feign 重试 3 次
       -> Resilience4j Retry 3 次
            -> Sentinel 重试
```

最坏情况下请求可能被放大几十倍。

### 6.2 推荐的控制链

一种可读的控制链：

```text
入口限流
  -> 并发舱壁
       -> 总超时预算
            -> 有界重试
                 -> 熔断器
                      -> 下游调用
```

重点不是记住唯一顺序，而是明确：

- 哪一层限制总并发；
- 哪一层计算总超时；
- 每次重试是否重新检查熔断；
- 限流是否对重试再次生效；
- 失败如何记录到熔断统计。

### 6.3 降级优先级

建议按业务语义设计：

```text
实时数据不可用 -> 使用最近缓存
推荐服务超时   -> 返回热门兜底
用户画像失败   -> 返回无个性化结果
支付失败       -> 明确失败，不允许默认成功
```

降级不能伪造成功，尤其是支付、扣款、订单创建等关键写操作。

---
## 7. 配套实验工程

### 7.1 工程结构

```text
traffic-lab/
  src/main/java/com/example/traffic/
    TrafficLabApplication.java
    config/
      Resilience4jConfiguration.java
    controller/
      TrafficLabController.java
    exception/
      TrafficBlockedException.java
    service/
      SentinelTrafficService.java
      ResilienceTrafficService.java
  src/main/resources/
    application.yml
```

### 7.2 依赖

Sentinel 使用核心库：

```xml
<dependency>
    <groupId>com.alibaba.csp</groupId>
    <artifactId>sentinel-core</artifactId>
    <version>1.8.6</version>
</dependency>
```

Resilience4j：

```xml
<dependency>
    <groupId>io.github.resilience4j</groupId>
    <artifactId>resilience4j-circuitbreaker</artifactId>
</dependency>
<dependency>
    <groupId>io.github.resilience4j</groupId>
    <artifactId>resilience4j-ratelimiter</artifactId>
</dependency>
<dependency>
    <groupId>io.github.resilience4j</groupId>
    <artifactId>resilience4j-bulkhead</artifactId>
</dependency>
<dependency>
    <groupId>io.github.resilience4j</groupId>
    <artifactId>resilience4j-retry</artifactId>
</dependency>
```

版本由 Resilience4j BOM 统一管理。

### 7.3 Sentinel 实验接口

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| `GET` | `/traffic/sentinel/flow` | 单次 QPS 流控 |
| `GET` | `/traffic/sentinel/flow/batch?count=10` | 连续调用并统计放行/拦截 |
| `POST` | `/traffic/sentinel/flow/rule?qps=2` | 动态修改 QPS 阈值 |
| `GET` | `/traffic/sentinel/degrade/batch` | 异常比例熔断实验 |
| `POST` | `/traffic/sentinel/degrade/rule` | 修改熔断规则 |
| `POST` | `/traffic/sentinel/degrade/reset` | 重置熔断规则 |

### 7.4 Resilience4j 实验接口

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| `GET` | `/traffic/resilience/circuit/batch` | 熔断状态与批量调用 |
| `GET` | `/traffic/resilience/rate-limit/batch` | 每秒 2 个许可 |
| `GET` | `/traffic/resilience/bulkhead/batch` | 最大并发 2 |
| `GET` | `/traffic/resilience/retry` | 最多 3 次尝试 |
| `GET` | `/traffic/resilience/status` | 查看熔断、许可和舱壁状态 |
| `POST` | `/traffic/resilience/reset` | 重置熔断状态 |

### 7.5 启动

```bash
mvn -B -DskipTests clean package
java -jar traffic-lab/target/traffic-lab-1.0.0.jar
```

默认端口：

```text
8094
```

本次实验使用：

```text
18095
```

---

## 8. 实际实验与结果

### 8.1 Sentinel QPS 限流

默认规则：

```text
resource = traffic-lab-flow
grade    = QPS
count    = 2
```

连续调用 10 次：

```bash
curl \
  'http://localhost:18095/traffic/sentinel/flow/batch?count=10'
```

实测结果：

```json
{
  "total": 10,
  "success": 2,
  "blocked": 8,
  "outcomes": [
    "PASS",
    "PASS",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED"
  ]
}
```

随后单次请求：

```bash
curl -i http://localhost:18095/traffic/sentinel/flow
```

返回：

```text
HTTP 429
```

响应体：

```json
{
  "status": 429,
  "resource": "traffic-lab-flow",
  "error": "Sentinel QPS 限流"
}
```

这说明阈值是资源级别的，不是某个 HTTP 方法内部独立计数。

### 8.2 Sentinel 异常比例熔断

规则：

```text
minRequestAmount = 3
failure ratio    = 50%
stat interval    = 1000ms
time window      = 10s
```

执行：

```bash
curl -X POST \
  http://localhost:18095/traffic/sentinel/degrade/reset

curl \
  'http://localhost:18095/traffic/sentinel/degrade/batch?failures=6&successes=2'
```

实测：

```json
{
  "total": 8,
  "success": 0,
  "blocked": 5,
  "failed": 3,
  "outcomes": [
    "FAIL",
    "FAIL",
    "FAIL",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED"
  ]
}
```

前 3 次异常满足最小请求数和异常比例后，熔断器打开，后续请求不再执行下游逻辑，直接进入 BlockException 分支。

### 8.3 Resilience4j 熔断

执行：

```bash
curl -X POST \
  http://localhost:18095/traffic/resilience/reset

curl \
  'http://localhost:18095/traffic/resilience/circuit/batch?count=6&fail=true'
```

实测：

```json
{
  "total": 6,
  "success": 0,
  "blocked": 2,
  "failed": 4,
  "outcomes": [
    "FAIL",
    "FAIL",
    "FAIL",
    "FAIL",
    "BLOCKED",
    "BLOCKED"
  ]
}
```

查询状态：

```json
{
  "circuitBreakerState": "OPEN",
  "failureRate": 100.0,
  "bufferedCalls": 4,
  "rateLimiterPermissions": 2,
  "bulkheadAvailableCalls": 2
}
```

4 次失败达到最小请求数，失败率为 100%，熔断器从 CLOSED 切换到 OPEN。

### 8.4 半开恢复

等待 5 秒后：

```bash
curl \
  'http://localhost:18095/traffic/resilience/circuit/batch?count=4&fail=false'
```

实测：

```json
{
  "total": 4,
  "success": 4,
  "blocked": 0,
  "failed": 0,
  "outcomes": [
    "PASS",
    "PASS",
    "PASS",
    "PASS"
  ]
}
```

状态恢复为：

```text
CLOSED
```

自动进入 HALF_OPEN、允许探测并成功关闭熔断器。

### 8.5 Resilience4j RateLimiter

配置：

```text
limitForPeriod     = 2
limitRefreshPeriod = 1s
timeoutDuration    = 0
```

快速连续调用 6 次：

```bash
curl \
  'http://localhost:18095/traffic/resilience/rate-limit/batch?count=6'
```

实测：

```json
{
  "total": 6,
  "success": 2,
  "blocked": 4,
  "outcomes": [
    "PASS",
    "PASS",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED",
    "BLOCKED"
  ]
}
```

`timeoutDuration=0` 表示没有许可就不等待，立即失败。

### 8.6 Resilience4j Bulkhead

配置：

```text
maxConcurrentCalls = 2
maxWaitDuration    = 0
```

同时发起 6 个任务，每个任务执行 400ms：

```bash
curl \
  'http://localhost:18095/traffic/resilience/bulkhead/batch?count=6&delayMs=400'
```

实测：

```json
{
  "total": 6,
  "success": 2,
  "blocked": 4,
  "outcomes": [
    "PASS",
    "BLOCKED",
    "BLOCKED",
    "PASS",
    "BLOCKED",
    "BLOCKED"
  ]
}
```

总耗时约 497ms，说明并不是 6 个任务串行，而是最多 2 个任务并行，其余立即被舱壁拒绝。

### 8.7 Resilience4j Retry

```bash
curl http://localhost:18095/traffic/resilience/retry
```

实测：

```json
{
  "result": "OK",
  "attempts": 3
}
```

前两次模拟失败，第三次成功。最大尝试次数为 3。

---

## 9. 关键实现分析

### 9.1 为什么手工 `SphU.entry` 适合教学

手工埋点把 Sentinel 的行为暴露在代码中：

```text
申请 Entry
  -> 规则判断
  -> 业务执行
  -> 记录异常
  -> Entry.exit()
```

优点：

- 容易观察；
- 不依赖注解代理；
- 便于精确测试规则；
- 适合理解 Slot Chain。

生产代码更多使用：

- `@SentinelResource`；
- Sentinel Starter；
- Feign/Gateway 适配器；
- 阻塞式或响应式 Web 适配。

### 9.2 Sentinel 必须正确记录异常

只捕获异常但不调用 `Tracer.traceEntry`，熔断统计可能无法得到预期结果。异常必须：

1. 被 Sentinel 识别为需要记录的异常；
2. 关联到当前 Entry；
3. 在 Entry 结束前完成统计。

### 9.3 Resilience4j 装饰器是有状态组件

Registry 管理组件实例：

```text
CircuitBreakerRegistry
  -> CircuitBreaker("traffic-backend")

RateLimiterRegistry
  -> RateLimiter("traffic-rate-limiter")
```

业务代码只负责：

- 取组件；
- 装饰 Supplier；
- 处理失败或拒绝异常。

### 9.4 熔断状态指标

需要观察：

- 当前状态；
- 失败率；
- 慢调用率；
- buffered calls；
- permitted calls；
- rejected calls；
- 半开探测结果。

只能看“服务是否 500”不足以判断熔断是否正确。

### 9.5 重试与熔断统计

重试和熔断同时使用时，必须确认：

- 每次重试是否经过同一个熔断器；
- 最终失败还是中间失败进入统计；
- 重试次数是否计入速率限制；
- 总超时是否覆盖所有尝试。

---

## 10. Feign、Gateway 与规则中心

### 10.1 Feign 治理

Sentinel 与 Feign 集成通常通过适配器或 Starter 配置，并使用 fallback/fallbackFactory 做降级。

需要确认当前版本的：

- 配置前缀；
- 是否要求在 `@FeignClient` 指定 fallback；
- 异常是否进入 Sentinel 熔断统计；
- 请求头和上下文是否正确传播。

Resilience4j 则可以通过 Spring Cloud CircuitBreaker 或自定义装饰器包装 Feign 调用。

### 10.2 Gateway 治理

Gateway 层适合：

- 入口 QPS 限流；
- 灰度路由；
- 全局熔断；
- 路由级并发限制；
- 统一错误响应。

Sentinel 有 Gateway 专用适配器，可按 Route/API 分组做流控。  
Resilience4j 可通过 Gateway Filter 或 Spring Cloud CircuitBreaker 能力实现熔断。

不要在 Gateway 和每个服务中同时配置互相不知情的同一阈值，否则真实阈值会被放大。

### 10.3 Nacos 动态规则

Sentinel 支持 Nacos 数据源，规则可以通过：

```text
Nacos DataId + Group
    -> Sentinel DataSource
    -> FlowRuleManager/DegradeRuleManager
```

实现动态刷新。

生产规则发布必须：

- 校验规则 JSON；
- 灰度到部分实例；
- 观察通过率、拒绝率、错误率和延迟；
- 支持快速回滚；
- 记录发布人和版本。

### 10.4 Sentinel Dashboard

Dashboard 适合：

- 查看实时 QPS/线程数；
- 查看拒绝和异常；
- 查看机器列表；
- 推送规则。

但 Dashboard 不是规则唯一存储。生产应使用可靠的配置中心或数据库作为规则源，并保证 Dashboard 不可用时客户端仍使用最后有效规则。

### 10.5 响应式系统

WebFlux/Gateway 的调用链是异步的，传统 ThreadLocal 和阻塞式 Sentinel 用法可能不适用。需要：

- Reactor 适配器；
- 异步 Entry；
- 正确的上下文传播；
- 非阻塞限流和熔断。

---

## 11. 生产环境治理

### 11.1 阈值不是凭空配置

阈值应来自：

- 压测结果；
- 历史 P99；
- 下游容量；
- 依赖池大小；
- 线程池大小；
- 业务 SLA；
- 故障演练。

### 11.2 限流后的用户体验

限流不是简单返回 500。应设计：

- `429 Too Many Requests`；
- `Retry-After`；
- 排队还是快速失败；
- 前端提示；
- 核心接口和普通接口的优先级；
- 降级内容。

### 11.3 熔断阈值

不要只看错误率。需要同时考虑：

- 最小请求数；
- 统计窗口；
- 半开探测数量；
- 恢复时间；
- 业务异常和系统异常；
- 是否把 4xx 当成失败。

用户输入错误不应导致下游熔断。

### 11.4 舱壁规模

Bulkhead 太小会误伤正常流量，太大会失去隔离意义。应按下游容量设置：

```text
bulkhead 并发上限 <= 下游安全并发 <= 下游总容量
```

### 11.5 监控指标

建议采集：

- 通过/拒绝请求数；
- 限流原因；
- 熔断状态；
- 半开探测结果；
- 慢调用比例；
- 重试次数；
- 降级次数；
- 每个依赖的并发占用；
- 规则版本。

### 11.6 故障演练

至少演练：

- 下游 100% 错误；
- 下游慢响应；
- 一半实例下线；
- 规则中心不可用；
- 误配置规则；
- 重试风暴；
- 熔断恢复；
- 限流阈值过低。

---

## 12. 常见故障排查

### 12.1 Sentinel 规则不生效

检查：

- Resource 名称是否一致；
- 规则是否已调用 `loadRules`；
- 是否被异常吞掉导致没有统计；
- Entry 是否正确 exit；
- QPS 与线程数维度是否混淆；
- 是否访问了不同应用或实例。

### 12.2 Sentinel 一直不熔断

检查：

- 最小请求数；
- 统计窗口；
- 异常是否 `Tracer.traceEntry`；
- 异常比例是否达到阈值；
- 是否只记录了 4xx；
- 是否重新加载规则导致状态被清理。

### 12.3 Resilience4j 熔断不打开

检查：

- slidingWindowSize；
- minimumNumberOfCalls；
- failureRateThreshold；
- 异常是否被 `ignoreExceptions` 排除；
- Supplier 是否真正经过 CircuitBreaker 装饰；
- 是否每次调用创建了新熔断器。

### 12.4 RateLimiter 放行数量异常

检查：

- 刷新周期；
- 许可数量；
- 超时等待；
- 是否多个线程共享同一个实例；
- 是否每秒时间窗口边界抖动；
- 是否被重试重复消耗许可。

### 12.5 Bulkhead 全部被拒绝

检查：

- 最大并发数；
- 下游响应时间；
- 是否有阻塞调用没有超时；
- 信号量是否泄漏；
- 是否不同接口共用了同一个 Bulkhead。

### 12.6 降级结果不符合业务预期

检查：

- fallback 是否返回假成功；
- 写操作是否被错误降级；
- 降级缓存是否过期；
- 用户是否能看到真实失败；
- 是否有审计和告警。

---

## 13. 动手练习

### 练习 1：修改 Sentinel QPS

把阈值改为 1、5、10，分别执行 20 次快速调用并统计通过率。

### 练习 2：实现慢调用熔断

把 Sentinel DegradeRule 改为 RT 策略，模拟 600ms 慢调用，验证熔断。

### 练习 3：实现更平滑的 RateLimiter

把 Resilience4j RateLimiter 的 `timeoutDuration` 改为 100ms，观察部分请求排队而不是立即拒绝。

### 练习 4：实现线程池舱壁

把信号量 Bulkhead 改成线程池隔离，比较：

- 排队行为；
- 延迟；
- 线程上下文；
- 资源占用。

### 练习 5：实现业务 fallback

为用户查询设计：

- 用户不存在返回 404；
- 下游超时返回缓存；
- 认证失败不降级为匿名用户；
- 支付失败不允许默认成功。

### 练习 6：设计规则中心

设计 Sentinel 规则在 Nacos 中的数据格式、Group、版本、审核、灰度和回滚流程。

---

## 14. 本篇结论

必须记住：

1. **限流保护入口，熔断阻止持续失败，舱壁隔离资源，重试只处理可恢复错误。**
2. **Sentinel 以 Resource 和 Slot Chain 为核心，规则丰富，适合 Spring Cloud Alibaba。**
3. **Resilience4j 以函数式装饰器为核心，组件边界清晰，组合灵活。**
4. **异常必须正确进入 Sentinel 或 Resilience4j 统计，否则不会触发预期熔断。**
5. **重试与超时、熔断、限流叠加时会产生乘法放大。**
6. **降级必须符合业务语义，不能把关键写操作伪装成成功。**
7. **规则中心、Dashboard 和客户端必须明确谁是权威源。**
8. **流量治理必须通过压测和故障演练校准，而不是凭感觉设置阈值。**

下一篇将进入：

> **《08 Seata 分布式事务》**

重点讨论：

- 本地事务、分布式事务和最终一致性；
- AT、TCC、SAGA、XA 模式；
- Seata TC/TM/RM 架构；
- 事务回滚与全局锁；
- 空回滚、悬挂、幂等；
- 生产环境事务边界和故障排查。

---

## 参考资料

- [Sentinel 官方文档](https://sentinelguard.io/zh-cn/docs/introduction.html)
- [Sentinel 控制台](https://sentinelguard.io/zh-cn/docs/dashboard.html)
- [Spring Cloud Alibaba Sentinel](https://sca.aliyun.com/docs/2025.x/user-guide/sentinel/quick-start/)
- [Resilience4j 官方文档](https://resilience4j.readme.io/docs)
- [Spring Cloud CircuitBreaker](https://docs.spring.io/spring-cloud-circuitbreaker/reference/)
- [Spring Cloud Alibaba 版本说明](https://sca.aliyun.com/docs/2025.x/overview/version-explain/)

> **版本提示**：本文基于 2026-12-09 的本地环境，使用 Sentinel 1.8.6 和 Resilience4j 2.2.0 编程式 API。升级 Spring Boot、Spring Cloud、Spring Cloud Alibaba、Sentinel 或 Resilience4j 后，规则字段、Starter 配置前缀、Feign/Gateway 适配方式和熔断统计语义都可能变化，必须重新核对兼容矩阵并重跑实验。