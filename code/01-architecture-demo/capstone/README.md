# Spring Cloud 综合项目实战

## 目标

把前 12 篇能力汇总为一个可验收的微服务项目：

- Gateway 统一入口
- Nacos 注册发现和配置中心
- OpenFeign + LoadBalancer
- Sentinel/Resilience4j 流量治理
- Kafka 异步消息
- Seata TCC 分布式事务
- Prometheus/Zipkin/日志可观测性
- Docker/Kubernetes 部署资产
- 生产故障矩阵与验收清单

## 综合调用链

```text
Client
  -> Gateway
      -> Order Service
          -> OpenFeign
          -> LoadBalancer
              -> User Service 8081 / 8083
```

异步链路：

```text
Order Event -> Kafka -> order-processing-group / order-audit-group
```

事务链路：

```text
Seata Order TCC -> Seata Account TCC
```

观测链路：

```text
HTTP / Feign / Observation -> Trace -> Collector
Metrics -> Prometheus
Logs -> Trace ID
```

## 最终验收脚本

要求核心服务已启动：

```powershell
.\capstone\scripts\capstone-smoke.ps1 `
  -GatewayBase http://127.0.0.1:18080 `
  -Samples 8
```

脚本同时检测可选组件：

- traffic-lab
- stream-lab
- span collector

可选组件为 `UNAVAILABLE` 不一定表示核心失败，但必须在最终验收说明中标记。

## 推荐启动顺序

1. Nacos
2. User Service 8081 / 8083
3. Order Service 8082
4. Gateway 18080
5. Kafka + Stream Lab（按需）
6. Seata TC + Seata Order/Account（按需）
7. Traffic Lab（按需）
8. Observability Collector（按需）

## 最终验收文档

- `acceptance-matrix.md`
- `../production/fault-matrix.md`
- `../production/acceptance-checklist.md`