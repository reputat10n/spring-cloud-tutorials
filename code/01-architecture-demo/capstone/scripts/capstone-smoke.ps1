param(
    [string]$GatewayBase = "http://127.0.0.1:18080",
    [string]$UserOneBase = "http://127.0.0.1:8081",
    [string]$UserTwoBase = "http://127.0.0.1:8083",
    [string]$OrderBase = "http://127.0.0.1:8082",
    [string]$TrafficLabBase = "http://127.0.0.1:8094",
    [string]$StreamLabBase = "http://127.0.0.1:8097",
    [string]$SpanCollectorBase = "http://127.0.0.1:9411",
    [int]$Samples = 8,
    [string]$OutputPath = ""
)

$ErrorActionPreference = "Stop"

function Invoke-Json {
    param([string]$Uri)
    Invoke-RestMethod -Uri $Uri -TimeoutSec 10
}

function Test-Optional {
    param([string]$Uri)
    try {
        $response = Invoke-RestMethod -Uri $Uri -TimeoutSec 2
        return $response.status
    } catch {
        return "UNAVAILABLE"
    }
}

$gatewayHealth = (Invoke-Json "$GatewayBase/actuator/health").status
$userOneHealth = (Invoke-Json "$UserOneBase/actuator/health").status
$userTwoHealth = (Invoke-Json "$UserTwoBase/actuator/health").status
$orderHealth = (Invoke-Json "$OrderBase/actuator/health").status

$ports = @()
for ($i = 0; $i -lt $Samples; $i++) {
    $order = Invoke-Json "$GatewayBase/api/orders/1001"
    $ports += [int]$order.user.instancePort
}

$routeResponse = Invoke-Json "$GatewayBase/gateway-lab/effective-routes"
$effectiveRoutes = @($routeResponse | ForEach-Object { $_.id })
$gatewayStatus = Invoke-Json "$GatewayBase/gateway-lab/status"

$result = [ordered]@{
    completedAt = (Get-Date).ToString("o")
    core = [ordered]@{
        gateway = $gatewayHealth
        user8081 = $userOneHealth
        user8083 = $userTwoHealth
        order = $orderHealth
        gatewayOrderCall = "UP"
        sampledUserPorts = $ports
        distinctUserPorts = @($ports | Select-Object -Unique)
        effectiveRoutes = $effectiveRoutes
        nacosServerStatus = $gatewayStatus.nacosServerStatus
        dynamicRouteCount = $gatewayStatus.dynamicRouteCount
    }
    optional = [ordered]@{
        trafficLab = Test-Optional "$TrafficLabBase/actuator/health"
        streamLab = Test-Optional "$StreamLabBase/actuator/health"
        spanCollector = Test-Optional "$SpanCollectorBase/actuator/health"
    }
}

if ($OutputPath) {
    $result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $OutputPath -Encoding UTF8
}

$result | ConvertTo-Json -Depth 8