# Spring Cloud / Spring Cloud Alibaba 教程

本目录用于按工程化路线逐篇完成 Spring Cloud / Spring Cloud Alibaba 学习教程。

教程主线：

```text
Spring Boot
  + Spring Cloud
  + Spring Cloud Alibaba
  + Nacos
```

学习重点不是单独记忆组件 API，而是理解：

- 微服务从搭建、运行、治理到生产部署的完整过程；
- 组件之间的关系、边界和适用场景；
- 自动配置、核心源码与请求调用链；
- 完整可运行代码；
- 版本兼容、高可用、监控和故障排查。

## 当前版本基线

| 项目 | 版本 |
| --- | --- |
| Java | 21 |
| Spring Boot | 3.5.0 |
| Spring Cloud | 2025.0.0 |
| Spring Cloud Alibaba | 2025.0.0.0 |
| Nacos Server（本地示例） | 3.3.0 |

> 正式项目必须重新核对 Spring Boot、Spring Cloud、Spring Cloud Alibaba 和 Nacos 的官方兼容矩阵。

## 教程目录

| 序号 | 教程 | 状态 |
| --- | --- | --- |
| 00 | [Spring Cloud 整体架构与生态全景](00-Spring%20Cloud整体架构与生态全景.md) | 已完成 |
| 01 | [最小微服务工程搭建](01-最小微服务工程搭建.md) | 已完成 |
| 02 | [Nacos 注册发现与服务治理](02-Nacos注册发现与服务治理.md) | 已完成 |
| 03 | [配置中心与动态配置](03-配置中心与动态配置.md) | 已完成 |
| 04 | [Spring Cloud Gateway 与动态路由](04-Spring%20Cloud%20Gateway与动态路由.md) | 已完成 |
| 05 | [OpenFeign 服务调用](05-OpenFeign服务调用.md) | 已完成 |
| 06 | [LoadBalancer 负载均衡](06-LoadBalancer负载均衡.md) | 已完成 |
| 07 | [Sentinel 与 Resilience4j 流量治理](07-Sentinel与Resilience4j流量治理.md) | 已完成 |
| 08 | [Seata 分布式事务](08-Seata分布式事务.md) | 已完成 |
| 09 | [Spring Cloud Stream 与消息通信](09-Spring%20Cloud%20Stream与消息通信.md) | 已完成 |
| 10 | [微服务可观测性](10-微服务可观测性.md) | 已完成 |
| 11 | [微服务容器化与 Kubernetes 部署](11-微服务容器化与Kubernetes部署.md) | 已完成（静态部署验证） |
| 12 | [微服务生产架构与故障演练](12-微服务生产架构与故障演练.md) | 已完成（本地故障演练） |
| 13 | [综合项目实战与验收](13-综合项目实战与验收.md) | 已完成 |

> 第 0 篇是纯架构导览，不包含工程代码；第 1 篇开始按以下结构展开。

## 每篇教程的标准结构

1. 背景与定位；
2. 核心原理；
3. 与其他组件对比；
4. 集成与配置；
5. 完整代码实战；
6. 底层源码分析；
7. 生产环境实践；
8. 常见问题与故障排查；
9. 动手练习与验收标准。

## 配套代码

- 第 0 篇为纯架构说明，无配套代码；第 1 篇开始使用 `code/01-architecture-demo`
- 第二篇新增实验模块：`code/01-architecture-demo/discovery-lab`
- 第三篇新增实验模块：`code/01-architecture-demo/config-lab`
- 第四篇扩展模块与示例配置：`code/01-architecture-demo/gateway-service`
- 第五篇扩展模块：`code/01-architecture-demo/order-service` + `code/01-architecture-demo/user-service`
- 第六篇新增实验模块：`code/01-architecture-demo/loadbalancer-lab`
- 第七篇新增实验模块：`code/01-architecture-demo/traffic-lab`
- 第八篇新增实验模块：`code/01-architecture-demo/seata-order-service` + `seata-account-service`
- 第九篇新增实验模块：`code/01-architecture-demo/stream-lab`
- 第十篇新增实验模块：`code/01-architecture-demo/observability-collector`，并扩展 `order-service`、`user-service`
- 第十一篇新增部署资产：`code/01-architecture-demo/Dockerfile`、`docker-compose.yml`、`k8s/`
- 第十二篇新增生产资产：`code/01-architecture-demo/production/`
- 第十三篇新增综合验收资产：`code/01-architecture-demo/capstone/`

第 1 篇示例演示：

```text
Gateway -> Order Service -> OpenFeign -> LoadBalancer -> User Service
                         \-> Nacos Discovery <-/
```

该示例已通过：

```bash
mvn -B -DskipTests clean package
```

并完成了 Nacos Server 3.3.0 本地端到端联调：

- 两个用户服务实例成功注册到 Nacos；
- Gateway 通过 `lb://user-service` 路由成功；
- 连续请求在 `8081` 和 `8083` 之间轮询；
- Order Service 通过 OpenFeign 成功调用 User Service；
- 停止一个用户实例后，请求最终收敛到存活实例；
- 观察到短暂的实例缓存窗口，以及当前 Nacos Client `3.0.3` 在 Windows 关闭阶段的已知 NPE 日志。

第二篇还验证了：

- 临时实例在客户端停止后从实例列表消失；
- 持久化实例可跨客户端重启保留，但缺少健康检查时会保持不健康并被 DiscoveryClient 过滤；
- LAB_GROUP 与默认分组相互隔离；
- DEFAULT 与 SH 集群过滤结果符合预期；
- Nacos 停止后，serverStatus=DOWN，但已缓存的实例仍可被查询。

第三篇还验证了：

- Nacos Config 可通过 `spring.config.import` 加载；
- `@RefreshScope` 与 `@ConfigurationProperties` 可完成动态刷新；
- 服务端故障时运行中实例使用缓存，重启时使用本地快照；
- 删除配置、非法配置和回滚行为符合实验预期。

第四篇还验证了：

- Gateway 静态路由和 Nacos 动态路由可以同时生效；
- 动态路由发布后会立即刷新 Route 缓存并通过 `lb://` 转发；
- 从 Nacos 外部发布路由可触发 Listener 热更新；
- 动态路由可跨 Gateway 重启持久恢复；
- 非法路由 JSON 会保留上一版本；
- Nacos 故障时已加载路由仍可运行，但无法持久化新路由；冷启动无法加载动态路由，恢复后可重载并重新注册 Listener。

第五篇还验证了：

- `@FeignClient` 由 JDK 动态代理创建；
- RequestInterceptor 可传播 Trace ID、Tenant ID 和实验标记；
- ErrorDecoder 可区分 500 业务错误与 503 可重试错误；
- 有界 Retryer 在两次 503 后第三次调用成功；
- 读取超时会被重试放大，800ms 超时在实际链路中形成约 2.9s 总耗时；
- 两个 User Service 实例经 Feign + LoadBalancer 轮询调用。

第六篇还验证了：

- 默认 `RoundRobinLoadBalancer` 在两个实例间均匀轮询；
- `RandomLoadBalancer` 在 50 次实验中产生 27/23 的分布；
- 自定义加权随机策略在权重 1:3 下产生 22/78 的分布；
- `CachingServiceInstanceListSupplier` 在 3s TTL 下表现出实例下线缓存窗口；
- 实例重新上线后会经过 Nacos Discovery 和 LoadBalancer 缓存刷新重新参与选择。

第七篇还验证了：

- Sentinel QPS=2 时，10 次快速调用中 2 次通过、8 次被拦截；
- Sentinel 异常比例熔断在连续异常后打开并返回 429；
- Resilience4j 熔断器在 4 次失败后进入 OPEN，等待 5 秒后半开并恢复 CLOSED；
- Resilience4j RateLimiter 每秒 2 个许可，6 次调用中 4 次被拒绝；
- Resilience4j Bulkhead 最大并发 2，6 个并发任务中 4 个被隔离；
- Resilience4j Retry 前两次失败后第三次成功，最大尝试次数为 3。

第八篇还验证了：

- Seata Server 2.5.0 TC 与两个 TCC RM 成功完成全局提交；
- 账户余额不足时订单 TCC Try 被全局 Cancel，订单数量不增加；
- 扣款成功后主动抛业务异常时，订单和账户同时回滚；
- 账户冻结余额在 Cancel 后恢复为 0；
- TCC 日志保留 PREPARED、COMMITTED、ROLLED_BACK 状态用于幂等和防悬挂。

第九篇还验证了：

- Kafka `order-events` Topic 创建为 3 个分区；
- 同一消息被订单处理组和审计组分别消费；
- 同一 eventId 重放后，幂等表仍只保留每个消费者一条记录；
- 失败消息重试 3 次后进入 `order-events-dlq`；
- DLQ 保留原始 Kafka key、JSON payload、partition 和 offset。

第十篇还验证了：

- Prometheus Endpoint 暴露 HTTP 指标和自定义业务 Counter；
- Order → User 调用生成同一 Trace ID 下的 3 个 Span；
- 自定义 Observation Span 正确位于 Order 和 User HTTP Span 之间；
- B3 和 W3C `traceparent` 成功跨 Feign 传播；
- 两个服务的日志均携带相同 Trace ID 和各自 Span ID。

第十一篇还验证了：

- 全工程 JAR 构建通过；
- 12 个 Kubernetes YAML 和 Docker Compose YAML 通过语法解析；
- Spring Boot liveness/readiness 探针端点本地返回 UP；
- 完成非 root 镜像、优雅停机、资源限制、Probes、HPA、PDB、Ingress 和 Kustomize 配置；
- 当前环境无 Docker CLI/Engine 和 Kubernetes 集群，镜像构建、Compose 启动与 kubectl apply 尚未实机验证。

第十二篇还验证了：

- Gateway、Order、两个 User Service 的健康基线全部为 UP；
- Gateway → Order → User 连续 8 次调用在 8081/8083 两个实例间轮询；
- Nacos 停止后 serverStatus=DOWN，但已有调用仍可使用缓存实例完成；
- 新增 production smoke-test、实例故障演练脚本、故障矩阵和上线验收清单；
- 生产容量、超时预算、故障域、发布回滚和混沌演练流程已形成文档化闭环。

第十三篇最终验收：

- Capstone Smoke Test 核心四服务全部 UP；
- Gateway → Order → User 连续 8 次调用在 8081/8083 间轮询；
- 静态路由、Nacos 动态路由和 LoadBalancer 同时生效；
- 第 0 篇 + 13 篇能力矩阵、最终架构评审和生产边界清单已完成；
- 全系列 14 篇教程（第 0 篇 + 第 1-13 篇）与配套资产已完成。

当前交付环境未安装 Docker，因此 `docker-compose.yml` 的容器启动方式尚未实机验证；Nacos 官方发行包联调已完成。

## 推荐阅读方式

1. 先阅读文章中的架构图和调用链；
2. 启动配套工程并完成文章中列出的验证步骤；
3. 阅读关键源码入口，结合实际 Bean 和日志理解自动配置；
4. 完成动手练习；
5. 按照每篇末尾的验收标准检查学习结果。

## 学习进度

详细进度见 [学习进度表.md](学习进度表.md)。
