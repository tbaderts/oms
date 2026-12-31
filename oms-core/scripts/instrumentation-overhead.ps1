# Instrumentation overhead measurement for SPEC-0082 AC-8.
#
# Sends -Orders OrderCreateCmd requests to the running oms-core (compose stack, sampling 1.0), waits
# for the metrics to be pushed, then reads p99 of oms_order_oms_processing_time over the run window
# from Mimir. Run it once on the build before the instrumentation (baseline) and once after; AC-8
# holds when after <= max(baseline * 1.10, baseline + 2 ms).
#
# Also records the client-side HTTP round trip (p50/p95/p99) of the command requests, a secondary
# signal with finer resolution than the histogram buckets.
#
# Usage: powershell -File oms-core/scripts/instrumentation-overhead.ps1 -Orders 500 -Out <file.json>
#        [-Baseline <baseline.json>]   compare with a baseline and exit 1 when AC-8 fails
param(
    [int]$Orders = 500,
    [Parameter(Mandatory = $true)][string]$Out,
    [string]$Baseline = '',
    [string]$OmsUrl = 'http://localhost:8090',
    [string]$MimirUrl = 'http://localhost:9009/prometheus'
)

$ErrorActionPreference = 'Stop'
# oms-core's API needs a bearer token (SPEC-0097): Get-OmsAuthHeader fetches one from keycloak.
Import-Module "$PSScriptRoot\OmsAuth.psm1" -Force

function Get-Percentile([double[]]$values, [double]$p) {
    $sorted = $values | Sort-Object
    $idx = [Math]::Ceiling($p * $sorted.Count) - 1
    if ($idx -lt 0) { $idx = 0 }
    [Math]::Round($sorted[$idx], 3)
}

function Invoke-Mimir([string]$query, [double]$at) {
    $r = Invoke-RestMethod -Uri "$MimirUrl/api/v1/query" -Body @{ query = $query; time = "$at" } -TimeoutSec 15
    @($r.data.result)
}

$health = (Invoke-WebRequest -Uri "$OmsUrl/actuator/health" -UseBasicParsing -TimeoutSec 10).StatusCode
if ($health -ne 200) { Write-Error "oms-core is not healthy at $OmsUrl (status $health)" }

# Warm-up: JIT, connection pools and Kafka metadata, excluded from the window.
$runId = [guid]::NewGuid().ToString('N').Substring(0, 10)
for ($i = 0; $i -lt 20; $i++) {
    $body = '{"type":"OrderCreateCmd","apiVersion":"1.0.0","order":{"sessionId":"SES-PERF","clOrdId":"CL-warm-' + $runId + '-' + $i + '","symbol":"AAPL","account":"ACC-PERF","ordType":"MARKET","orderQty":10,"side":"BUY"}}'
    Invoke-RestMethod -Uri "$OmsUrl/api/command/execute" -Method Post -ContentType 'application/json' -Headers (Get-OmsAuthHeader) -Body $body -TimeoutSec 10 | Out-Null
}
# Let the warm-up fall into a metric step of its own.
Start-Sleep -Seconds 20

$start = [DateTimeOffset]::UtcNow
$latencies = New-Object System.Collections.Generic.List[double]
$failures = 0
for ($i = 0; $i -lt $Orders; $i++) {
    $body = '{"type":"OrderCreateCmd","apiVersion":"1.0.0","order":{"sessionId":"SES-PERF","clOrdId":"CL-perf-' + $runId + '-' + $i + '","symbol":"AAPL","account":"ACC-PERF","ordType":"MARKET","orderQty":10,"side":"BUY"}}'
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        Invoke-RestMethod -Uri "$OmsUrl/api/command/execute" -Method Post -ContentType 'application/json' -Headers (Get-OmsAuthHeader) -Body $body -TimeoutSec 10 | Out-Null
    } catch { $failures++ }
    $sw.Stop()
    $latencies.Add($sw.Elapsed.TotalMilliseconds)
}
$end = [DateTimeOffset]::UtcNow

# Two OTLP push steps (15 s each) plus the outbox drain, so the whole run is in Mimir. The query is
# evaluated at end + 40 s over a window that starts at the run's start: the warm-up lies before it.
# Mimir lags the push by up to a step or two, so wait well past the evaluation time.
Start-Sleep -Seconds 100
$evalAt = $end.ToUnixTimeSeconds() + 40
$windowSec = [int]($evalAt - $start.ToUnixTimeSeconds())

$q = "histogram_quantile(0.99, sum by (le) (increase(oms_order_oms_processing_time_bucket{service_name=`"oms-core`"}[${windowSec}s])))"
# @() at the call site: PowerShell 5.1 unrolls a function's array output, so a single result would
# come back as a bare object without .Count.
$res = @(Invoke-Mimir $q $evalAt)
# The OTLP registry's base time unit is milliseconds, so the histogram's le bounds already are ms.
$p99Ms = if ($res.Count -gt 0 -and $res[0].value[1] -ne 'NaN') { [Math]::Round([double]$res[0].value[1], 3) } else { $null }
$countQ = "sum(increase(oms_order_oms_processing_time_count{service_name=`"oms-core`"}[${windowSec}s]))"
$cnt = @(Invoke-Mimir $countQ $evalAt)
$samples = if ($cnt.Count -gt 0) { [Math]::Round([double]$cnt[0].value[1]) } else { 0 }

$result = [ordered]@{
    orders          = $Orders
    failures        = $failures
    windowStartUtc  = $start.ToString('o')
    windowEndUtc    = $end.ToString('o')
    windowSeconds   = $windowSec
    metricSamples   = $samples
    p99Ms           = $p99Ms
    httpP50Ms       = Get-Percentile $latencies.ToArray() 0.50
    httpP95Ms       = Get-Percentile $latencies.ToArray() 0.95
    httpP99Ms       = Get-Percentile $latencies.ToArray() 0.99
    query           = $q
}

$dir = Split-Path -Parent $Out
if ($dir -and -not (Test-Path $dir)) { New-Item -ItemType Directory -Force $dir | Out-Null }
$result | ConvertTo-Json | Out-File -FilePath $Out -Encoding utf8
$result | ConvertTo-Json

if ($null -eq $p99Ms -or $failures -gt 0) {
    Write-Host "FAIL: no p99 from Mimir or $failures failed request(s)"
    exit 1
}

if ($Baseline) {
    $base = Get-Content $Baseline -Raw | ConvertFrom-Json
    $limit = [Math]::Max($base.p99Ms * 1.10, $base.p99Ms + 2)
    $ok = $p99Ms -le $limit
    Write-Host ("AC-8: baseline p99 {0} ms, after p99 {1} ms, limit {2} ms -> {3}" -f $base.p99Ms, $p99Ms, [Math]::Round($limit, 3), $(if ($ok) { 'PASS' } else { 'FAIL' }))
    if (-not $ok) { exit 1 }
}
exit 0
