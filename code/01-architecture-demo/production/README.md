# 生产架构与故障演练资产

## 文件

- `scripts/smoke-test.ps1`：只读生产基线 smoke test
- `scripts/fault-drill-instance.ps1`：人工停止一个 User Service 实例后的收敛演练
- `fault-matrix.md`：故障场景、预期、观测和恢复动作
- `acceptance-checklist.md`：上线前验收清单

## Smoke Test

要求 Gateway、两个 User Service 和 Order Service 已启动：

```powershell
.\production\scripts\smoke-test.ps1
```

结果包括：

- 各服务健康状态；
- Gateway → Order → User 调用；
- 多个请求命中的 User Service 端口；
- 去重后的实例端口集合。

## 实例故障演练

```powershell
.\production\scripts\fault-drill-instance.ps1
```

脚本会记录基线分布，然后提示人工停止一个 User Service 实例。恢复后重新启动实例，验证重新加入负载均衡。

## 安全说明

这些脚本仅用于学习环境：

- 不自动停止进程；
- 不读取或修改生产 Secret；
- 不向生产环境注入故障；
- 生产故障演练必须经过审批、窗口、回滚和业务方确认。