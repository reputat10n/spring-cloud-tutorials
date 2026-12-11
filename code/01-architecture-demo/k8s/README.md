# Kubernetes 部署示例

## 前置条件

- Java 21 与 Maven
- Docker 或兼容的镜像构建工具
- Kubernetes 1.25+
- NGINX Ingress Controller
- metrics-server（HPA 需要）

## 1. 编译业务 JAR

```bash
mvn -B -DskipTests clean package
```

## 2. 构建镜像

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

如果使用远程 Kubernetes，需要先把镜像推送到镜像仓库，并替换 `k8s/*.yaml` 中的 `image`。

## 3. 部署

```bash
kubectl apply -k k8s
kubectl -n spring-cloud-demo get pods,svc,ingress,hpa,pdb
```

配置本地域名：

```text
gateway.local -> Ingress Controller 地址
```

## 4. 验证

```bash
curl http://gateway.local/api/users/1
curl http://gateway.local/api/orders/1001
```

健康检查：

```bash
kubectl -n spring-cloud-demo exec deploy/user-service -- \
  wget -qO- http://127.0.0.1:8081/actuator/health/readiness
```

## 5. 清理

```bash
kubectl delete -k k8s
```

Secret 中的 Token 仅为示例，生产环境必须由外部 Secret 管理系统注入。