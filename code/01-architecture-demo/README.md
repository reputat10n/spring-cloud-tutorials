# Spring Cloud 教程配套示例：架构、发现、配置、Gateway 与 OpenFeign

该工程用于验证一条最小但完整的微服务调用链，同时包含 Nacos 注册发现、配置中心、Gateway 动态路由和 OpenFeign 实验模块：

```text
浏览器 / curl
    -> gateway-service :8080
    -> order-service   :8082
    -> OpenFeign
    -> user-service    :8081 / :8083
    -> Nacos Discovery :8848
```

`discovery-lab` 模块（端口 `8090`）用于观察：

- Spring Cloud `DiscoveryClient` 与 Nacos 原生 `NamingService` 的差异；
- 临时实例与持久化实例；
- 命名空间、分组和集群；
- 手工注册和注销实例；
- Nacos 客户端本地缓存；
- Nacos 服务端不可用时的行为。

## 版本基线

- Java 21
- Spring Boot 3.5.0
- Spring Cloud 2025.0.0
- Spring Cloud Alibaba 2025.0.0.0
- Nacos Server 3.3.0（仅本地学习使用 standalone，控制台地址为 `http://localhost:8849`）

> 正式项目应以 Spring Boot、Spring Cloud、Spring Cloud Alibaba 官方兼容矩阵为准。

## 启动步骤

1. 启动 Nacos（需要 Docker Desktop）：

   ```bash
   docker compose up -d
   ```

2. 编译并安装所有模块：

   ```bash
   mvn clean package -DskipTests
   ```

3. 分别启动服务：

   ```bash
   java -jar user-service/target/user-service-1.0.0.jar
   java -jar order-service/target/order-service-1.0.0.jar
   java -jar gateway-service/target/gateway-service-1.0.0.jar
   java -jar discovery-lab/target/discovery-lab-1.0.0.jar
   java -jar config-lab/target/config-lab-1.0.0.jar
   ```

4. 验证第 1 篇调用链：

   ```bash
   curl http://localhost:8080/api/users/1
   curl http://localhost:8080/api/orders/1001
   ```

5. 再启动一个用户服务实例：

   ```bash
   java -jar user-service/target/user-service-1.0.0.jar --server.port=8083
   ```

   多次调用 `GET /api/users/1`，观察返回的 `instancePort` 在 `8081` 和 `8083` 之间变化。

## 第二篇：Nacos 注册发现实验

查看实验配置和服务列表：

```bash
curl http://localhost:8090/lab/properties
curl http://localhost:8090/lab/server-status
curl http://localhost:8090/lab/services
```

对比 Spring Cloud 抽象与 Nacos 原生实例：

```bash
curl http://localhost:8090/lab/discovery/user-service
curl http://localhost:8090/lab/registry/user-service
```

注册一个持久化实例：

```bash
curl -X POST \
  'http://localhost:8090/lab/manual-instances/manual-service?port=9099&ephemeral=false&version=persistent-v1'
```

查询：

```bash
curl http://localhost:8090/lab/registry/manual-service
```

注册一个临时实例：

```bash
curl -X POST \
  'http://localhost:8090/lab/manual-instances/manual-ephemeral-service?port=9098&ephemeral=true&version=ephemeral-v1'
```

分组隔离实验：

```bash
curl -X POST \
  'http://localhost:8090/lab/manual-instances/grouped-service?port=9097&ephemeral=true&group=LAB_GROUP&version=lab-v1'

curl 'http://localhost:8090/lab/registry/grouped-service'
curl 'http://localhost:8090/lab/registry/grouped-service?group=LAB_GROUP'
```

集群过滤实验：

```bash
curl 'http://localhost:8090/lab/registry/user-service?clusterName=DEFAULT'
curl 'http://localhost:8090/lab/registry/user-service?clusterName=SH'
curl 'http://localhost:8090/lab/registry/discovery-lab?clusterName=SH'
```

注销手工实例：

```bash
curl -X DELETE \
  'http://localhost:8090/lab/manual-instances/manual-service?port=9099&ephemeral=false&clusterName=SH'
```

## 第三篇：Nacos 配置中心实验

启动配置实验服务：

```bash
java -jar config-lab/target/config-lab-1.0.0.jar
```

查看当前配置、Nacos 配置参数和原始配置：

```bash
curl http://localhost:8091/config-lab/current
curl http://localhost:8091/config-lab/properties
curl http://localhost:8091/config-lab/raw
```

发布配置示例：

```bash
curl -X POST http://localhost:8091/config-lab/publish \
  -H 'Content-Type: application/json' \
  -d '{
    "dataId": "config-lab.yaml",
    "group": "DEFAULT_GROUP",
    "type": "yaml",
    "content": "demo:\n  greeting: hello-v1\n  timeout: 3s\n  feature-enabled: true\n  release: v1\n  max-retries: 5\n"
  }'
```

再次查询 `/config-lab/current`，观察 `@RefreshScope` Bean 是否动态更新。

## 第四篇：Gateway 动态路由实验

`gateway-service` 同时保留 `application.yml` 静态路由，并从 Nacos Config 加载动态路由：

```text
DataId: gateway-routes.json
Group: DEFAULT_GROUP
Type: json
```

查看动态路由、当前生效路由和 Nacos 状态：

```bash
curl http://localhost:8080/gateway-lab/routes
curl http://localhost:8080/gateway-lab/effective-routes
curl http://localhost:8080/gateway-lab/status
```

动态新增用户路由：

```bash
curl -X POST http://localhost:8080/gateway-lab/routes \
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

验证热刷新：

```bash
curl http://localhost:8080/dynamic/users/1
```

删除路由：

```bash
curl -X DELETE http://localhost:8080/gateway-lab/routes/dynamic-user-route
```

从 Nacos 强制重载并刷新 Gateway 路由缓存：

```bash
curl -X POST http://localhost:8080/gateway-lab/reload
```

示例 JSON 位于 `gateway-service/samples/gateway-routes.json`。这些管理接口只用于本地实验，生产环境必须增加认证、RBAC、管理网络隔离和审计。

## 第五篇：OpenFeign 服务调用实验

启动两个 User Service 实例和 Order Service：

```bash
java -jar user-service/target/user-service-1.0.0.jar --server.port=8081
java -jar user-service/target/user-service-1.0.0.jar --server.port=8083
java -jar order-service/target/order-service-1.0.0.jar
```

基础 Feign 调用：

```bash
curl http://localhost:8082/orders/1001
```

验证请求头传播：

```bash
curl http://localhost:8082/feign-lab/echo \
  -H 'X-Trace-Id: trace-05-001' \
  -H 'X-Tenant-Id: tenant-a'
```

验证 ErrorDecoder：500 会被映射为调用方 502，不触发重试：

```bash
curl http://localhost:8082/feign-lab/fail?status=500
```

验证 503 有界重试，前两次失败、第三次成功：

```bash
curl 'http://localhost:8082/feign-lab/retry?key=demo-retry&failures=2'
```

验证读取超时与重试放大：

```bash
curl http://localhost:8082/feign-lab/delay?millis=1200
```

实验配置为 `connect-timeout=1000ms`、`read-timeout=800ms`、最多 3 次尝试。

## 第六篇：LoadBalancer 负载均衡实验

启动两个带权重的 User Service 实例：

```bash
java -jar user-service/target/user-service-1.0.0.jar --server.port=8081 --spring.cloud.nacos.discovery.metadata.weight=1
java -jar user-service/target/user-service-1.0.0.jar --server.port=8083 --spring.cloud.nacos.discovery.metadata.weight=3
```

启动 LoadBalancer 实验服务：

```bash
java -jar loadbalancer-lab/target/loadbalancer-lab-1.0.0.jar
```

查看实例供应器和运行策略：

```bash
curl http://localhost:8093/lb/instances
curl http://localhost:8093/lb/runtime
```

默认轮询：

```bash
curl 'http://localhost:8093/lb/choose?count=10'
```

随机策略：

```bash
java -jar loadbalancer-lab/target/loadbalancer-lab-1.0.0.jar \
  --server.port=8093 \
  --spring.profiles.active=random

curl 'http://localhost:8093/lb/choose?count=50'
```

加权策略：

```bash
java -jar loadbalancer-lab/target/loadbalancer-lab-1.0.0.jar \
  --server.port=8093 \
  --spring.profiles.active=weighted

curl 'http://localhost:8093/lb/choose?count=100'
```

实验将 LoadBalancer 缓存 TTL 缩短为 3s，用于观察实例下线窗口。生产环境的默认 TTL 为 35s，应根据实例扩缩容频率和故障恢复要求调整。

## 第七篇：Sentinel 与 Resilience4j 流量治理实验

启动流量治理实验服务：

```bash
java -jar traffic-lab/target/traffic-lab-1.0.0.jar
```

Sentinel QPS 限流：

```bash
curl 'http://localhost:8094/traffic/sentinel/flow/batch?count=10'
```

Sentinel 异常比例熔断：

```bash
curl -X POST http://localhost:8094/traffic/sentinel/degrade/reset
curl 'http://localhost:8094/traffic/sentinel/degrade/batch?failures=6&successes=2'
```

Resilience4j 熔断：

```bash
curl -X POST http://localhost:8094/traffic/resilience/reset
curl 'http://localhost:8094/traffic/resilience/circuit/batch?count=6&fail=true'
curl http://localhost:8094/traffic/resilience/status
```

Resilience4j 限流、舱壁和重试：

```bash
curl 'http://localhost:8094/traffic/resilience/rate-limit/batch?count=6'
curl 'http://localhost:8094/traffic/resilience/bulkhead/batch?count=6&delayMs=400'
curl http://localhost:8094/traffic/resilience/retry
```

实验服务使用编程式 API，便于直接观察规则、熔断状态和拒绝结果；生产环境可再接入 Sentinel Dashboard、Nacos 规则源、Feign/Gateway 适配器和 Spring Cloud CircuitBreaker。

## 第八篇：Seata 分布式事务实验

启动 Nacos、Seata Server 2.5.0，然后启动账户与订单服务：

```bash
java -jar seata-account-service/target/seata-account-service-1.0.0.jar --server.port=18096
java -jar seata-order-service/target/seata-order-service-1.0.0.jar --server.port=18095
```

当 Seata Server 不在默认 `127.0.0.1:8091` 时，通过 `SEATA_SERVER_ADDR` 指定：

```bash
$env:SEATA_SERVER_ADDR='127.0.0.1:18091'
```

查看初始状态：

```bash
curl http://localhost:18095/seata/state
curl http://localhost:18096/accounts/balance
```

正常提交：

```bash
curl -X POST 'http://localhost:18095/seata/orders?amount=100&failAfterDebit=false'
```

余额不足全局回滚：

```bash
curl -i -X POST 'http://localhost:18095/seata/orders?amount=10000&failAfterDebit=false'
```

扣款后业务异常全局回滚：

```bash
curl -i -X POST 'http://localhost:18095/seata/orders?amount=50&failAfterDebit=true'
```

实验关闭 AT DataSourceProxy，使用真实 Seata TCC：订单和账户各自实现 Try/Confirm/Cancel，并通过 H2 记录订单、余额和 TCC 日志。

## 第九篇：Spring Cloud Stream 与 Kafka 消息实验

使用 Kafka 3.9.1 或更高兼容版本，并设置 Broker 地址：

```bash
$env:KAFKA_BROKERS='127.0.0.1:9092'
java -jar stream-lab/target/stream-lab-1.0.0.jar
```

本机无 Kafka 时，可运行 `stream-lab/src/test/java/com/example/stream/EmbeddedKafkaRunner.java` 启动嵌入式 KRaft Broker，并将 `KAFKA_BROKERS` 设置为 Runner 输出的地址。

查看 Topic 与分区：

```bash
curl http://localhost:8097/stream/kafka/topics
```

发布正常事件：

```bash
curl -X POST 'http://localhost:8097/stream/orders?orderId=order-2001&amount=120&fail=false'
```

查询事件消费结果：

```bash
curl http://localhost:8097/stream/events/{eventId}
```

重放同一事件验证幂等：

```bash
curl -X POST http://localhost:8097/stream/replay/{eventId}
```

发布失败事件并查看 DLQ：

```bash
curl -X POST 'http://localhost:8097/stream/orders?orderId=order-fail-1&amount=10&fail=true'
curl 'http://localhost:8097/stream/kafka/dlq?limit=10'
```

实验 Topic 为 `order-events`，业务消费组为 `order-processing-group`，审计消费组为 `order-audit-group`。失败消息重试 3 次后进入 `order-events-dlq`。

## 第十篇：微服务可观测性实验

启动 Span Collector、User Service 和 Order Service：

```bash
java -jar observability-collector/target/observability-collector-1.0.0.jar
java -jar user-service/target/user-service-1.0.0.jar --server.port=18081
java -jar order-service/target/order-service-1.0.0.jar --server.port=18082
```

调用可观测接口：

```bash
curl http://localhost:18082/observability/orders/2
```

响应中的 `traceId` 用于查询 Span：

```bash
curl 'http://localhost:9411/api/v2/spans/summary?traceId={traceId}'
```

查看 Prometheus 指标：

```bash
curl http://localhost:18082/actuator/prometheus
```

实验期望看到 Order HTTP、`order.user.lookup` 和 User HTTP 三个 Span 共享同一 Trace ID，并在两个服务日志中找到相同 Trace ID。

## 第十一篇：容器化与 Kubernetes 部署

先编译 JAR：

```bash
mvn -B -DskipTests clean package
```

构建单个服务镜像：

```bash
docker build --build-arg JAR_FILE=order-service/target/order-service-1.0.0.jar -t spring-cloud-demo/order-service:1.0.0 .
```

启动本地 Compose 栈：

```bash
docker compose up --build
```

部署 Kubernetes：

```bash
kubectl apply -k k8s
kubectl -n spring-cloud-demo get pods,svc,ingress,hpa,pdb
```

验证 Spring Boot 探针：

```bash
curl http://localhost:8081/actuator/health/liveness
curl http://localhost:8081/actuator/health/readiness
```

当前机器没有 Docker CLI/Engine 和 Kubernetes 集群，因此镜像构建、Compose 与 kubectl 部署未实机验证；已完成 YAML 解析和 Actuator 探针本地验证。

## 第十二篇：生产架构与故障演练

生产资产位于 `production/`：

```text
production/
  scripts/smoke-test.ps1
  scripts/fault-drill-instance.ps1
  fault-matrix.md
  acceptance-checklist.md
```

运行只读 smoke test：

```powershell
.\production\scripts\smoke-test.ps1 -GatewayBase http://127.0.0.1:8080 -Samples 8
```

实例故障演练：

```powershell
.\production\scripts\fault-drill-instance.ps1
```

读取故障矩阵和上线验收清单：

- `production/fault-matrix.md`
- `production/acceptance-checklist.md`

## 观察点

- Gateway 路由中的 `lb://user-service` 是服务名，不是固定 IP。
- `user-service` 实例上下线后，Nacos 中的实例列表会变化。
- Gateway 和 OpenFeign 都依赖 Spring Cloud LoadBalancer 选择实例。
- `ephemeral=true` 的实例依赖客户端连接和心跳；客户端退出后实例会消失。
- `ephemeral=false` 的实例可以跨客户端重启保留，但必须解决健康检查问题。
- Nacos 服务端不可用时，已经建立订阅并写入本地缓存的服务发现结果仍可能被读取。
- Nacos Config 在服务端不可用时可使用本地快照，但快照可能过期。
- 删除远程配置不应被当作生产回滚手段。
- 错误类型的配置可能导致刷新失败，必须增加业务校验。
- 动态路由写入 Nacos 后必须发布 `RefreshRoutesEvent`，否则 Gateway 的 Route 缓存不会更新。
- `StripPrefix` 配错会把下游路径改写为不存在的路径，例如 `/dynamic/users/1` 配成 `StripPrefix=2` 后会变成 `/1`。
- 非法动态路由 JSON 应保留上一版本，不能用坏配置覆盖正在运行的路由。
- Nacos 故障时已加载路由仍可运行，但冷启动无法加载动态路由；恢复后需要重新读取并注册 Listener。

- `@FeignClient` 接口由 JDK 动态代理实现，不包含手写 HTTP 调用代码。
- `RequestInterceptor` 可传播 Trace ID、Tenant ID 和自定义实验 Header。
- ErrorDecoder 决定下游错误是转成可重试异常还是普通业务异常。
- Retryer 只应处理可安全重试的请求，并必须设置最大尝试次数和总超时预算。
- Feign 读取超时和 Retryer 会形成乘法放大，不能把两个参数分开孤立配置。
- Feign 使用逻辑服务名调用，实例选择由 Spring Cloud LoadBalancer 完成。

- `ServiceInstanceListSupplier` 负责提供实例列表，`ReactorLoadBalancer` 负责按策略选择实例。
- Spring Cloud LoadBalancer 默认使用 `RoundRobinLoadBalancer`，默认不读取 `metadata.weight`。
- `RandomLoadBalancer` 适合无状态、无粘性要求且实例规格一致的场景。
- 加权策略适合不同规格实例混部，但必须治理权重配置。
- `CachingServiceInstanceListSupplier` 会使实例下线存在缓存窗口，必须与重试和健康检查一起设计。
- Feign 和 Gateway 都通过 `LoadBalancerClientFactory` 复用实例供应与选择能力。

- Sentinel QPS 限流会按 Resource 统计，超阈值请求进入 BlockException 分支。
- Sentinel 熔断统计必须正确关联 Entry 并通过 Tracer 记录异常。
- Resilience4j CircuitBreaker 会在失败率达到阈值后从 CLOSED 进入 OPEN，等待后半开探测。
- RateLimiter 限制单位时间许可数，Bulkhead 限制并发数，两者不能互相替代。
- Retry 必须设置最大次数和总超时预算，并只用于安全可重试的操作。
- 降级不能把支付、扣款、订单创建等关键写操作伪装成成功。

- Seata TC 负责全局事务状态，Order Service 作为 TM，Order/Account Service 都是 RM。
- Feign 调用必须传播 XID，下游 TCC 分支才会注册到同一个全局事务。
- TCC Try 只预留资源，Confirm 完成扣减，Cancel 恢复冻结资源。
- Confirm/Cancel 必须幂等，并通过 TCC 日志识别重复调用。
- 空回滚需要写入墓碑记录，迟到的 Try 必须被拒绝，防止悬挂。
- Seata 只能协调技术事务，外部不可撤销副作用仍需要对账和人工补偿。

- 不同 Consumer Group 会分别消费完整消息流；同一 Group 内消费者竞争 Partition。
- Kafka 只保证单 Partition 内有序，稳定消息 key 决定默认分区。
- 消息通常是 At-Least-Once，消费端必须使用事件 ID 和唯一约束实现幂等。
- 有界重试可以处理临时错误，永久失败必须进入 DLQ，避免阻塞 Partition。
- DLQ 需要告警、原因分类、重放工具和归档策略。
- Partition 数决定单个 Consumer Group 的主要并行上限。

- Metrics 用于趋势和告警，Tracing 用于调用链，Logging 用于具体事件。
- 一次 Trace 共享 Trace ID，每个服务操作拥有独立 Span ID。
- 自定义 Feign 拦截器必须显式传播 B3 或 W3C 上下文，否则下游会生成新的 Trace。
- Prometheus 标签必须保持低基数，不能直接使用用户 ID、订单 ID 或 Trace ID。
- 日志 Pattern 应包含 traceId 和 spanId，才能从告警或慢 Span 跳转到日志。
- 生产环境应通过 OpenTelemetry Collector 统一采样、清洗和导出观测数据。

- 镜像应由非 root 用户运行，配置必须外置到 ConfigMap、Secret 或 Nacos。
- JVM 容器内存应使用 `MaxRAMPercentage`，并为非堆内存预留空间。
- Startup、Readiness、Liveness 职责不同，Readiness 失败不应导致 Pod 重启。
- 优雅停机需要 preStop、Spring graceful shutdown、Readiness 和 terminationGracePeriod 协同。
- 滚动发布依赖正确探针、资源限制和向后兼容。
- 未在真实 Kubernetes 集群验证的 YAML 只能算静态部署资产。

- 生产就绪需要高可用、容量、容错、观测、发布、演练和责任共同闭环。
- 多副本必须跨故障域，否则 Pod 数量不能代表高可用。
- 容量要同时考虑服务、线程池、连接池、数据库、消息和第三方配额。
- 超时、重试、熔断、限流必须有统一预算，避免流量乘法放大。
- 未经真实故障演练的高可用设计只是假设。
- 本地 smoke test 已验证双实例轮询和 Nacos 宕机后的运行中缓存调用。

## 第十三篇：综合项目验收

综合验收资产位于 `capstone/`。

启动 Nacos、两个 User Service、Order Service 和 Gateway 后执行：

```powershell
.\capstone\scripts\capstone-smoke.ps1 `
  -GatewayBase http://127.0.0.1:18080 `
  -Samples 8
```

脚本验证：

- Gateway、Order 和两个 User Service 健康；
- Gateway → Order → User 调用；
- 双实例负载均衡；
- 静态与动态路由；
- Nacos 状态；
- 可选 Traffic Lab、Stream Lab、Span Collector 状态。

验收矩阵见 `capstone/acceptance-matrix.md`，最近一次结果见 `capstone/capstone-result.json`。

全系列完成后仍需在真实 Kubernetes、三节点中间件和跨可用区环境中继续验证生产高可用与灾备能力。