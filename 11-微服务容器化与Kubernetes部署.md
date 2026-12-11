# 第 11 篇：微服务容器化与 Kubernetes 部署

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：从可运行 JAR 到容器镜像，再到 Deployment、Service、Ingress、探针、HPA 与滚动发布  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Docker、Kubernetes 1.25+、Nacos Server 3.3.0  
> **配套代码**：[code/01-architecture-demo](code/01-architecture-demo/)（新增 Dockerfile、docker-compose.yml 与 k8s 清单）  
> **完成日期**：2026-12-10  
> **作者**：zhouzj

---

## 0. 本篇目标

前九篇完成了微服务功能，第十篇完成可观测性。本篇解决最后一个运行环境问题：

> **如何把 Spring Cloud 多服务稳定地部署到容器和 Kubernetes？**

学完本篇应该能够回答：

1. 为什么镜像需要非 root 用户和固定工作目录？
2. JVM 在容器中如何正确识别内存限制？
3. Dockerfile 如何选择基础镜像和 JVM 参数？
4. Docker Compose 如何编排 Nacos 与业务服务？
5. Deployment、Service、Ingress 分别负责什么？
6. ConfigMap 与 Secret 如何注入配置？
7. Startup、Readiness、Liveness 探针有什么区别？
8. 为什么优雅停机需要 preStop、readiness 和宽限期配合？
9. Kubernetes 滚动发布如何避免流量进入未就绪实例？
10. HPA 和 PDB 如何提高弹性与可用性？

本篇交付：

```text
Dockerfile
.dockerignore
docker-compose.yml
k8s/
  namespace.yaml
  configmap.yaml
  secret.yaml
  nacos.yaml
  observability-collector.yaml
  user-service.yaml
  order-service.yaml
  gateway-service.yaml
  ingress.yaml
  hpa.yaml
  pdb.yaml
  kustomization.yaml
  README.md
```

---

## 1. 从 JAR 到容器

直接运行：

```bash
java -jar order-service-1.0.0.jar
```

问题：

- 依赖宿主机 Java；
- 环境不一致；
- 无法声明资源限制；
- 扩缩容和滚动发布困难；
- 与 Nacos、Gateway、监控系统编排复杂。

容器镜像应满足：

- 可重复构建；
- 非 root 运行；
- 配置外置；
- 日志输出到 stdout/stderr；
- 应用尽量无状态；
- 支持健康检查和优雅停机；
- 版本可追踪。

配置不应打进镜像。同一镜像通过环境变量、ConfigMap、Secret、启动参数和 Nacos Config 适配不同环境。

---

## 2. Dockerfile 设计

### 2.1 基础镜像

```dockerfile
FROM eclipse-temurin:21-jre
```

生产运行镜像只需要 JRE，不需要 Maven、源码和测试工具。

### 2.2 非 root 用户

```dockerfile
RUN groupadd --gid 10001 app \
    && useradd --uid 10001 --gid app --shell /usr/sbin/nologin app

USER 10001
```

降低容器逃逸和文件写入风险。

### 2.3 固定目录

```dockerfile
WORKDIR /app
COPY ${JAR_FILE} /app/app.jar
```

### 2.4 容器内存

```dockerfile
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC"
```

要点：

- 使用 `MaxRAMPercentage` 让 JVM 读取容器 Memory Limit；
- 不要写死不适合容器的 `-Xmx`；
- 为 Metaspace、线程栈、Direct Buffer、Code Cache 留空间；
- 75% 是示例值，需要压测校准。

### 2.5 入口

```dockerfile
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

Token、密码和环境参数通过 Secret/ConfigMap 注入。

### 2.6 构建命令

```bash
docker build \
  --build-arg JAR_FILE=order-service/target/order-service-1.0.0.jar \
  -t spring-cloud-demo/order-service:1.0.0 .
```

生产镜像应使用不可变版本，不使用长期漂浮的 `latest`。

---

## 3. Docker Compose 本地编排

服务拓扑：

```text
Nacos
  +-- User Service
  +-- Order Service
  +-- Gateway
  +-- Observability Collector
```

关键环境变量：

```yaml
environment:
  SERVER_PORT: "8082"
  NACOS_SERVER_ADDR: nacos:8848
  MANAGEMENT_ZIPKIN_TRACING_ENDPOINT: http://observability-collector:9411/api/v2/spans
```

Compose 内使用服务名 DNS：

```text
nacos:8848
observability-collector:9411
```

启动：

```bash
mvn -B -DskipTests clean package
docker compose up --build
```

`depends_on` 只控制启动顺序，不保证依赖已经完全可用。应用仍需要超时、重试和启动容错。

本次环境没有 Docker CLI/Engine，因此 Compose 只完成 YAML 解析和配置审查，未实机启动。

---

## 4. Kubernetes 核心对象

### 4.1 Deployment

负责 Pod 副本、滚动更新、自愈和回滚。

本实验：

```text
user-service   2 replicas
order-service  2 replicas
gateway        2 replicas
nacos          1 replica
collector      1 replica
```

Nacos 生产环境必须多副本高可用，示例的 1 副本只用于学习。

### 4.2 Service

为 Pod 提供稳定 DNS：

```text
user-service:8081
order-service:8082
gateway-service:8080
nacos:8848
observability-collector:9411
```

### 4.3 Ingress

```yaml
host: gateway.local
path: /
backend: gateway-service:8080
```

流量：

```text
Client
  -> NGINX Ingress
  -> gateway-service
  -> user-service / order-service
```

### 4.4 Kustomize

```yaml
resources:
  - namespace.yaml
  - configmap.yaml
  - secret.yaml
  - nacos.yaml
  - observability-collector.yaml
  - user-service.yaml
  - order-service.yaml
  - gateway-service.yaml
  - ingress.yaml
  - hpa.yaml
  - pdb.yaml
```

部署：

```bash
kubectl apply -k k8s
```

---

## 5. ConfigMap 与 Secret

ConfigMap 示例：

```yaml
data:
  NACOS_SERVER_ADDR: nacos:8848
  MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED: "true"
  MANAGEMENT_TRACING_SAMPLING_PROBABILITY: "0.2"
  JAVA_TOOL_OPTIONS: "-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC"
```

Secret 示例：

```yaml
data:
  GATEWAY_ADMIN_TOKEN: Y2hhbmdlLW1l
```

注意：

- Kubernetes Secret 默认只是 Base64 编码，不是加密；
- 真实密钥不能提交 Git；
- 使用 External Secrets、Sealed Secrets、云 KMS 或 Secret Manager；
- 通过 RBAC 限制 Secret 读取；
- 优先挂载文件，减少环境变量泄漏面。

修改 ConfigMap 的环境变量不会更新已运行 Pod，需要滚动重启。

---

## 6. Kubernetes 探针

### 6.1 Startup

判断应用是否完成首次启动，避免 Liveness 误杀慢启动 Pod。

```yaml
startupProbe:
  httpGet:
    path: /actuator/health/liveness
    port: http
  periodSeconds: 5
  failureThreshold: 30
```

### 6.2 Readiness

判断是否可以接流量。失败时 Endpoint 移除 Pod，但不重启。

```yaml
readinessProbe:
  httpGet:
    path: /actuator/health/readiness
    port: http
  periodSeconds: 5
  failureThreshold: 3
```

### 6.3 Liveness

判断进程是否不可恢复，需要重启。

```yaml
livenessProbe:
  httpGet:
    path: /actuator/health/liveness
    port: http
  periodSeconds: 10
  failureThreshold: 3
```

Liveness 不应把短暂下游故障当作进程死亡，否则会引发全量重启风暴。

### 6.4 Spring Boot 配置

```yaml
management:
  endpoint:
    health:
      probes:
        enabled: true
```

本地实测：

```text
GET /actuator/health/liveness  -> {"status":"UP"}
GET /actuator/health/readiness -> {"status":"UP"}
```

---

## 7. 优雅停机

时序：

```text
Pod 删除
  -> Endpoint 开始移除
  -> preStop sleep 10s
  -> SIGTERM
  -> Spring 停止接收新请求
  -> 等待运行中请求完成
  -> 进程退出
```

Spring 配置：

```yaml
server:
  shutdown: graceful

spring:
  lifecycle:
    timeout-per-shutdown-phase: 30s
```

Kubernetes 配置：

```yaml
terminationGracePeriodSeconds: 45
lifecycle:
  preStop:
    exec:
      command: ["sh", "-c", "sleep 10"]
```

缺一不可：

- 只有 SIGTERM：Endpoint 传播期间可能仍收到流量；
- 只有 preStop：应用不一定优雅停止；
- 只有 Spring graceful：宽限期过短仍会被 SIGKILL；
- 只有 readiness：已进入的请求仍需完成。

---

## 8. 资源与 JVM

Requests 决定调度：

```yaml
requests:
  cpu: 250m
  memory: 512Mi
```

Limits 决定上限：

```yaml
limits:
  cpu: "1"
  memory: 1Gi
```

风险：

- CPU 过低：启动慢、GC 慢、探针超时；
- Memory 超限：OOMKilled；
- Heap 设得过大：忽略非堆内存；
- Heap 设得过小：频繁 GC。

不同服务需要独立压测和资源画像。

---
## 9. 滚动发布

Deployment 配置：

```yaml
strategy:
  rollingUpdate:
    maxSurge: 1
    maxUnavailable: 0
```

表示：

- 先创建一个新 Pod；
- 新 Pod Readiness 成功后；
- 才删除旧 Pod；
- 保证可用副本不下降。

完整前提：

- Readiness 正确；
- 新版本能处理旧版本请求；
- 配置兼容；
- 不依赖本地状态；
- 数据库变更向前/向后兼容。

### 9.1 回滚

```bash
kubectl -n spring-cloud-demo rollout undo deployment/order-service
```

必须保留历史 ReplicaSet 和镜像版本。

### 9.2 发布观察

```bash
kubectl -n spring-cloud-demo rollout status deployment/order-service
kubectl -n spring-cloud-demo get pods -w
```

---

## 10. HPA 与 PDB

### 10.1 HPA

`hpa.yaml` 使用 CPU：

```yaml
minReplicas: 2
maxReplicas: 6
averageUtilization: 70
```

需要 metrics-server。

HPA 的局限：

- CPU 不代表业务负载；
- JVM 冷启动慢；
- 扩容不能瞬间完成；
- 下游容量可能才是瓶颈；
- 高频抖动需要 stabilization window。

### 10.2 PDB

```yaml
minAvailable: 1
```

节点维护或自愿驱逐时，保证至少一个 Pod 可用。

PDB 只约束自愿驱逐，不保证节点突然宕机时仍有副本。

### 10.3 Pod 反亲和

生产建议为关键服务配置：

- 跨节点反亲和；
- topologySpreadConstraints；
- 多可用区部署。

本示例未强制反亲和，避免在没有多节点集群时阻塞调度。

---

## 11. 镜像构建与部署步骤

### 11.1 编译

```bash
mvn -B -DskipTests clean package
```

### 11.2 构建镜像

```bash
docker build --build-arg JAR_FILE=user-service/target/user-service-1.0.0.jar \
  -t spring-cloud-demo/user-service:1.0.0 .

docker build --build-arg JAR_FILE=order-service/target/order-service-1.0.0.jar \
  -t spring-cloud-demo/order-service:1.0.0 .

docker build --build-arg JAR_FILE=gateway-service/target/gateway-service-1.0.0.jar \
  -t spring-cloud-demo/gateway-service:1.0.0 .

docker build --build-arg JAR_FILE=observability-collector/target/observability-collector-1.0.0.jar \
  -t spring-cloud-demo/observability-collector:1.0.0 .
```

远程集群需要推送镜像仓库并修改 YAML 的 `image`。

### 11.3 部署

```bash
kubectl apply -k k8s
kubectl -n spring-cloud-demo get pods,svc,ingress,hpa,pdb
```

### 11.4 验证

```bash
curl http://gateway.local/api/users/1
curl http://gateway.local/api/orders/1001
```

---

## 12. 本次验证结果与限制

### 12.1 已完成

- 全工程 Maven 构建通过；
- 12 个 Kubernetes YAML 通过解析；
- Docker Compose YAML 通过解析；
- 本地 `/actuator/health/liveness` 返回 `UP`；
- 本地 `/actuator/health/readiness` 返回 `UP`；
- Deployment 已配置 Startup/Readiness/Liveness；
- 配置了 preStop 和 Spring graceful shutdown；
- 配置了 Resource Requests/Limits；
- 配置了 HPA、PDB、Ingress 和 Kustomize。

### 12.2 未完成

当前机器没有：

- Docker CLI/Engine；
- kubectl；
- Kubernetes 集群；
- Helm；
- kind/minikube。

因此以下步骤未实机验证：

```text
docker build
docker compose up
kubectl apply -k k8s
kubectl rollout
HPA 扩容
PDB 驱逐
Ingress 外部访问
```

本文不会把静态 YAML 解析描述成“Kubernetes 部署成功”。

---

## 13. 生产环境实践

### 13.1 镜像供应链

- 固定基础镜像 digest；
- 扫描 CVE；
- 生成 SBOM；
- 镜像签名；
- 只允许可信仓库；
- 禁止 latest；
- 记录 Git Commit。

### 13.2 配置管理

- ConfigMap 版本化；
- Secret 外部管理；
- 配置变更走发布流程；
- Nacos Config 与 K8s ConfigMap 明确边界；
- 避免两份配置同时覆盖同一属性。

### 13.3 网络

- NetworkPolicy；
- Service Mesh mTLS；
- Ingress/WAF；
- 内部服务不暴露公网；
- Gateway 只开放必要路径。

### 13.4 高可用

- 多副本；
- 跨节点/可用区；
- 反亲和或拓扑分布；
- PDB；
- 优雅下线；
- 配置中心和数据库高可用。

### 13.5 发布策略

- Rolling Update；
- Canary；
- Blue/Green；
- 小流量验证；
- SLO 检查；
- 自动/人工回滚。

---

## 14. 常见故障排查

### 14.1 Pod CrashLoopBackOff

检查：

- 启动日志；
- JVM 内存；
- ConfigMap/Secret；
- Nacos 地址；
- Liveness 是否误杀；
- OOMKilled；
- 权限和只读文件系统。

### 14.2 Pod Running 但 Service 无流量

检查：

- readiness；
- Service selector；
- targetPort；
- Endpoint；
- NetworkPolicy；
- Ingress backend。

### 14.3 503

检查：

- 是否有 Ready Endpoint；
- 容器端口；
- Service targetPort；
- Gateway 与 Service 名称；
- Nacos 注册地址；
- Ingress Controller。

### 14.4 更新期间出现短暂错误

检查：

- maxUnavailable；
- readiness；
- preStop；
- terminationGracePeriod；
- Spring graceful；
- 下游连接复用；
- 配置兼容。

### 14.5 OOMKilled

检查：

- Memory Limit；
- MaxRAMPercentage；
- Metaspace；
- Direct Buffer；
- 线程数；
- Native Memory；
- Heap Dump 和 GC 日志。

### 14.6 HPA 不扩容

检查：

- metrics-server；
- requests 是否设置；
- CPU 指标；
- HPA 事件；
- 最大副本；
- 调度资源是否足够。

---

## 15. 动手练习

### 练习 1：分层镜像

把 Dockerfile 改为 Spring Boot Layered Jar，比较构建时间和镜像层复用。

### 练习 2：配置外部化

把全部环境差异移到 ConfigMap/Secret，确保同一镜像能在 dev/test 运行。

### 练习 3：探针调优

模拟慢启动和下游故障，调整 Startup/Readiness/Liveness 参数，避免误杀。

### 练习 4：滚动发布

修改镜像版本，观察 Deployment 如何逐个替换 Pod，并验证请求不中断。

### 练习 5：优雅停机

在持续压测下删除 Pod，验证 preStop、readiness 和 grace period 的效果。

### 练习 6：HPA

使用压测工具提高 CPU，观察 HPA 扩容和缩容 stabilization window。

### 练习 7：NetworkPolicy

只允许 Gateway 访问 User/Order，只允许同 Namespace 访问 Nacos。

---

## 16. 本篇结论

必须记住：

1. **镜像是不可变交付物，配置必须外置。**
2. **生产容器应使用非 root 用户并限制资源。**
3. **JVM 应通过容器内存比例而不是写死大 Heap。**
4. **Deployment 管副本和发布，Service 管稳定访问，Ingress 管入口。**
5. **ConfigMap 管非敏感配置，Secret 管敏感信息但需要额外加密治理。**
6. **Startup、Readiness、Liveness 的职责不同，不能互相替代。**
7. **优雅停机需要 Endpoint、preStop、SIGTERM、Spring graceful 和宽限期共同配合。**
8. **滚动发布依赖正确探针和向后兼容。**
9. **HPA 和 PDB 提升弹性与可用性，但不能修复应用自身缺陷。**
10. **未在真实集群中验证的部署清单只能算静态交付物。**

下一篇将进入：

> **《12 微服务生产架构与故障演练》**

重点讨论：

- 多可用区、高可用和容量规划；
- 超时、重试、熔断、限流组合；
- 注册中心、配置中心、消息和数据库故障；
- 灰度、回滚和应急预案；
- 混沌工程与故障演练；
- 生产验收清单。

---

## 参考资料

- [Spring Boot Container Images](https://docs.spring.io/spring-boot/reference/packaging/container-images/index.html)
- [Dockerfile 官方文档](https://docs.docker.com/reference/dockerfile/)
- [Docker Compose 官方文档](https://docs.docker.com/compose/)
- [Kubernetes 官方文档](https://kubernetes.io/docs/)
- [Kubernetes Probes](https://kubernetes.io/docs/tasks/configure-pod-container/configure-liveness-readiness-startup-probes/)
- [Kubernetes HPA](https://kubernetes.io/docs/tasks/run-application/horizontal-pod-autoscale/)
- [Kubernetes PDB](https://kubernetes.io/docs/tasks/run-application/configure-pdb/)
- [Kustomize 官方文档](https://kubectl.docs.kubernetes.io/guides/introduction/kustomize/)
- [Nacos Docker 部署](https://nacos.io/docs/latest/quickstart/quick-start-docker/)

> **版本提示**：本文基于 2026-12-10 的本地环境完成 JAR 构建、YAML 解析和 Actuator 探针验证。当前机器没有 Docker CLI/Engine 和 Kubernetes 集群，因此镜像构建、Compose 启动、kubectl 部署、HPA/PDB 和 Ingress 均未实机验证。正式部署前必须在目标集群重跑全部验收项。