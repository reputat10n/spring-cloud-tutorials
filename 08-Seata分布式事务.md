# 第 08 篇：Seata 分布式事务

> **系列名称**：Spring Cloud / Spring Cloud Alibaba 系列学习路线  
> **文章定位**：理解本地事务、全局事务、AT/TCC/SAGA/XA、TC/TM/RM、全局锁、幂等、空回滚和悬挂  
> **技术基线**：Java 21、Spring Boot 3.5.0、Spring Cloud 2025.0.0、Spring Cloud Alibaba 2025.0.0.0、Seata 2.5.0、Nacos Server 3.3.0  
> **配套代码**：[code/01-architecture-demo/seata-order-service](code/01-architecture-demo/seata-order-service/) 与 [seata-account-service](code/01-architecture-demo/seata-account-service/)  
> **完成日期**：2026-12-09  
> **作者**：zhouzj

---

## 0. 本篇目标

前七篇解决了服务发现、配置、网关、调用、负载均衡和流量治理。本篇处理一个更敏感的问题：

> **当一次业务操作跨越多个服务和数据库时，如何保证最终一致？**

学完本篇应该能够回答：

1. 本地事务为什么无法覆盖多个微服务？
2. CAP、Base、最终一致性分别适合什么场景？
3. Seata 的 TC、TM、RM 各自负责什么？
4. 一个 Global Transaction 和多个 Branch Transaction 如何关联？
5. XID 如何在服务调用链中传播？
6. AT 模式的 undo_log 和全局锁如何实现回滚？
7. TCC 的 Try、Confirm、Cancel 如何设计？
8. 空回滚、悬挂和幂等为什么是 TCC 的核心难题？
9. SAGA 和 XA 分别适合什么业务？
10. 生产环境如何避免“技术回滚成功，但业务已经产生副作用”？

本篇使用真实 Seata Server 2.5.0，搭建：

```text
Seata Order Service (TM + RM)
       |
       | Feign + XID
       v
Seata Account Service (RM)
       |
       v
Two H2 databases
```

为了避免 H2 不支持 AT DataSourceProxy 的限制，实验采用真实 TCC 模式：

- Try：订单创建 CREATED、账户冻结金额；
- Confirm：订单 COMPLETED、账户扣减冻结余额；
- Cancel：删除订单、恢复账户余额。

---

## 1. 从本地事务到分布式事务

### 1.1 本地事务

单个数据库中：

```text
BEGIN
  UPDATE account ...
  INSERT order ...
COMMIT
```

数据库保证 ACID：

- 原子性 Atomicity；
- 一致性 Consistency；
- 隔离性 Isolation；
- 持久性 Durability。

### 1.2 微服务拆库后

```text
Order Service -> order_db
Account Service -> account_db
```

订单成功、扣款失败：

```text
order_db: 新订单已提交
account_db: 余额不足
```

两个数据库无法共享一个本地事务。

### 1.3 两类错误做法

#### 做法一：只加 try/catch

```java
try {
    insertOrder();
    accountClient.debit();
} catch (Exception e) {
    // 删除订单？
}
```

问题：

- 补偿失败怎么办；
- 服务在补偿前宕机怎么办；
- 补偿操作是否幂等；
- 补偿本身是否会产生新的业务副作用；
- 调用方是否已经感知成功。

#### 做法二：所有业务塞回一个服务

这虽然能恢复本地事务，但违背服务边界，也会引入新的耦合和单点。

### 1.4 最终一致性的现实选择

分布式系统通常不是“所有操作同时成功或失败”，而是：

> 通过可验证的补偿、幂等和重试，最终收敛到一致状态。

Seata 提供的是分布式事务协调机制，不是业务一致性的全部。业务还需要设计：

- 幂等键；
- 状态机；
- 补偿动作；
- 对账；
- 人工处理入口；
- 审计日志。

---

## 2. Seata 核心角色

### 2.1 TC

Transaction Coordinator，事务协调者：

- 维护全局事务状态；
- 接收 TM 的 begin/commit/rollback；
- 管理 Branch Transaction；
- 驱动 RM 完成提交或回滚；
- 管理全局锁和会话存储。

TC 就是 Seata Server。

### 2.2 TM

Transaction Manager，事务管理器：

- 定义全局事务边界；
- 开启全局事务；
- 发起全局提交或回滚。

在实验中，订单服务上的：

```java
@GlobalTransactional
```

就是 TM 的入口。

### 2.3 RM

Resource Manager，资源管理器：

- 管理分支事务资源；
- 向 TC 注册 Branch；
- 报告分支状态；
- 执行本地提交、回滚或 TCC Confirm/Cancel。

本实验有两个 RM：

- 订单数据库；
- 账户数据库。

### 2.4 生命周期

```text
Order Service (TM)
  |
  | 1. begin
  v
Seata TC
  |
  | 2. 返回 XID
  v
Order Service (TM)
  |
  | 3. 调用 Account Service，携带 XID
  v
Account Service (RM)
  |
  | 4. register branch
  v
Seata TC
  |
  | 5. 业务执行完成
  v
Order Service (TM)
  |
  | 6. commit / rollback
  v
Seata TC
  |
  | 7. 驱动各分支
  v
Order RM / Account RM
```

### 2.5 XID

XID 是全局事务标识：

```text
192.169.6.14:18091:7152569716230926337
```

它需要跨 Feign/HTTP 调用传播。Seata 的 Spring Cloud 集成会处理 XID Header，但以下场景必须重点验证：

- Feign 拦截器；
- 异步线程；
- 消息队列；
- Gateway；
- 自定义 HTTP Client；
- 线程池上下文。

---

## 3. Seata 事务模式

### 3.1 AT

AT 是 Seata 最常用的透明模式：

```text
业务 SQL
  -> Seata DataSourceProxy 拦截
  -> 记录 before/after image 到 undo_log
  -> 提交本地事务
  -> 全局回滚时根据 undo_log 反向补偿
```

优点：

- 业务侵入小；
- 开发体验接近本地事务；
- 自动生成回滚 SQL。

代价：

- 需要 undo_log 表；
- 需要全局锁；
- SQL 解析和隔离复杂度；
- 对数据库类型和 SQL 语法有支持边界；
- 热点行全局锁可能影响性能。

### 3.2 TCC

TCC 把业务拆为三个阶段：

```text
Try     -> 预留资源
Confirm -> 确认资源
Cancel  -> 释放/恢复资源
```

优点：

- 不依赖数据库回滚快照；
- 适合跨服务、跨资源；
- 业务可精确控制资源冻结和释放；
- 性能通常好于强一致 XA。

代价：

- 业务侵入较大；
- 必须实现幂等、空回滚和悬挂防护；
- 每个参与者都要有 Try/Confirm/Cancel；
- 状态机和日志必须可靠。

### 3.3 SAGA

SAGA 把长事务拆成一串本地事务：

```text
T1 -> T2 -> T3
失败时执行 C2 -> C1
```

适合：

- 长流程；
- 外部系统；
- 人工审批；
- 已有业务补偿能力。

难点：

- 隔离性弱；
- 补偿语义复杂；
- 中间状态可见；
- 需要流程编排和状态存储。

### 3.4 XA

XA 使用数据库原生两阶段提交：

```text
Prepare
Commit / Rollback
```

优点：

- 强一致；
- 标准化。

代价：

- 数据库锁持有时间长；
- 性能和可用性成本高；
- 跨异构资源支持复杂。

### 3.5 模式对比

| 模式 | 一致性 | 业务侵入 | 性能 | 典型场景 |
| --- | --- | --- | --- | --- |
| AT | 较强 | 低 | 中 | 常规关系型数据库 CRUD |
| TCC | 可控 | 高 | 较高 | 资金、库存、资源冻结 |
| SAGA | 最终一致 | 中 | 较高 | 长流程、外部系统 |
| XA | 强一致 | 低 | 较低 | 强一致要求且资源支持 XA |

---

## 4. AT 模式深入

### 4.1 两阶段

AT 的第一阶段：

- 执行业务 SQL；
- 记录 undo_log；
- 提交本地事务；
- 注册分支。

第二阶段：

- 全局提交：异步清理 undo_log；
- 全局回滚：根据 undo_log 生成反向 SQL。

### 4.2 undo_log

典型字段：

```sql
CREATE TABLE undo_log (
    branch_id BIGINT NOT NULL,
    xid VARCHAR(128) NOT NULL,
    context VARCHAR(128) NOT NULL,
    rollback_info LONGBLOB NOT NULL,
    log_status INT NOT NULL,
    log_created TIMESTAMP NOT NULL,
    log_modified TIMESTAMP NOT NULL,
    UNIQUE KEY ux_undo_log (xid, branch_id)
);
```

### 4.3 全局锁

AT 回滚依赖数据 before image，因此需要防止其他全局事务在回滚前修改同一行：

```text
全局事务 A 锁定 account.id=1
全局事务 B 尝试修改 account.id=1
  -> 等待或失败
```

热点账户、库存和秒杀场景需要重点评估全局锁竞争。

### 4.4 本次为什么使用 TCC

Seata 2.5.0 的 AT DataSourceProxy 明确不支持 H2：

```text
AT mode don't support the dbtype: h2
```

本文希望实验不依赖外部 MySQL 服务，因此：

- 继续使用真实 Seata TC；
- 关闭自动 DataSourceProxy；
- 使用真实 TCC 分支注册、Confirm 和 Cancel；
- 用 H2 保存订单、账户和 TCC 日志。

这不是 AT 的替代实现，而是 TCC 模式的真实实验。

---

## 5. TCC 深入

### 5.1 Try

Try 只做资源预留，不完成最终扣减：

```text
available_balance 减少
frozen_balance 增加
```

订单 Try：

```text
插入 CREATED 订单
写入 TCC 日志
```

### 5.2 Confirm

Confirm 使用预留资源：

```text
frozen_balance 减少
订单状态改为 COMPLETED
TCC 日志改为 COMMITTED
```

### 5.3 Cancel

Cancel 释放预留资源：

```text
available_balance 恢复
frozen_balance 减少
删除 CREATED 订单
TCC 日志改为 ROLLED_BACK
```

### 5.4 空回滚

空回滚：

> Try 没有成功执行，但 TC 仍然调用了 Cancel。

处理方式：

- Cancel 查不到 Try 日志时插入 `ROLLED_BACK` 墓碑；
- 后续迟到的 Try 检测到墓碑后拒绝执行。

实验代码：

```java
if (rows.isEmpty()) {
    jdbcTemplate.update(
        "INSERT INTO tcc_order_log (xid, order_no, amount, status) VALUES (?, ?, ?, ?)",
        xid, orderNo, BigDecimal.ZERO, "ROLLED_BACK"
    );
    return true;
}
```

### 5.5 悬挂

悬挂：

```text
Cancel 先执行
Try 后到达
```

如果不处理，迟到的 Try 会重新预留资源，但全局事务已经回滚。

本实验在 Try 中检查：

```java
if ("ROLLED_BACK".equals(status)) {
    throw new IllegalStateException("检测到空回滚，拒绝后续 Try 请求");
}
```

### 5.6 幂等

TC 可能重复调用 Confirm/Cancel，网络超时也会导致调用方重试。

因此：

- Try 必须检查是否已经执行；
- Confirm 必须可重复；
- Cancel 必须可重复；
- 状态更新必须带条件；
- 重复调用不能再次扣款或恢复。

实验用 XID 作为 TCC 日志唯一键，并用状态条件更新实现基本幂等。

---

## 6. TCC 业务状态机

### 6.1 订单状态

```text
(无) -> CREATED -> COMPLETED
             \-> (Cancel 删除)
```

### 6.2 账户余额

```text
AVAILABLE -> FROZEN -> DEDUCTED
      \-> CANCEL -> AVAILABLE
```

### 6.3 TCC 日志

```text
PREPARED
  -> COMMITTED
  -> ROLLED_BACK
```

所有状态变更必须由数据库事务保护。

### 6.4 外部副作用

如果 TCC Try 已经发送短信、调用第三方支付或生成不可撤销资源，Cancel 必须考虑：

- 第三方是否支持撤销；
- 撤销接口是否幂等；
- 失败如何人工处理；
- 是否需要对账任务。

TCC 不能自动解决所有业务副作用。

---
## 7. 配套实验工程

### 7.1 架构

```text
seata-order-service :18095
  - 全局事务 TM
  - 订单 TCC RM
  - H2: seata_order
        |
        | Feign + XID
        v
seata-account-service :18096
  - 账户 TCC RM
  - H2: seata_account

Seata Server 2.5.0
  - TC
  - file registry
  - file store
```

Nacos 用于业务服务的 Feign 服务发现；Seata Client 通过 `grouplist` 直连 TC。

### 7.2 工程结构

```text
seata-order-service/
  src/main/java/com/example/seata/order/
    SeataOrderServiceApplication.java
    client/AccountClient.java
    controller/OrderController.java
    dto/
    service/OrderTransactionService.java
    tcc/
      OrderTccAction.java
      OrderTccActionImpl.java
  src/main/resources/
    application.yml
    schema.sql

seata-account-service/
  src/main/java/com/example/seata/account/
    SeataAccountServiceApplication.java
    controller/AccountController.java
    dto/
    service/AccountService.java
    tcc/
      AccountTccAction.java
      AccountTccActionImpl.java
  src/main/resources/
    application.yml
    schema.sql
```

### 7.3 依赖

订单和账户都使用：

```xml
<dependency>
    <groupId>com.alibaba.cloud</groupId>
    <artifactId>spring-cloud-starter-alibaba-seata</artifactId>
</dependency>
```

该 Starter 当前管理 Seata 2.5.0，并提供：

- `@GlobalTransactional`；
- TCC 注解与处理器；
- XID 上下文；
- Feign/HTTP 适配。

### 7.4 Seata 配置

```yaml
seata:
  enabled: true
  application-id: seata-order-service
  tx-service-group: demo_tx_group
  enable-auto-data-source-proxy: false
  service:
    vgroup-mapping:
      demo_tx_group: default
    grouplist:
      default: ${SEATA_SERVER_ADDR:127.0.0.1:8091}
  registry:
    type: file
  config:
    type: file
```

账户服务使用相同事务组，但 `application-id` 不同。

`enable-auto-data-source-proxy=false` 是因为本实验采用 TCC，不使用 AT。

### 7.5 订单 TCC 接口

```java
@LocalTCC
public interface OrderTccAction {

    @TwoPhaseBusinessAction(
            name = "orderTccAction",
            commitMethod = "commit",
            rollbackMethod = "rollback"
    )
    boolean prepare(
            @BusinessActionContextParameter(paramName = "orderNo") String orderNo,
            @BusinessActionContextParameter(paramName = "amount") BigDecimal amount
    );

    boolean commit(BusinessActionContext context);

    boolean rollback(BusinessActionContext context);
}
```

### 7.6 全局事务

```java
@GlobalTransactional(name = "seata-create-order-tcc", rollbackFor = Exception.class)
public OrderResponse createOrder(BigDecimal amount, boolean failAfterDebit) {
    String orderNo = UUID.randomUUID().toString();

    orderTccAction.prepare(orderNo, amount);
    accountClient.prepare(amount);

    if (failAfterDebit) {
        throw new IllegalStateException("模拟扣款后的业务失败");
    }
    return new OrderResponse(orderNo, amount, "COMMITTED");
}
```

执行顺序：

```text
TM begin
  -> Order TCC Try
  -> Account TCC Try
  -> 业务异常
  -> TM rollback
  -> Account TCC Cancel
  -> Order TCC Cancel
```

### 7.7 账户 Try

```sql
UPDATE account
SET available_balance = available_balance - ?,
    frozen_balance = frozen_balance + ?
WHERE id = 1
  AND available_balance >= ?
```

影响行数为 0 时说明余额不足，直接抛出业务异常。

### 7.8 实验数据库

订单：

```text
orders
tcc_order_log
```

账户：

```text
account
tcc_account_log
```

TCC 日志表用于：

- 识别重复 Try；
- 保存 Confirm/Cancel 所需参数；
- 实现空回滚墓碑；
- 防止悬挂；
- 保证 Confirm/Cancel 幂等。

### 7.9 启动

前提：

- Nacos 3.3.0：`127.0.0.1:8848`
- Seata Server 2.5.0：本文实验使用 `127.0.0.1:18091`

编译：

```bash
mvn -B -DskipTests clean package
```

启动账户和订单：

```bash
java -jar seata-account-service/target/seata-account-service-1.0.0.jar \
  --server.port=18096

java -jar seata-order-service/target/seata-order-service-1.0.0.jar \
  --server.port=18095
```

Seata 地址：

```bash
SEATA_SERVER_ADDR=127.0.0.1:18091
```

标准部署通常使用 `8091`。

---

## 8. 实际实验

### 8.1 初始状态

订单：

```bash
curl http://localhost:18095/seata/state
```

实测：

```json
{
  "orderCount": 0,
  "tccLogCount": 0
}
```

账户：

```bash
curl http://localhost:18096/accounts/balance
```

实测：

```json
{
  "accountId": 1,
  "availableBalance": 1000.0,
  "frozenBalance": 0.0
}
```

### 8.2 正常提交

创建 100 元订单：

```bash
curl -X POST \
  'http://localhost:18095/seata/orders?amount=100&failAfterDebit=false'
```

实测：

```json
{
  "orderNo": "5a0463db-968b-435d-b856-2a94a4eff46d",
  "amount": 100,
  "status": "COMMITTED"
}
```

订单状态：

```json
{
  "orderCount": 1,
  "tccLogCount": 1
}
```

账户状态：

```json
{
  "accountId": 1,
  "availableBalance": 900.0,
  "frozenBalance": 0.0
}
```

结果：

- Order Try 成功；
- Account Try 成功；
- TM 请求全局提交；
- Order Confirm 将订单改为 COMPLETED；
- Account Confirm 从冻结余额扣除 100；
- TCC 日志状态变为 COMMITTED。

### 8.3 余额不足回滚

创建 10000 元订单：

```bash
curl -i -X POST \
  'http://localhost:18095/seata/orders?amount=10000&failAfterDebit=false'
```

实测：

```text
HTTP 409
```

响应：

```json
{
  "error": "ACCOUNT_BRANCH_FAILED",
  "message": "[409] ... 账户余额不足: amount=10000"
}
```

等待全局回滚完成后：

```json
{
  "orderCount": 1,
  "tccLogCount": 2
}
```

账户：

```json
{
  "availableBalance": 900.0,
  "frozenBalance": 0.0
}
```

说明：

- Order Try 已经插入过订单；
- Account Try 因余额不足失败；
- TC 发起全局回滚；
- Order Cancel 删除订单；
- 账户余额保持不变；
- TCC 日志保留 RolledBack 记录用于审计和防悬挂。

### 8.4 扣款后业务异常回滚

创建 50 元订单，但扣款后抛异常：

```bash
curl -i -X POST \
  'http://localhost:18095/seata/orders?amount=50&failAfterDebit=true'
```

实测：

```text
HTTP 500
```

响应：

```json
{
  "error": "ORDER_BUSINESS_FAILED",
  "message": "模拟扣款后的业务失败，触发全局回滚"
}
```

回滚后：

```json
{
  "orderCount": 1,
  "tccLogCount": 3
}
```

账户仍为：

```json
{
  "availableBalance": 900.0,
  "frozenBalance": 0.0
}
```

这是最关键的验证：

- 订单 Try 成功；
- 账户 Try 成功并冻结 50；
- 业务层主动抛异常；
- TM 发起全局回滚；
- 账户 Cancel 恢复 50；
- 订单 Cancel 删除新订单；
- 已完成的第一笔订单和 900 元余额不受影响。

### 8.5 Seata 日志验证

订单服务日志中出现：

```text
Begin new global transaction [...]
branch register success, branchId=...
transaction ... will be rollback
TCC resource rollback result : true
Branch Rollbacked result: PhaseTwo_Rollbacked
rollback status: Rollbacked
```

这证明回滚不是业务代码中的简单 try/catch，而是：

- TC 维护全局事务；
- Order RM 注册分支；
- Account RM 注册分支；
- TM 发起回滚；
- TC 驱动各 RM 执行 Cancel。

---

## 9. 关键源码与运行链路

### 9.1 全局事务入口

关键类：

- `GlobalTransactionalScanner`
- `GlobalTransactionalInterceptor`
- `DefaultGlobalTransaction`

重点：

- 如何开启全局事务；
- 如何生成/获取 XID；
- 如何判断提交或回滚；
- 异常类型如何影响 rollbackFor。

### 9.2 XID 传播

Spring Cloud/Feign 集成需要：

- 从当前线程 `RootContext` 获取 XID；
- 写入 HTTP Header；
- 下游从 Header 恢复 XID；
- 绑定到调用线程。

异步调用或线程池中必须显式传播，否则下游会作为无全局事务的普通调用执行。

### 9.3 TCC 分支注册

关键类：

- `LocalTCC`
- `TwoPhaseBusinessAction`
- `BusinessActionContext`
- `TccResourceManager`
- `RmBranchCommitProcessor`
- `RmBranchRollbackProcessor`

TCC 方法首次执行时注册 Branch；TC 提交/回滚时通过 resourceId 找到对应 action 和 Confirm/Cancel 方法。

### 9.4 TCC 参数传递

`@BusinessActionContextParameter` 用于把 Try 参数放入 Branch 上下文。

但不能只依赖上下文：

- 上下文丢失时需要从业务日志恢复；
- Confirm/Cancel 应能通过 XID 查询本地事务日志；
- 金额、订单号等关键字段应持久化。

本实验在 Confirm/Cancel 中优先从 `tcc_order_log` 查询业务字段，而不是完全依赖内存上下文。

### 9.5 全局锁

TCC 不使用 AT undo_log，但业务仍需要处理并发：

```text
同一账户并发冻结
同一订单重复确认
Cancel 与 Confirm 竞争
```

常用手段：

- `SELECT ... FOR UPDATE`；
- 条件更新；
- 唯一索引；
- 业务状态机；
- 分布式锁或数据库锁。

Seata 只协调事务，不替代具体业务的并发控制。

### 9.6 会话存储

Seata Server 文件存储适合学习，但生产应使用：

- 数据库；
- Redis；
- Raft 高可用存储。

否则 TC 重启、磁盘损坏或单点故障会破坏事务恢复能力。

---

## 10. 生产环境设计

### 10.1 先判断是否真的需要分布式事务

很多业务可以使用：

- 本地事务 + Outbox；
- 消息队列 + 幂等消费；
- 状态机 + 对账；
- SAGA。

不要为了“看起来一致”给所有跨服务调用都套全局事务。

### 10.2 业务幂等

必须为写操作设计幂等键：

- 订单号；
- 支付流水号；
- 外部请求 ID；
- 业务唯一约束。

重试和 Confirm/Cancel 都可能重复执行。

### 10.3 TCC 设计清单

每个 TCC 接口至少检查：

- Try 是否幂等；
- Confirm 是否幂等；
- Cancel 是否幂等；
- 空回滚如何处理；
- 悬挂如何阻止；
- 关键参数是否持久化；
- 资源冻结是否有超时；
- 失败是否有告警和人工恢复。

### 10.4 AT 设计清单

- 所有参与库都有 undo_log；
- 表有主键或唯一索引；
- SQL 类型受支持；
- 热点行评估全局锁；
- 不使用不支持的 DDL；
- 大数据更新评估 undo_log 体积；
- 读隔离和脏读风险可接受。

### 10.5 TC 高可用

生产环境：

- 至少 3 个 TC；
- 独立数据库或高可用 Redis；
- 配置中心统一管理；
- 监控连接数、事务数、失败数和回滚数；
- TC 升级必须先验证兼容性。

### 10.6 监控指标

建议采集：

- 全局事务开始/提交/回滚数；
- 分支注册数；
- 回滚失败数；
- TC 连接状态；
- 事务耗时；
- TCC 空回滚、悬挂、重复调用；
- 全局锁冲突；
- 业务对账差异；
- 人工补偿任务结果。

### 10.7 故障演练

至少验证：

- TC 宕机；
- 参与者宕机；
- Confirm 超时；
- Cancel 超时；
- 网络分区；
- 重复提交；
- 悬挂 Try；
- 数据库连接中断；
- 应用在 Try 与 Confirm 之间重启。

---

## 11. 常见故障排查

### 11.1 全局事务没有开始

检查：

- `@GlobalTransactional` 是否在 Spring Bean 方法上；
- 是否发生同类内部调用绕过代理；
- Seata Starter 是否加载；
- TC 地址和事务组是否正确；
- XID 是否出现。

### 11.2 下游没有注册分支

检查：

- Feign 是否传播 XID；
- 下游是否启用 Seata；
- 异步线程是否丢失 XID；
- TCC 方法是否被代理；
- `@TwoPhaseBusinessAction` resourceId 是否一致。

### 11.3 余额不足后订单没有回滚

检查：

- 异常是否被业务层吞掉；
- FeignException 是否传给全局事务拦截器；
- Order TCC Cancel 是否使用正确 XID；
- TCC 日志是否持久化 orderNo；
- Cancel 是否返回了 false。

### 11.4 Cancel 后余额没有恢复

检查：

- Try 是否真正更新了冻结余额；
- Cancel 是否查询到 PREPARED 日志；
- 金额是否从数据库恢复；
- 是否重复 Cancel；
- 本地事务是否提交。

### 11.5 Confirm 没有执行

检查：

- TC 是否收到全局提交；
- 分支是否成功注册；
- 应用是否在提交前退出；
- TC 是否仍在重试；
- Seata 日志中的 branch status。

### 11.6 空回滚和悬挂

必须检查 TCC 日志：

- Cancel 是否插入 ROLLED_BACK 墓碑；
- 迟到 Try 是否识别墓碑；
- 唯一键是否避免重复日志；
- 状态更新是否带条件。

### 11.7 AT 模式报数据库不支持

例如：

```text
AT mode don't support the dbtype: h2
```

处理方式：

- 使用支持的数据库；
- 改用 TCC/SAGA；
- 不要在未验证的情况下强行关闭代理后继续声称使用 AT。

---

## 12. 动手练习

### 练习 1：完成订单状态查询

为 `/seata/orders` 增加状态和金额过滤，验证 Cancel 后新订单确实不存在。

### 练习 2：实现查询 TCC 日志

暴露两个服务的 TCC 日志，确认每个 XID 最终为：

```text
COMMITTED
ROLLED_BACK
```

### 练习 3：制造重复 Confirm/Cancel

重复调用 Cancel，验证账户不会重复恢复余额、订单日志不会重复插入。

### 练习 4：模拟悬挂

手工先调用 Cancel，再调用 Try，验证 Try 被墓碑记录拒绝。

### 练习 5：设计对账任务

定时扫描：

- 长时间 PREPARED 的 TCC 日志；
- 全局事务状态异常；
- 账户冻结余额不一致；
- 已回滚但订单仍存在的数据。

### 练习 6：比较 AT 和 TCC

使用 MySQL 实现同样业务，分别测试：

- AT undo_log；
- TCC 冻结余额；
- 性能；
- 隔离性；
- 事务日志体积；
- 故障恢复复杂度。

---

## 13. 本篇结论

必须记住：

1. **Seata 的核心是 TC、TM、RM 和 XID。**
2. **AT 依赖 undo_log 和全局锁，适合常规关系型数据库操作。**
3. **TCC 依赖 Try/Confirm/Cancel，资源冻结和释放由业务实现。**
4. **TCC 必须处理幂等、空回滚和悬挂。**
5. **Confirm/Cancel 关键参数必须持久化，不能只依赖内存上下文。**
6. **Seata 只协调事务，不替代业务状态机和并发控制。**
7. **技术回滚不等于业务无副作用，外部不可撤销操作必须有对账和人工处理。**
8. **分布式事务成本很高，优先考虑能否通过本地事务、消息和最终一致方案解决。**

下一篇将进入：

> **《09 Spring Cloud Stream 与消息通信》**

重点讨论：

- Binder 抽象与消息中间件解耦；
- Function 模型与消息生产/消费；
- 消息幂等与重复消费；
- 顺序、分区、死信和重试；
- Kafka/RocketMQ 集成；
- 生产消息可靠性与可观测性。

---

## 参考资料

- [Seata 官方文档](https://seata.apache.org/zh-cn/docs/overview/what-is-seata)
- [Seata TCC 模式](https://seata.apache.org/zh-cn/docs/dev/mode/tcc-mode)
- [Seata AT 模式](https://seata.apache.org/zh-cn/docs/dev/mode/at-mode)
- [Spring Cloud Alibaba Seata](https://sca.aliyun.com/docs/2025.x/user-guide/seata/quick-start/)
- [Spring Cloud OpenFeign](https://docs.spring.io/spring-cloud-openfeign/reference/)
- [Apache Seata GitHub](https://github.com/apache/incubator-seata)

> **版本提示**：本文实验使用 Seata 2.5.0、Spring Cloud Alibaba 2025.0.0.0 和 H2 TCC。AT 模式的数据库支持、DataSourceProxy、undo_log 结构、TCC 上下文参数和 Starter 配置前缀可能随版本变化，生产接入前必须重新核对官方兼容矩阵并完成故障演练。