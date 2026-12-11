# 第 09 篇：Spring Cloud Stream 与消息通信

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：理解 Binder、Function、Binding、Consumer Group、分区、消息幂等、重试和死信队列  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Spring Cloud Stream 4.3.0、Apache Kafka 3.9.1  
> **配套代码**：[code/01-architecture-demo/stream-lab](code/01-architecture-demo/stream-lab/)  
> **完成日期**：2026-12-10  
> **作者**：zhouzj

---

## 0. 本篇目标

前八篇主要围绕同步调用与事务一致。本篇进入异步消息通信：

> **服务之间如何通过消息解耦，并正确处理重复、失败、顺序和积压？**

学完本篇应该能够回答：

1. 同步 Feign 调用与异步消息的边界是什么？
2. Spring Cloud Stream 的 Binder、Binding、Destination 分别是什么？
3. Function 模型如何替代旧版 `@StreamListener`？
4. `StreamBridge` 如何动态发送消息？
5. Kafka 的 Topic、Partition、Consumer Group 如何映射到 Stream？
6. 为什么消息系统通常只能保证 At-Least-Once？
7. 消费幂等如何实现？
8. 消息 key 与分区如何影响顺序？
9. Binder 重试和死信队列如何工作？
10. 生产环境如何治理积压、毒消息、重复消费和顺序问题？

本篇使用真实 Kafka 3.9.1 Binder，验证：

- 一个 Topic 两个消费者组；
- 消息发送与反序列化；
- 同一事件重复投递的幂等消费；
- 失败消息 3 次重试后进入 DLQ；
- Topic 的 3 个分区。

---

## 1. 同步调用与异步消息

### 1.1 同步调用

```text
Order Service
  -> Feign
  -> Inventory Service
  -> 等待返回
```

特点：

- 调用方等待结果；
- 链路简单；
- 强时序；
- 下游故障会直接影响当前请求；
- 服务之间耦合时间和可用性。

### 1.2 异步消息

```text
Order Service
  -> Kafka Topic
  -> Inventory Consumer
  -> Notification Consumer
```

特点：

- 生产者和消费者解耦；
- 可削峰填谷；
- 消费者可独立扩缩容；
- 失败可重试；
- 最终一致；
- 引入消息重复、顺序、积压和运维复杂度。

### 1.3 不是所有场景都适合消息

适合：

- 订单创建后的库存预占事件；
- 通知；
- 审计；
- 日志和指标；
- 长流程异步编排；
- 峰值削峰。

不适合直接替换：

- 必须立即返回结果的查询；
- 强一致写事务；
- 用户正在等待的业务校验；
- 极低延迟且强顺序的短链路。

同步和异步不是替代关系，而是根据业务一致性、实时性和可用性共同设计。

---

## 2. Spring Cloud Stream 核心模型

### 2.1 Binder

Binder 是中间件适配层：

```text
Spring Cloud Stream Application
          |
        Binder
   /      |       \
Kafka  RabbitMQ  RocketMQ
```

业务代码只面向消息抽象，Binder 负责：

- Topic/Queue 创建；
- 序列化；
- 消费者组；
- 分区；
- Ack；
- 重试；
- 健康检查。

### 2.2 Binding

Binding 是应用与 Broker 的连接：

```text
binding name = orderEventConsumer-in-0
destination  = order-events
group        = order-processing-group
```

输入 Binding 后缀通常为：

```text
<functionName>-in-0
```

输出 Binding：

```text
<producerName>-out-0
```

### 2.3 Destination

Destination 是中间件里的逻辑消息目标：

- Kafka 中对应 Topic；
- RabbitMQ 中通常对应 Exchange/Queue 组合。

业务配置应尽量使用统一 Destination，避免代码直接依赖 Kafka Topic API。

### 2.4 Consumer Group

Kafka 中：

```text
Topic Partition 0 -> Group A Consumer 1
Topic Partition 1 -> Group A Consumer 2
Topic Partition 2 -> Group A Consumer 3
```

同一个 Group：

- 一个 Partition 同时只分配给一个消费者；
- 增加消费者可以提高并行度；
- 消费者数超过 Partition 数后，多余消费者空闲。

不同 Group：

```text
order-processing-group 消费完整消息流
order-audit-group      也消费完整消息流
```

同一条消息会被两个不同 Group 各消费一次，这是发布/订阅语义，不是重复消费故障。

### 2.5 Function 模型

当前推荐：

```java
@Bean
public Consumer<OrderEvent> orderEventConsumer() {
    return event -> process(event);
}
```

配置：

```yaml
spring:
  cloud:
    function:
      definition: orderEventConsumer
```

与旧版相比：

- 不再使用 `@StreamListener`；
- 输入/输出由函数签名推导；
- 更容易测试；
- 与 Spring Cloud Function 统一。

---

## 3. 消息生产与消费链路

### 3.1 生产链路

```text
HTTP POST /stream/orders
    |
    v
StreamBridge.send(...)
    |
    v
Producer Binding
    |
    v
MessageConverter
    |
    v
Kafka Producer
    |
    v
order-events Topic
```

### 3.2 消费链路

```text
order-events Topic
    |
    v
Kafka Consumer Group
    |
    v
MessageConverter
    |
    v
Function Consumer
    |
    v
业务处理 / 幂等校验
```

### 3.3 StreamBridge

```java
streamBridge.send(
        "orderEventProducer-out-0",
        MessageBuilder.withPayload(event)
                .setHeader(KafkaHeaders.KEY, orderId.getBytes(StandardCharsets.UTF_8))
                .build()
);
```

适合：

- 动态触发发送；
- HTTP 接口发送事件；
- 非固定 Function 输出流；
- 测试和实验。

固定业务流仍推荐 `Supplier`/`Function` 模型，便于声明式绑定。

### 3.4 序列化

本文配置：

```yaml
content-type: application/json
```

消费端根据方法参数 `OrderEvent` 反序列化。

必须核对：

- Producer 与 Consumer 的 Content-Type；
- 类字段兼容性；
- 枚举新增值；
- 时间类型；
- 框架版本。

消息 Schema 一旦发布，随意删除字段或改类型会导致旧消费者失败。

---

## 4. 消息语义

### 4.1 At-Most-Once

最多一次：

- 可能丢消息；
- 不会重复。

适合允许丢失的非关键数据。

### 4.2 At-Least-Once

至少一次：

- 不轻易丢消息；
- 可能重复。

绝大多数业务消息系统默认追求 At-Least-Once。

### 4.3 Exactly-Once

精确一次通常需要：

- 事务生产；
- 消费位点与业务结果原子提交；
- 幂等写入；
- 端到端约束。

实现成本高，不应简单宣称“用了 Kafka 就 Exactly-Once”。

### 4.4 幂等消费

本实验使用：

```sql
CREATE TABLE processed_event (
    event_id VARCHAR(64) NOT NULL,
    order_id VARCHAR(64) NOT NULL,
    consumer_name VARCHAR(64) NOT NULL,
    PRIMARY KEY (event_id, consumer_name)
);
```

处理逻辑：

```java
try {
    jdbcTemplate.update(
        "INSERT INTO processed_event (...) VALUES (?, ?, ?)",
        eventId, orderId, consumerName
    );
    return true;
} catch (DuplicateKeyException exception) {
    return false;
}
```

关键点：

- 唯一键必须来自业务事件 ID；
- 事件 ID 必须在重试时保持不变；
- 数据库唯一约束是最后防线；
- 不要用消息 offset 作为跨系统幂等键。

---

## 5. 顺序与分区

### 5.1 Kafka 顺序边界

Kafka 只保证：

```text
单个 Partition 内有序
```

不同 Partition 之间没有全局顺序。

### 5.2 消息 Key

```java
header(KafkaHeaders.KEY, orderId)
```

相同 key 默认进入同一 Partition：

```text
order-1001 -> partition 1 -> partition 1 -> partition 1
```

从而保证同一个订单的事件顺序。

不同订单可以分散到不同 Partition 并行消费。

### 5.3 分区数量

Topic：

```text
order-events: 3 partitions
```

消费并发上限通常与 Partition 数相关。

分区过多会带来：

- 元数据开销；
- Rebalance 成本；
- 文件句柄和请求开销；
- 顺序边界更多。

分区过少会限制并行度。

### 5.4 消费者扩容

一个 Group 中：

- 消费者数 < Partition 数：部分消费者处理多个 Partition；
- 消费者数 = Partition 数：接近最大并行；
- 消费者数 > Partition 数：多余消费者空闲。

---

## 6. 重试与死信队列

### 6.1 为什么需要重试

临时错误：

- 网络抖动；
- 数据库短暂不可用；
- 下游限流；
- 锁冲突。

可以重试。

永久错误：

- 消息格式错误；
- 业务字段非法；
- 必然触发的空指针；
- 数据版本不兼容。

不应无限重试。

### 6.2 有界重试

本实验：

```yaml
spring:
  cloud:
    stream:
      bindings:
        orderEventConsumer-in-0:
          consumer:
            max-attempts: 3
```

失败消息会尝试 3 次，然后进入错误处理。

### 6.3 死信队列

配置：

```yaml
spring:
  cloud:
    stream:
      kafka:
        bindings:
          orderEventConsumer-in-0:
            consumer:
              enable-dlq: true
              dlq-name: order-events-dlq
```

DLQ 用于保存无法处理的消息，避免无限阻塞 Partition。

### 6.4 DLQ 不是垃圾桶

生产环境必须：

- 监控 DLQ 数量；
- 保留原始消息；
- 记录异常原因和重试次数；
- 支持人工重放；
- 防止 DLQ 自身无限积压；
- 区分业务毒消息与基础设施故障。

### 6.5 毒消息

如果永久错误消息不进入 DLQ，它会一直阻塞当前 Partition 后续消息。

因此必须设计：

- 有限重试；
- 错误分类；
- DLQ；
- 跳过策略；
- 人工修复和重放。

---
## 7. 配套实验工程

### 7.1 架构

```text
POST /stream/orders
    |
    v
stream-lab Producer
    |
    | JSON + orderId Key
    v
Kafka Topic order-events (3 partitions)
    |
    +--> order-processing-group
    |        -> orderEventConsumer
    |
    +--> order-audit-group
             -> auditOrderConsumer
```

失败消息：

```text
orderEventConsumer 失败
  -> 重试 3 次
  -> order-events-dlq
```

### 7.2 工程结构

```text
stream-lab/
  src/main/java/com/example/stream/
    StreamLabApplication.java
    config/OrderEventConsumerConfiguration.java
    controller/StreamLabController.java
    controller/KafkaInspectionController.java
    model/OrderEvent.java
    service/OrderEventStateService.java
    service/KafkaInspectionService.java
  src/main/resources/
    application.yml
    schema.sql
```

### 7.3 依赖

```xml
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-stream</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-stream-binder-kafka</artifactId>
</dependency>
```

### 7.4 Binding 配置

```yaml
spring:
  cloud:
    function:
      definition: orderEventConsumer;auditOrderConsumer
    stream:
      default-binder: kafka
      output-bindings: orderEventProducer-out-0
      bindings:
        orderEventProducer-out-0:
          destination: order-events
          content-type: application/json
          producer:
            partition-count: 3
        orderEventConsumer-in-0:
          destination: order-events
          group: order-processing-group
          content-type: application/json
          consumer:
            max-attempts: 3
        auditOrderConsumer-in-0:
          destination: order-events
          group: order-audit-group
          content-type: application/json
```

### 7.5 Kafka Binder 配置

```yaml
spring:
  cloud:
    stream:
      kafka:
        binder:
          brokers: ${KAFKA_BROKERS:127.0.0.1:9092}
          auto-create-topics: true
        bindings:
          orderEventConsumer-in-0:
            consumer:
              enable-dlq: true
              dlq-name: order-events-dlq
```

### 7.6 消费者

```java
@Bean
public Consumer<OrderEvent> orderEventConsumer(OrderEventStateService stateService) {
    return event -> {
        if (event.fail()) {
            throw new IllegalStateException("模拟消息处理失败");
        }
        stateService.processOnce(
                event.eventId(),
                event.orderId(),
                "orderEventConsumer"
        );
    };
}
```

审计消费者使用不同 Group：

```java
@Bean
public Consumer<OrderEvent> auditOrderConsumer(OrderEventStateService stateService) {
    return event -> stateService.processOnce(
            event.eventId(),
            event.orderId(),
            "auditOrderConsumer"
    );
}
```

### 7.7 幂等表

```sql
CREATE TABLE processed_event (
    event_id VARCHAR(64) NOT NULL,
    order_id VARCHAR(64) NOT NULL,
    consumer_name VARCHAR(64) NOT NULL,
    processed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (event_id, consumer_name)
);
```

同一事件重复投递时，第二次插入触发唯一键冲突，被识别为重复消费。

### 7.8 实验接口

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| `POST` | `/stream/orders` | 发布订单事件 |
| `POST` | `/stream/replay/{eventId}` | 重放同一事件 |
| `GET` | `/stream/events/{eventId}` | 查询事件消费结果 |
| `GET` | `/stream/state` | 查询已处理记录总数 |
| `GET` | `/stream/kafka/topics` | 查看 Topic 与分区数 |
| `GET` | `/stream/kafka/dlq` | 查看 DLQ 消息 |

### 7.9 启动

标准 Kafka 环境：

```bash
KAFKA_BROKERS=127.0.0.1:9092
java -jar stream-lab/target/stream-lab-1.0.0.jar
```

本次实验环境没有预装 Kafka，因此使用源码中的 `EmbeddedKafkaRunner` 启动 Kafka 3.9.1 KRaft 单节点：

```text
Broker: localhost:34539
Topic: order-events, 3 partitions
DLQ: order-events-dlq, 3 partitions
```

Binder 配置本身与标准 Kafka 完全相同，只是 `KAFKA_BROKERS` 指向嵌入式 Broker。

---

## 8. 实际实验

### 8.1 Topic 与分区

```bash
curl http://localhost:18097/stream/kafka/topics
```

实测：

```json
[
  {
    "name": "order-events",
    "partitions": 3
  },
  {
    "name": "order-events-dlq",
    "partitions": 3
  }
]
```

### 8.2 正常消息被两个消费组消费

发布：

```bash
curl -X POST \
  'http://localhost:18097/stream/orders?orderId=order-2001&amount=120&fail=false'
```

返回：

```json
{
  "sent": true,
  "eventId": "3c80ff47-7da5-4277-8ed3-2ec5389518f8",
  "orderId": "order-2001",
  "fail": false
}
```

查询事件：

```json
{
  "eventId": "3c80ff47-7da5-4277-8ed3-2ec5389518f8",
  "processedCount": 2,
  "consumers": [
    {
      "consumer_name": "auditOrderConsumer",
      "order_id": "order-2001"
    },
    {
      "consumer_name": "orderEventConsumer",
      "order_id": "order-2001"
    }
  ]
}
```

两个 Group 各自消费完整消息流，这是正常的发布/订阅行为。

### 8.3 重复投递幂等

重放同一事件：

```bash
curl -X POST \
  http://localhost:18097/stream/replay/3c80ff47-7da5-4277-8ed3-2ec5389518f8
```

日志显示后续消费：

```text
订单消息处理完成: eventId=..., processed=false
审计消费者处理消息: eventId=..., processed=false
```

再次查询 `processedCount` 仍为 2。

说明：

- 消息被再次投递；
- 两个消费者都收到了；
- 唯一键阻止重复业务记录；
- 消费逻辑保持幂等。

### 8.4 失败重试

发布一条失败消息：

```bash
curl -X POST \
  'http://localhost:18097/stream/orders?orderId=order-fail-1&amount=10&fail=true'
```

业务消费者日志出现 3 次：

```text
第一次收到失败消息 ...
第一次重试 ...
第二次重试 ...
```

最终异常进入错误处理。

审计消费者不受影响，仍正常记录：

```text
processedCount = 1
consumer = auditOrderConsumer
```

### 8.5 死信队列

查询：

```bash
curl \
  'http://localhost:18097/stream/kafka/dlq?limit=10'
```

实测：

```json
{
  "topic": "order-events-dlq",
  "count": 1,
  "messages": [
    {
      "partition": 0,
      "offset": 0,
      "key": "order-fail-1",
      "payload": "{\"eventId\":\"0d99ac49-b2ba-4e3e-88ee-756619fa9240\",\"orderId\":\"order-fail-1\",\"amount\":10,\"fail\":true}"
    }
  ]
}
```

说明：

- 失败消息在有限重试后进入 DLQ；
- Partition 不会被毒消息永久阻塞；
- 原始 JSON Payload 和 Key 被保留；
- 后续可以人工修复并重放。

### 8.6 分区键

生产者使用：

```java
KafkaHeaders.KEY = orderId.getBytes(StandardCharsets.UTF_8)
```

相同 `orderId` 的事件进入相同 Partition，从而保持单订单顺序。

使用 key 时要注意：

- key 不能为空；
- key 的分布要均匀；
- 热点 key 会造成 Partition 热点；
- key 变化会改变 Partition，可能破坏顺序。

### 8.7 消费组与并行度

Topic 有 3 个 Partition。

同一个 Group：

- 最多通常可并行 3 个消费者；
- 第 4 个消费者无 Partition 可分。

不同 Group：

- 每个 Group 都有自己独立的消费位点；
- 业务组和审计组互不影响。

---
## 9. 关键源码与运行链路

### 9.1 自动绑定

关键类：

- `BinderFactory`
- `BindingService`
- `BindableFunctionProxyFactory`
- `FunctionStreamListener`

重点观察：

- Function Bean 如何被识别；
- `-in-0`/`-out-0` 如何生成；
- Binding 配置如何绑定到 Binder；
- Consumer Group 如何传入 Kafka Consumer。

### 9.2 StreamBridge

`StreamBridge` 负责：

- 查找 Output Binding；
- 必要时动态创建；
- 调用 MessageConverter；
- 发送到 Binder。

它不是 Kafka Producer 的直接替代，而是 Stream 输出抽象。

### 9.3 Kafka Binder

关键类：

- `KafkaMessageChannelBinder`
- `KafkaProducerMessageHandler`
- `KafkaInboundEndpoint`
- `KafkaBinderConfigurationProperties`

重点：

- Topic 自动创建；
- Key/Value Serializer；
- Partition 数；
- Consumer Group；
- Ack；
- Retry；
- DLQ。

### 9.4 错误处理

`max-attempts` 触发 Spring Integration RetryTemplate。

最终失败后：

- 如果没有 DLQ，错误可能回到 ErrorChannel；
- 如果启用 DLQ，消息发往指定 DLQ Topic；
- 原始 Key、Payload 和部分 Header 被保留。

### 9.5 Embedded Kafka Runner

`EmbeddedKafkaKraftBroker` 用于本地实验：

- 启动单节点 KRaft；
- 创建 Topic；
- 提供真实 Kafka 协议端口；
- 不依赖 Docker。

它不是生产部署方案，但与 Binder 交互的是标准 Kafka 协议。

---

## 10. 生产环境治理

### 10.1 消息 Schema

建议：

- 使用显式事件版本；
- 避免直接复用数据库实体；
- 保留向后兼容；
- 新增字段可选；
- 不随意修改字段类型；
- 使用 Schema Registry 或契约测试。

### 10.2 幂等

每个消费者至少设计：

- 唯一事件 ID；
- 业务幂等键；
- 唯一约束；
- 重复消费指标；
- 幂等记录清理策略。

### 10.3 顺序

需要顺序时：

- 使用稳定 partition key；
- 单业务实体事件进入同一 Partition；
- 避免全局顺序执念；
- 评估热点 key；
- 不要在消费者内多线程破坏顺序。

### 10.4 重试

重试需要：

- 最大次数；
- 退避；
- 抖动；
- 可重试异常分类；
- 总延迟预算；
- 重试指标；
- 避免无限重试阻塞 Partition。

### 10.5 DLQ

DLQ 必须有：

- 告警；
- 原因分类；
- 原始消息保留；
- 重放工具；
- 权限控制；
- 过期和归档策略。

### 10.6 积压

监控：

- Consumer Lag；
- 每秒生产量；
- 每秒消费量；
- 消费耗时；
- Rebalance 次数；
- Partition 倾斜；
- 单条消息大小。

积压时优先判断：

- 消费逻辑变慢；
- 下游故障；
- Partition 热点；
- 消费者数量不足；
- Rebalance 循环；
- Poison Message。

### 10.7 RabbitMQ 与 RocketMQ

Spring Cloud Stream 可以切换 Binder，但不同中间件语义不同：

| 能力 | Kafka | RabbitMQ | RocketMQ |
| --- | --- | --- | --- |
| 顺序 | Partition 内 | Queue 内 | Queue 内 |
| 消费组 | Consumer Group | Queue 竞争 | Consumer Group |
| 重试 | Binder/框架 | 原生重试/死信 | 原生重试/死信 |
| 吞吐 | 高 | 中高 | 高 |
| 事务 | Kafka 事务 | Publisher Confirm | 事务消息 |

使用 Binder 抽象不等于可以完全忽略中间件差异。

---

## 11. 常见故障排查

### 11.1 消息发送成功但消费不到

检查：

- Destination 是否一致；
- Consumer Group 是否配置；
- Binder Broker 地址；
- Topic 是否存在；
- 消费者是否完成 Partition 分配；
- 消息反序列化是否失败；
- offset 是否从 latest 开始。

### 11.2 两个消费者只有一个收到

检查：

- 是否使用同一个 Consumer Group；
- 同一 Group 内是竞争消费；
- 需要广播时必须使用不同 Group。

### 11.3 消费重复

检查：

- At-Least-Once 语义；
- 消费后是否先处理再提交 offset；
- Rebalance；
- 消费超时；
- 网络失败；
- 是否实现了业务幂等。

### 11.4 消息顺序错乱

检查：

- 是否设置 key；
- 是否落入同一 Partition；
- 是否多线程处理；
- 是否跨 Topic；
- 是否发生重试后重新排队。

### 11.5 毒消息阻塞

检查：

- 是否有限重试；
- 是否启用 DLQ；
- DLQ 名称；
- 错误是否被吞掉；
- 消费线程是否一直重试。

### 11.6 DLQ 没有消息

检查：

- `enable-dlq`；
- `dlq-name`；
- max-attempts；
- 异常是否真正抛出；
- 是否被业务 try/catch 吞掉；
- 查阅 Binder 错误日志。

### 11.7 反序列化失败

检查：

- Content-Type；
- Header；
- JSON 字段；
- 类型兼容；
- 生产者与消费者版本；
- 是否有重放旧格式消息。

---

## 12. 动手练习

### 练习 1：增加第三个消费组

增加通知消费者 Group，使同一订单事件触发：

- 订单处理；
- 审计；
- 通知。

### 练习 2：验证分区顺序

使用相同 orderId 发送 10 条事件，检查它们是否位于同一 Partition 并保持顺序。

### 练习 3：DLQ 重放

修复失败事件 Payload 后，从 DLQ 重新发送到 `order-events`，验证消费成功且幂等。

### 练习 4：消息积压

临时让消费者 sleep，使消息积压，然后增加消费者实例，观察 Partition 分配与 Lag 变化。

### 练习 5：Schema 演进

为事件新增可选字段，验证旧消费者与新消费者兼容性。

### 练习 6：切换 Binder

设计同一套 Function 业务代码在 Kafka 与 RabbitMQ Binder 之间切换，列出不能直接复用的配置和语义差异。

---

## 13. 本篇结论

必须记住：

1. **Binder 抽象中间件，Binding 连接应用与 Destination。**
2. **Function 模型是当前 Spring Cloud Stream 的主要编程方式。**
3. **不同 Consumer Group 会各自收到完整消息流。**
4. **Kafka 只保证 Partition 内有序，key 决定默认分区。**
5. **生产消息通常是 At-Least-Once，消费者必须幂等。**
6. **失败消息必须有限重试，并进入可观测、可重放的 DLQ。**
7. **Partition 数决定单 Group 的并行上限。**
8. **Binder 抽象不能消除 Kafka、RabbitMQ、RocketMQ 的语义差异。**

下一篇将进入：

> **《10 微服务可观测性》**

重点讨论：

- Metrics、Tracing、Logging 三大支柱；
- Micrometer 与 OpenTelemetry；
- Trace ID、Span 和上下文传播；
- Prometheus、Grafana、Loki 和 Tempo；
- 微服务延迟、错误率和饱和度；
- 生产告警与故障定位。

---

## 参考资料

- [Spring Cloud Stream 官方文档](https://docs.spring.io/spring-cloud-stream/reference/)
- [Spring Cloud Stream Kafka Binder](https://docs.spring.io/spring-cloud-stream/reference/kafka/kafka-binder.html)
- [Spring Cloud Function](https://docs.spring.io/spring-cloud-function/reference/)
- [Apache Kafka 官方文档](https://kafka.apache.org/documentation/)
- [Kafka Producer Configs](https://kafka.apache.org/documentation/#producerconfigs)
- [Kafka Consumer Configs](https://kafka.apache.org/documentation/#consumerconfigs)
- [Spring for Apache Kafka](https://docs.spring.io/spring-kafka/reference/)

> **版本提示**：本文基于 2026-12-09/10 的实验环境，使用 Spring Cloud Stream 4.3.0 和 Kafka 3.9.1。升级后 Binding 属性名、DLQ 命名、重试策略、Kafka Consumer 默认值和 Binder 自动配置都可能变化，必须重新核对官方文档并重跑实验。