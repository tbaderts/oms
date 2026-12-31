# Infrastructure monitoring check (SPEC-0133): the cockpit health tiles, broker-side consumer lag,
# the Postgres panels, replication lag and the database alert, on the running compose stack.
# Results are labelled S133-AC-n after the ticket's acceptance criteria:
#   AC-1  every cockpit health tile of OMS Overview reads 1;
#   AC-2  a stopped service (exchange-simulator) and a stopped database (postgres-replica) read 0,
#         not empty, within 2 min while the other tiles stay 1, and 1 again after a start;
#   AC-3  with the simulator stopped and orders sent, its consumer group lags on the broker and the
#         lag panel of OMS Infrastructure shows it;
#   AC-4  the Postgres panels return series for both service_names;
#   AC-5  slot lag and heartbeat lag return data, and slot lag grows while the replica is down;
#   AC-8  with the replica down, the oms-database-down rule fires and alert-sink receives it.
# The tile and panel queries are read from the dashboard JSON, so this checks the real queries.
# It stops and starts exchange-simulator and postgres-replica, and always starts them again.
# Run it in a quiet window (no load run, no other session's verify).
#   powershell -File oms-core/scripts/infrastructure-monitoring-check.ps1 [-AdminPassword <pw>]
#
# NB: ErrorActionPreference stays Continue: docker compose writes progress to stderr (see
# lgtm-smoke-test.ps1).
param(
    # Must match the GF_SECURITY_ADMIN_PASSWORD default in docker-compose.yml
    [string]$AdminPassword = $(if ($env:GF_SECURITY_ADMIN_PASSWORD) { $env:GF_SECURITY_ADMIN_PASSWORD } else { 'secret' }),
    [string]$MimirUrl = 'http://localhost:9009/prometheus',
    [string]$GrafanaUrl = 'http://localhost:3000',
    [string]$OmsUrl = 'http://localhost:8090'
)

$ErrorActionPreference = 'Continue'
$RepoRoot = (Resolve-Path "$PSScriptRoot\..\..").Path
Set-Location $RepoRoot
# oms-core's API needs a bearer token (SPEC-0097): Get-OmsAuthHeader fetches one from keycloak.
Import-Module "$PSScriptRoot\OmsAuth.psm1" -Force

$Dashboards = Join-Path $RepoRoot 'oms-core\grafana\dashboards'
$auth = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("admin:$AdminPassword"))
$GrafanaHeaders = @{ Authorization = "Basic $auth" }
$script:Results = New-Object System.Collections.Generic.List[object]

function Add-Result {
    param([string]$Ac, [string]$Name, [bool]$Pass, [string]$Detail = '')
    $script:Results.Add([pscustomobject]@{ Ac = $Ac; Name = $Name; Pass = $Pass; Detail = $Detail })
    Write-Host ("    [{0}] {1} {2} {3}" -f $(if ($Pass) { 'PASS' } else { 'FAIL' }), $Ac, $Name, $Detail)
}

# Invoke $Probe every 5 s until it returns a truthy value or the timeout expires.
function Wait-Until {
    param([scriptblock]$Probe, [int]$TimeoutSeconds = 60, [string]$Because = '')
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    Write-Host "    waiting (up to ${TimeoutSeconds}s): $Because"
    while ($true) {
        $ok = $false
        try { $ok = & $Probe } catch { $ok = $false }
        if ($ok) { return $true }
        if ((Get-Date) -ge $deadline) { return $false }
        Start-Sleep -Seconds 5
    }
}

# An instant Mimir query; returns @( @{ labels; value } ), empty when there is no series.
function Invoke-Mimir {
    param([string]$Query)
    $q = $Query -replace '\$__rate_interval', '1m' -replace '\$__range', '15m'
    $r = Invoke-RestMethod -Uri "$MimirUrl/api/v1/query" -Body @{ query = $q } -TimeoutSec 15 -ErrorAction Stop
    if ($r.status -ne 'success') { throw "query failed: $q" }
    @($r.data.result | ForEach-Object { [pscustomobject]@{ Labels = $_.metric; Value = [double]$_.value[1] } })
}

function Get-Panel {
    param([string]$Dashboard, [string]$Title)
    $dash = Get-Content (Join-Path $Dashboards "$Dashboard.json") -Raw | ConvertFrom-Json
    $panel = @($dash.panels | Where-Object { $_.title -eq $Title })[0]
    if (-not $panel) { throw "no panel '$Title' on $Dashboard" }
    $panel
}

function Get-TileValue {
    param([string]$Title)
    $result = @(Invoke-Mimir (Get-Panel 'oms-overview' $Title).targets[0].expr)
    if ($result.Count -eq 0) { return $null } # empty: what AC-2 forbids
    $result[0].Value
}

$Tiles = @('oms-core', 'oms-query', 'oms-streaming-service', 'oms-exchange-simulator', 'oms-price-service',
    'Kafka broker', 'Postgres primary', 'Postgres replica')

function Test-Tiles {
    param([string]$Down)
    # every tile 1, except $Down which must be 0 (not empty)
    foreach ($tile in $Tiles) {
        $v = Get-TileValue $tile
        $want = if ($tile -eq $Down) { 0 } else { 1 }
        if ($null -eq $v -or $v -ne $want) { $script:tileState = "$tile=$v"; return $false }
    }
    $script:tileState = 'as expected'
    $true
}

function Send-Orders {
    param([int]$Count)
    $sent = 0
    for ($i = 0; $i -lt $Count; $i++) {
        $clOrdId = 'CL-s133-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
        $order = '{"type":"OrderCreateCmd","apiVersion":"1.0.0","order":{"sessionId":"SES-S133","clOrdId":"' + $clOrdId + '","symbol":"AAPL","account":"ACC-SMOKE","ordType":"MARKET","orderQty":10,"side":"BUY"}}'
        try {
            Invoke-RestMethod -Uri "$OmsUrl/api/command/execute" -Method Post -ContentType 'application/json' `
                -Headers (Get-OmsAuthHeader) -Body $order -TimeoutSec 10 -ErrorAction Stop | Out-Null
            $sent++
        } catch { }
    }
    $sent
}

function Stop-ComposeService { param([string]$Svc) & docker compose stop $Svc *> $null; $LASTEXITCODE -eq 0 }
function Start-ComposeService { param([string]$Svc) & docker compose start $Svc *> $null; $LASTEXITCODE -eq 0 }

$stopped = New-Object System.Collections.Generic.List[string]
try {
    Write-Host '== S133-AC-1: every health tile reads 1'
    $ok = Wait-Until { Test-Tiles '' } 120 'all eight cockpit tiles UP'
    Add-Result 'S133-AC-1' 'all eight cockpit health tiles read 1' $ok $script:tileState

    Write-Host '== S133-AC-4: Postgres panels for primary and replica'
    foreach ($title in @('Connections', 'Commits and rollbacks / s', 'Deadlocks (5 min)', 'Database size', 'Cache hit ratio')) {
        # rates need two scrapes after a database (re)start, so wait for them
        $expr = (Get-Panel 'oms-infrastructure' $title).targets[0].expr
        $script:names = @()
        $both = Wait-Until {
            $script:names = @((Invoke-Mimir $expr) | ForEach-Object { $_.Labels.service_name } | Sort-Object -Unique)
            ($script:names -contains 'postgres') -and ($script:names -contains 'postgres-replica')
        } 120 "$title returns both databases"
        Add-Result 'S133-AC-4' "$title returns postgres and postgres-replica" $both ($script:names -join ',')
    }

    Write-Host '== S133-AC-5: replication lag panels return data'
    $slotExpr = (Get-Panel 'oms-infrastructure' 'Replication slot lag').targets[0].expr
    $slot = @(Invoke-Mimir $slotExpr)
    Add-Result 'S133-AC-5' 'Replication slot lag returns data' ($slot.Count -gt 0) "slots=$($slot.Count)"
    $heartbeat = @(Invoke-Mimir (Get-Panel 'oms-infrastructure' 'Heartbeat replication lag').targets[0].expr)
    Add-Result 'S133-AC-5' 'Heartbeat replication lag returns data' ($heartbeat.Count -gt 0) "lag=$(@($heartbeat | ForEach-Object { $_.Value }) -join ',') ms"

    Write-Host '== S133-AC-2 and AC-3: exchange-simulator stopped'
    $stopped.Add('exchange-simulator')
    Add-Result 'S133-AC-2' 'docker compose stop exchange-simulator' (Stop-ComposeService 'exchange-simulator')
    $ok = Wait-Until { Test-Tiles 'oms-exchange-simulator' } 120 'simulator tile 0, the others 1'
    Add-Result 'S133-AC-2' 'oms-exchange-simulator tile reads 0 within 120 s, others 1' $ok $script:tileState

    $sent = Send-Orders 20
    Add-Result 'S133-AC-3' 'orders sent through oms-core while the simulator is down' ($sent -gt 0) "sent=$sent"
    $lagExpr = 'sum(kafka_consumergroup_lag{service_name="kafka", consumergroup="exchange-simulator"})'
    $script:lag = $null
    $ok = Wait-Until { $script:lag = @(Invoke-Mimir $lagExpr)[0].Value; $script:lag -gt 0 } 120 'exchange-simulator group lag > 0 on the broker'
    Add-Result 'S133-AC-3' 'broker-side lag of consumer group exchange-simulator > 0' $ok "lag=$script:lag"
    $panelLag = @(Invoke-Mimir (Get-Panel 'oms-infrastructure' 'Consumer-group lag by group and topic').targets[0].expr |
        Where-Object { $_.Labels.consumergroup -eq 'exchange-simulator' -and $_.Value -gt 0 })
    Add-Result 'S133-AC-3' 'the lag panel shows exchange-simulator lagging' ($panelLag.Count -gt 0) "series=$($panelLag.Count)"

    Add-Result 'S133-AC-2' 'docker compose start exchange-simulator' (Start-ComposeService 'exchange-simulator')
    $null = $stopped.Remove('exchange-simulator')
    $ok = Wait-Until { Test-Tiles '' } 120 'simulator tile back to 1'
    Add-Result 'S133-AC-2' 'oms-exchange-simulator tile reads 1 again within 120 s' $ok $script:tileState

    Write-Host '== S133-AC-2, AC-5 and AC-8: postgres-replica stopped'
    $before = (@(Invoke-Mimir $slotExpr) | Measure-Object -Property Value -Maximum).Maximum
    $since = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    $stopped.Add('postgres-replica')
    Add-Result 'S133-AC-2' 'docker compose stop postgres-replica' (Stop-ComposeService 'postgres-replica')
    $ok = Wait-Until { Test-Tiles 'Postgres replica' } 120 'replica tile 0, the others 1'
    Add-Result 'S133-AC-2' 'Postgres replica tile reads 0 within 120 s, others 1' $ok $script:tileState

    $sent = Send-Orders 20
    $script:after = $null
    $ok = Wait-Until { $script:after = (@(Invoke-Mimir $slotExpr) | Measure-Object -Property Value -Maximum).Maximum; $script:after -gt $before } 120 'slot lag above its value before the stop'
    Add-Result 'S133-AC-5' 'replication slot lag grows while the replica is down' $ok "before=$before after=$script:after bytes, orders=$sent"

    $script:alerts = ''
    $firing = Wait-Until {
        $r = Invoke-RestMethod -Uri "$GrafanaUrl/api/prometheus/grafana/api/v1/rules" -Headers $GrafanaHeaders -TimeoutSec 15 -ErrorAction Stop
        $rule = @($r.data.groups | ForEach-Object { $_.rules } | Where-Object { $_.name -eq 'OMS database unreachable' })[0]
        $hits = @($rule.alerts | Where-Object { $_.state -match '^(?i)(alerting|firing)$' -and $_.labels.service_name -eq 'postgres-replica' -and $_.labels.severity -eq 'critical' })
        $script:alerts = "state=$($rule.state) alerts=$(@($rule.alerts | ForEach-Object { "$($_.labels.service_name)/$($_.state)" }) -join ',')"
        ($rule.state -eq 'firing') -and ($hits.Count -gt 0)
    } 240 'rule OMS database unreachable firing for postgres-replica'
    Add-Result 'S133-AC-8' 'OMS database unreachable is Firing for service_name=postgres-replica, severity=critical' $firing $script:alerts

    $script:posts = 0
    $notified = Wait-Until {
        $logs = (& docker logs alert-sink --since $since 2>&1) -join "`n"
        $script:posts = ([regex]::Matches($logs, '\[FIRING:\d+\] OMS database unreachable')).Count
        $script:posts -gt 0
    } 120 'alert-sink received a FIRING notification naming OMS database unreachable'
    Add-Result 'S133-AC-8' 'alert-sink received a FIRING webhook POST naming OMS database unreachable' $notified "mentions=$script:posts"

    Add-Result 'S133-AC-2' 'docker compose start postgres-replica' (Start-ComposeService 'postgres-replica')
    $null = $stopped.Remove('postgres-replica')
    $ok = Wait-Until { Test-Tiles '' } 120 'replica tile back to 1'
    Add-Result 'S133-AC-2' 'Postgres replica tile reads 1 again within 120 s' $ok $script:tileState
} finally {
    foreach ($svc in @($stopped)) {
        Write-Host "    restarting $svc"
        Start-ComposeService $svc | Out-Null
    }
}

$failed = @($script:Results | Where-Object { -not $_.Pass })
Write-Host ("checks={0} failed={1}" -f $script:Results.Count, $failed.Count)
if ($failed.Count -gt 0) { exit 1 }
exit 0
