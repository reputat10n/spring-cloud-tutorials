param(
    [string]$GatewayBase = "http://127.0.0.1:8080",
    [string]$UserOneBase = "http://127.0.0.1:8081",
    [string]$UserTwoBase = "http://127.0.0.1:8083",
    [string]$OrderBase = "http://127.0.0.1:8082",
    [int]$Samples = 6,
    [string]$OutputPath = ""
)

$ErrorActionPreference = "Stop"

function Invoke-Json {
    param([string]$Uri)
    Invoke-RestMethod -Uri $Uri -TimeoutSec 10
}

$startedAt = Get-Date
$userPorts = @()
for ($i = 0; $i -lt $Samples; $i++) {
    $order = Invoke-Json "$GatewayBase/api/orders/1001"
    $userPorts += [int]$order.user.instancePort
}

$result = [ordered]@{
    startedAt = $startedAt.ToString("o")
    gatewayHealth = (Invoke-Json "$GatewayBase/actuator/health").status
    userOneHealth = (Invoke-Json "$UserOneBase/actuator/health").status
    userTwoHealth = (Invoke-Json "$UserTwoBase/actuator/health").status
    orderHealth = (Invoke-Json "$OrderBase/actuator/health").status
    gatewayOrderCall = "UP"
    sampledUserPorts = $userPorts
    distinctUserPorts = @($userPorts | Select-Object -Unique)
    completedAt = (Get-Date).ToString("o")
}

if ($OutputPath) {
    $result | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $OutputPath -Encoding UTF8
}

$result | ConvertTo-Json -Depth 6