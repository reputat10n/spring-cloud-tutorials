param(
    [string]$GatewayBase = "http://127.0.0.1:8080",
    [string]$UserOneBase = "http://127.0.0.1:8081",
    [string]$UserTwoBase = "http://127.0.0.1:8083",
    [int]$Samples = 8
)

$ErrorActionPreference = "Stop"

Write-Host "== 1. 基线检查 =="
$null = Invoke-RestMethod -Uri "$GatewayBase/actuator/health" -TimeoutSec 5
$null = Invoke-RestMethod -Uri "$UserOneBase/actuator/health" -TimeoutSec 5
$null = Invoke-RestMethod -Uri "$UserTwoBase/actuator/health" -TimeoutSec 5

Write-Host "== 2. 记录 Gateway -> Order -> User 实例分布 =="
$ports = 1..$Samples | ForEach-Object {
    $response = Invoke-RestMethod -Uri "$GatewayBase/api/orders/1001" -TimeoutSec 10
    [int]$response.user.instancePort
}
$ports | Group-Object | Select-Object Name, Count | Format-Table -AutoSize

Write-Host "== 3. 请人工停止一个 User Service 实例 =="
Write-Host "建议先停止 8083，然后按 Enter 继续。"
Read-Host | Out-Null

Write-Host "== 4. 验证请求向存活实例收敛 =="
$after = 1..$Samples | ForEach-Object {
    Start-Sleep -Milliseconds 300
    try {
        $response = Invoke-RestMethod -Uri "$GatewayBase/api/orders/1001" -TimeoutSec 10
        [int]$response.user.instancePort
    } catch {
        0
    }
}
$after | Group-Object | Select-Object Name, Count | Format-Table -AutoSize

Write-Host "== 5. 结论 =="
Write-Host "如果仍存在少量旧实例失败，检查 LoadBalancer 缓存、连接复用和实例下线窗口。"