# Read-only query service smoke test: SPEC-0021 AC-10.
# Against the running compose stack (docker compose up -d --build oms-core oms-query):
#   1. oms-query is healthy: /actuator/health UP on 8093, replication component UP with its lag;
#   2. an order sent to oms-core on 8090 is readable from oms-query on 8093 within 10 s;
#   3. oms-query has no command API: POST /api/command/execute is 404;
#   4. Mimir has series labelled service_name="oms-query";
#   5. the API needs a bearer token (SPEC-0097 AC-5): search on 8093 is 200 with one and 401
#      without; /actuator/health on 8090 and 8093 needs none.
# Every API call carries a token from keycloak (OmsAuth.psm1, client oms-dev-tools).
# Exit 0 when every check passes, 1 otherwise. Run from anywhere:
#   powershell -File oms-core/scripts/query-service-smoke-test.ps1
param(
    [string]$Core = 'http://localhost:8090',
    [string]$Query = 'http://localhost:8093',
    [string]$Mimir = 'http://localhost:9009',
    [int]$ReadTimeoutSeconds = 10,
    [int]$MetricsTimeoutSeconds = 120
)

$ErrorActionPreference = 'Continue'
$Results = New-Object System.Collections.Generic.List[object]
Import-Module "$PSScriptRoot\OmsAuth.psm1" -Force

function Add-Result {
    param([string]$Name, [bool]$Pass, [string]$Detail = '')
    $script:Results.Add([pscustomobject]@{ Name = $Name; Pass = $Pass; Detail = $Detail })
    Write-Host ("    [{0}] {1} {2}" -f $(if ($Pass) { 'PASS' } else { 'FAIL' }), $Name, $Detail)
}

# Status code of a request, also for 4xx/5xx (PowerShell 5.1 throws on those). With a bearer token
# unless -NoToken.
function Get-Status {
    param([string]$Method = 'GET', [string]$Uri, [string]$Body = $null, [switch]$NoToken)
    try {
        $params = @{ Method = $Method; Uri = $Uri; UseBasicParsing = $true; TimeoutSec = 10 }
        if (-not $NoToken) { $params.Headers = Get-OmsAuthHeader }
        if ($Body) { $params.Body = $Body; $params.ContentType = 'application/json' }
        return [int](Invoke-WebRequest @params).StatusCode
    } catch {
        if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode }
        return 0
    }
}

function New-OrderCreate {
    param([string]$ClOrdId)
    return @"
{"type":"OrderCreateCmd","apiVersion":"1.0.0","order":{
  "sessionId":"SMOKE-QUERY","clOrdId":"$ClOrdId","account":"ACC-SMOKE","handlInst":"AUTO",
  "securityIdSource":"ISIN","securityId":"US0378331005","symbol":"AAPL","side":"BUY",
  "ordType":"MARKET","priceType":"PER_UNIT","orderQty":100,"timeInForce":"DAY",
  "exDestination":"XSIM","settlCurrency":"USD"}}
"@
}

Write-Host "SPEC-0021 query service smoke test"

# 1. Health
Write-Host "1. oms-query health"
$healthy = $false
$deadline = (Get-Date).AddSeconds(120)
while (-not $healthy -and (Get-Date) -lt $deadline) {
    if ((Get-Status -Uri "$Query/actuator/health") -eq 200) { $healthy = $true } else { Start-Sleep -Seconds 5 }
}
Add-Result 'oms-query /actuator/health UP' $healthy
try {
    $replica = Invoke-RestMethod -Uri "$Query/actuator/health/replica" -TimeoutSec 10
    $component = $replica.components.replication
    Add-Result 'replication component UP with lag' ($component.status -eq 'UP' -and $null -ne $component.details.lagMillis) `
        ("lagMillis={0} maxLagMillis={1}" -f $component.details.lagMillis, $component.details.maxLagMillis)
} catch {
    Add-Result 'replication component UP with lag' $false $_.Exception.Message
}

# 2. An order sent to oms-core is readable on oms-query
Write-Host "2. order written on 8090, read on 8093"
$clOrdId = "SMOKE-Q-" + [guid]::NewGuid().ToString('N').Substring(0, 12)
$orderId = $null
try {
    $result = Invoke-RestMethod -Method Post -Uri "$Core/api/command/execute" -ContentType 'application/json' `
        -Headers (Get-OmsAuthHeader) -Body (New-OrderCreate $clOrdId) -TimeoutSec 10
    $orderId = $result.id  # CommandResult: the new order's orderId is "id"
} catch {
    Add-Result 'order created on oms-core' $false $_.Exception.Message
}
if ($orderId) {
    Add-Result 'order created on oms-core' $true $orderId
    $sent = Get-Date
    $read = $false
    while (-not $read -and ((Get-Date) - $sent).TotalSeconds -lt $ReadTimeoutSeconds) {
        if ((Get-Status -Uri "$Query/api/query/orders/$orderId") -eq 200) { $read = $true } else { Start-Sleep -Milliseconds 250 }
    }
    $elapsed = [math]::Round(((Get-Date) - $sent).TotalSeconds, 2)
    Add-Result "order readable on oms-query within ${ReadTimeoutSeconds}s" $read "after ${elapsed}s"
}

# 3. No command API on oms-query
Write-Host "3. no command API on 8093"
$status = Get-Status -Method Post -Uri "$Query/api/command/execute" -Body (New-OrderCreate ("SMOKE-Q-REFUSED-" + [guid]::NewGuid().ToString('N').Substring(0, 8)))
Add-Result 'POST :8093/api/command/execute is 404' ($status -eq 404) "status $status"

# 4. Telemetry labelled oms-query in Mimir
Write-Host "4. Mimir series for service_name=oms-query"
$found = $false
$deadline = (Get-Date).AddSeconds($MetricsTimeoutSeconds)
$selector = [uri]::EscapeDataString('{service_name="oms-query"}')
while (-not $found -and (Get-Date) -lt $deadline) {
    try {
        $series = Invoke-RestMethod -Uri "$Mimir/prometheus/api/v1/series?match[]=$selector" -TimeoutSec 10
        if ($series.data.Count -gt 0) { $found = $true; $count = $series.data.Count }
    } catch { }
    if (-not $found) { Start-Sleep -Seconds 5 }
}
Add-Result 'Mimir has service_name="oms-query" series' $found $(if ($found) { "$count series" } else { '' })

# 5. Authentication (SPEC-0097 AC-5)
Write-Host "5. bearer token required on the API, not on health"
$status = Get-Status -Uri "$Query/api/query/search"
Add-Result '8093 search with token 200' ($status -eq 200) "status $status"
$status = Get-Status -Uri "$Query/api/query/search" -NoToken
Add-Result '8093 search without token 401' ($status -eq 401) "status $status"
foreach ($base in @($Core, $Query)) {
    $status = Get-Status -Uri "$base/actuator/health" -NoToken
    Add-Result "$base/actuator/health without token 200" ($status -eq 200) "status $status"
}

$failed = @($Results | Where-Object { -not $_.Pass })
Write-Host ""
Write-Host ("{0} checks, {1} failed" -f $Results.Count, $failed.Count)
if ($failed.Count -gt 0) { exit 1 }
exit 0
