# Authentication smoke test: SPEC-0097 AC-6, SPEC-0105.
# Against the running compose stack (docker compose up -d --build), checks that the streaming
# service's snapshot calls to oms-core carry the subscriber's token:
#   1. an order is created on oms-core with a dev-tools token (OmsAuth.psm1, client oms-dev-tools);
#   2. once the order is LIVE (so no further event for it is published), an RSocket subscription to
#      orders.stream on oms-streaming-service, filtered on that clOrdId with includeSnapshot=true,
#      receives the order (tools/rsc-0.9.1.jar, the dev-tools token as bearer authentication
#      metadata, SPEC-0105). It can only come from the snapshot, which the streaming service reads
#      from oms-core's query API with that same token. The same subscription without a token is
#      refused (SPEC-0105);
#   3. oms-core refused no request meanwhile: its oms_api_authentication_failures_total counter
#      (every reason) did not move, and the streaming service logged no 401 or token failure.
# Exit 0 when every check passes, 1 otherwise. Run from anywhere:
#   powershell -File oms-core/scripts/auth-smoke-test.ps1
param(
    [string]$Core = 'http://localhost:8090',
    [string]$Stream = 'ws://localhost:7000/rsocket',
    [string]$Rsc = "$PSScriptRoot\..\..\tools\rsc-0.9.1.jar",
    [int]$StreamTimeoutSeconds = 30
)

$ErrorActionPreference = 'Continue'
$Results = New-Object System.Collections.Generic.List[object]
Import-Module "$PSScriptRoot\OmsAuth.psm1" -Force

function Add-Result {
    param([string]$Name, [bool]$Pass, [string]$Detail = '')
    $script:Results.Add([pscustomobject]@{ Name = $Name; Pass = $Pass; Detail = $Detail })
    Write-Host ("    [{0}] {1} {2}" -f $(if ($Pass) { 'PASS' } else { 'FAIL' }), $Name, $Detail)
}

Write-Host "SPEC-0097 authentication smoke test"
$since = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')

# Sum of oms-core's authentication failures, every reason (/actuator/prometheus needs oms-ops, SPEC-0098).
function Get-AuthFailures {
    $text = (Invoke-WebRequest -Uri "$Core/actuator/prometheus" -Headers (Get-OmsOpsAuthHeader) -UseBasicParsing -TimeoutSec 10).Content
    $sum = 0.0
    foreach ($line in ($text -split "`n")) {
        if ($line -match '^oms_api_authentication_failures_total\{[^}]*\}\s+(\S+)') { $sum += [double]$Matches[1] }
    }
    return $sum
}
$failuresBefore = Get-AuthFailures

# 1. An order created with a token
Write-Host "1. order created on oms-core with a dev-tools token"
$clOrdId = "SMOKE-AUTH-" + [guid]::NewGuid().ToString('N').Substring(0, 12)
$body = @"
{"type":"OrderCreateCmd","version":"1.0.0","order":{
  "sessionId":"SMOKE-AUTH","clOrdId":"$clOrdId","account":"ACC-SMOKE","handlInst":"AUTO",
  "securityIdSource":"ISIN","securityId":"US0378331005","symbol":"AAPL","side":"BUY",
  "ordType":"LIMIT","price":1.00,"priceType":"PER_UNIT","orderQty":10,"timeInForce":"DAY",
  "exDestination":"XSIM","settlCurrency":"USD"}}
"@
$orderId = $null
try {
    $result = Invoke-RestMethod -Method Post -Uri "$Core/api/command/execute" -ContentType 'application/json' `
        -Headers (Get-OmsAuthHeader) -Body $body -TimeoutSec 10
    $orderId = $result.id
    Add-Result 'order created' ($null -ne $orderId) "$orderId $clOrdId"
} catch {
    Add-Result 'order created' $false $_.Exception.Message
}

# 2. The order arrives on the stream's snapshot
Write-Host "2. orders.stream snapshot filtered on the clOrdId"
$found = $false
$output = ''
$live = $false
if ($orderId) {
    # A LIMIT 1.00 buy rests at the venue: once LIVE, nothing more is published for it.
    $deadline = (Get-Date).AddSeconds(30)
    while (-not $live -and (Get-Date) -lt $deadline) {
        try {
            $order = Invoke-RestMethod -Uri "$Core/api/query/orders/$orderId" -Headers (Get-OmsAuthHeader) -TimeoutSec 10
            $live = $order.state -eq 'LIVE'
        } catch { }
        if (-not $live) { Start-Sleep -Milliseconds 500 }
    }
    Add-Result 'order LIVE before subscribing' $live
}
# One orders.stream subscription through rsc; -Token adds bearer authentication metadata (SPEC-0105).
function Invoke-OrdersStream {
    param([string]$Data, [string]$Token)
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = 'java'
    $auth = if ($Token) { "--authBearer $Token " } else { '' }
    # Windows command-line quoting: a literal " inside an argument is \".
    $psi.Arguments = ('-jar "{0}" --stream --route orders.stream --take 1 {1}--data "{2}" {3}' -f `
        (Resolve-Path $Rsc), $auth, $Data.Replace('"', '\"'), $Stream)
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::Start($psi)
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    if (-not $process.WaitForExit($StreamTimeoutSeconds * 1000)) {
        $process.Kill()
        $process.WaitForExit()
    }
    return $stdout.Result + $stderr.Result
}
$anonymous = ''
if ($live) {
    $data = '{"filters":[{"field":"clOrdId","operator":"EQ","value":"' + $clOrdId + '"}],"includeSnapshot":true}'
    $output = Invoke-OrdersStream -Data $data -Token (Get-OmsToken)
    $found = $output.Contains($clOrdId)
    $anonymous = Invoke-OrdersStream -Data $data
}
$detail = if ($found) { 'received' } else { ($output -replace '\s+', ' ').Trim() }
if ($detail.Length -gt 300) { $detail = $detail.Substring(0, 300) }
Add-Result "order received on orders.stream within ${StreamTimeoutSeconds}s" $found $detail
if ($live) {
    $anonDetail = ($anonymous -replace '\s+', ' ').Trim()
    if ($anonDetail.Length -gt 200) { $anonDetail = $anonDetail.Substring(0, 200) }
    Add-Result 'orders.stream without a token refused (SPEC-0105)' (-not $anonymous.Contains($clOrdId)) $anonDetail
}

# 3. No request refused meanwhile
Write-Host "3. no authentication failure on oms-core or oms-streaming-service"
$failuresAfter = Get-AuthFailures
Add-Result 'oms-core authentication failures unchanged' ($failuresAfter -eq $failuresBefore) "before $failuresBefore, after $failuresAfter"
$streamLog = (docker compose logs --no-color --since $since streaming-service 2>$null) -join "`n"
$streamFailures = @($streamLog -split "`n" | Where-Object { $_ -match '(?i)401|unauthorized|token endpoint' })
Add-Result 'no 401 or token failure logged by oms-streaming-service' ($streamFailures.Count -eq 0) `
    $(if ($streamFailures.Count -gt 0) { $streamFailures[0] } else { '' })

$failed = @($Results | Where-Object { -not $_.Pass })
Write-Host ""
Write-Host ("{0} checks, {1} failed" -f $Results.Count, $failed.Count)
if ($failed.Count -gt 0) { exit 1 }
exit 0
