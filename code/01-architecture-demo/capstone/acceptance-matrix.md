# 综合项目验收矩阵

| 篇 | 能力 | 验收证据 |
| --- | --- | --- |
| 01 | 微服务全景与基础调用链 | Gateway → Order → Feign → User 联调 |
| 02 | Nacos 注册发现 | 双实例注册、上下线、分组、集群、缓存 |
| 03 | Nacos Config | 配置导入、刷新、快照、非法配置保护 |
| 04 | Gateway 动态路由 | 静态/动态路由、Nacos 持久化、热刷新 |
| 05 | OpenFeign | 动态代理、Header、ErrorDecoder、重试、超时 |
| 06 | LoadBalancer | 轮询、随机、加权、缓存窗口 |
| 07 | 流量治理 | Sentinel 限流/熔断，Resilience4j 半开/舱壁/重试 |
| 08 | Seata | TCC 全局提交、余额不足回滚、业务异常回滚 |
| 09 | Stream/Kafka | 双消费组、幂等、3 次重试、DLQ |
| 10 | 可观测性 | Prometheus、3 Span Trace、Trace ID 日志 |
| 11 | 容器/K8s | Dockerfile、Compose、12 个 K8s YAML、探针 |
| 12 | 生产架构/演练 | smoke test、Nacos DOWN 缓存调用、故障矩阵 |
| 13 | 综合验收 | capstone smoke、架构评审和最终清单 |

## 必须通过

- 全工程 Maven 构建
- 核心服务健康检查
- Gateway → Order → User 调用
- 双 User 实例负载均衡
- Gateway 静态/动态路由
- Nacos 状态检查
- 告警、日志和 Trace 入口

## 环境限制

- Docker/Kubernetes 实机部署未验证
- 三节点 Nacos、数据库主从、Kafka/Seata 集群和区域故障未验证
- 可选 lab 未启动时标记为 UNAVAILABLE，不计入核心成功