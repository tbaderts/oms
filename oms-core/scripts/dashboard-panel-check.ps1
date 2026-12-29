# Dashboard panel check (SPEC-0082 AC-7).
#
# Runs every panel query of the provisioned OMS dashboards against its datasource through Grafana,
# over the last -Minutes minutes, and prints one line per panel:
#   PASS   the query ran and returned data
#   EMPTY  the query ran and returned nothing
#   FAIL   the query errored
# Exits 1 on any FAIL, and on any EMPTY panel whose title is not in $MayBeEmpty: signals that only
# move on a rare event (a dead letter, a failure, end of day). The "or on() vector(0)" fallbacks are
# stripped before the query runs, so PASS means the metric itself has series. Run it after some
# traffic, e.g. after lgtm-smoke-test.ps1, which calls it.
#
# Usage: powershell -File oms-core/scripts/dashboard-panel-check.ps1 [-Minutes 15]
param(
    [int]$Minutes = 15,
    [string]$GrafanaUrl = 'http://localhost:3000',
    [string]$DashboardDir = (Join-Path $PSScriptRoot '..\grafana\dashboards')
)

$ErrorActionPreference = 'Stop'

# Panels that are legitimately empty on a healthy stack with ordinary traffic.
$MayBeEmpty = @(
    'Dead letters / s',
    'Dead letters by service (5 min)',
    'Unknown venues and pre-trade data refusals (15 min)',
    'Producer record errors / s',
    'Kafka producer record errors / s',
    'Task failures / s',
    'Processor errors / s',
    'Failed pipelines',
    'Pipeline failure ratio',
    'Event log gaps and inconsistencies',
    'Command log write failures',
    'Retention',
    'Instrument listing age',
    'End of day (last 24 h)',
    'Kafka consumer lag by topic',
    'HTTP server errors / s',
    'Slow pipelines (> 100 ms)',
    'Outbox stuck',
    'oms-core warnings and errors',
    'Warnings and errors',
    # SPEC-0133: counters that only move on a rare event
    'Dead letters (5 min)',
    'Streaming subscriber overflow (5 min)',
    'API authentication failures (5 min)',
    'Admin redrives (24 h)',
    'Projection rebuilds (24 h)',
    'Replica heartbeat failures (5 min)'
)

$password = if ($env:GF_SECURITY_ADMIN_PASSWORD) { $env:GF_SECURITY_ADMIN_PASSWORD } else { 'secret' }
$auth = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("admin:$password"))
$headers = @{ Authorization = "Basic $auth" }

$to = [DateTimeOffset]::UtcNow
$from = $to.AddMinutes(-$Minutes)
$fromMs = $from.ToUnixTimeMilliseconds()
$toMs = $to.ToUnixTimeMilliseconds()

function Expand-Query([string]$expr) {
    # The dashboard variables the OMS dashboards use, with the values a person would see first.
    # The " or on() vector(0)" fallback is removed: it always yields a series, so a misspelled
    # metric would otherwise PASS. Panels whose metric only appears after a rare event are on
    # $MayBeEmpty instead.
    ($expr -replace '\$__rate_interval', '1m' -replace '\$__range', "${Minutes}m" -replace '\$service_name', 'oms-core') `
        -replace '\s+or on\(\) vector\(0\)', ''
}

function Test-Target($target, $panelDatasource) {
    $ds = if ($target.datasource) { $target.datasource } else { $panelDatasource }
    switch ($ds.type) {
        'tempo' {
            $q = Expand-Query $target.query
            $url = "$GrafanaUrl/api/datasources/proxy/uid/$($ds.uid)/api/search?q=$([uri]::EscapeDataString($q))&limit=5&start=$($from.ToUnixTimeSeconds())&end=$($to.ToUnixTimeSeconds())"
            $r = Invoke-RestMethod -Uri $url -Headers $headers -TimeoutSec 20
            return @($r.traces).Count
        }
        default {
            $query = @{ refId = 'A'; datasource = @{ type = $ds.type; uid = $ds.uid }; maxDataPoints = 100; intervalMs = 15000 }
            if ($ds.type -eq 'loki') {
                $query.expr = Expand-Query $target.expr
                $query.queryType = 'range'
            } else {
                $query.expr = Expand-Query $target.expr
                if ($target.instant) { $query.instant = $true; $query.range = $false } else { $query.range = $true }
            }
            $body = @{ from = "$fromMs"; to = "$toMs"; queries = @($query) } | ConvertTo-Json -Depth 6
            $r = Invoke-RestMethod -Uri "$GrafanaUrl/api/ds/query" -Method Post -Headers $headers `
                -ContentType 'application/json' -Body $body -TimeoutSec 30
            $res = $r.results.A
            if ($res.error) { throw $res.error }
            $rows = 0
            foreach ($frame in @($res.frames)) {
                $values = @($frame.data.values)
                if ($values.Count -gt 0) { $rows += @($values[0]).Count }
            }
            return $rows
        }
    }
}

$failed = 0
$unexpectedEmpty = 0
$total = 0
foreach ($file in Get-ChildItem -Path $DashboardDir -Filter '*.json' | Sort-Object Name) {
    $dash = Get-Content $file.FullName -Raw | ConvertFrom-Json
    Write-Host "== $($dash.uid) ($($file.Name))"
    # A collapsed row keeps its panels inside it (SPEC-0133).
    $panels = foreach ($p in @($dash.panels)) { $p; if ($p.panels) { @($p.panels) } }
    foreach ($panel in @($panels)) {
        if ($panel.type -eq 'row' -or -not $panel.targets) { continue }
        $total++
        $rows = 0
        $err = $null
        foreach ($target in @($panel.targets)) {
            try { $rows += Test-Target $target $panel.datasource } catch { $err = $_.Exception.Message; break }
        }
        if ($err) {
            $failed++
            Write-Host ("  FAIL   {0} :: {1}" -f $panel.title, $err)
        } elseif ($rows -gt 0) {
            Write-Host ("  PASS   {0} ({1} values)" -f $panel.title, $rows)
        } elseif ($MayBeEmpty -contains $panel.title) {
            Write-Host ("  EMPTY  {0} (allowed)" -f $panel.title)
        } else {
            $unexpectedEmpty++
            Write-Host ("  EMPTY  {0} (NOT allowed)" -f $panel.title)
        }
    }
}

Write-Host ("panels={0} failed={1} unexpected-empty={2}" -f $total, $failed, $unexpectedEmpty)
if ($failed -gt 0 -or $unexpectedEmpty -gt 0) { exit 1 }
exit 0
