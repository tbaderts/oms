# Clears order data from the OMS database so a local stack starts from an empty blotter.
#
# Truncates the transactional tables: orders, executions, the event log (order_events with its
# partitions and order_event_keys), the outbox (dead letters included) and the command log.
# Keeps the reference data (account, account_limit, instrument), the Liquibase tables,
# replication_heartbeat and archived_order_ids. The ids of the orders it truncates are not recorded
# there: a create that brings one of them is accepted, and clashes on a replica that kept the order.
#
# Sequences are NOT reset, on purpose. Publication oms_history replicates inserts and updates only
# (SPEC-0052), so the archive replica keeps every row the primary truncates. If ids started again
# at 1, the next order would collide with an archived one on the replica and halt replication.
# Pass -IncludeReplica to clear the replica's copies as well.
#
# Without -Execute it only shows the row counts it would remove. Runs against the compose
# containers through docker exec, so no password is needed. Best run with oms-core idle: TRUNCATE
# waits for running transactions. Kafka topics are not touched, so a consumer that replays them
# (e.g. the blotter stream) can still show old orders until they age out.
#
#   powershell -File oms-core/scripts/db-cleanup.ps1                          # dry run
#   powershell -File oms-core/scripts/db-cleanup.ps1 -Execute                 # clear the primary
#   powershell -File oms-core/scripts/db-cleanup.ps1 -Execute -IncludeReplica # and the replica
# Exit 0 on success, 1 on any error.
param(
    [switch]$Execute,
    [switch]$IncludeReplica,
    [switch]$Force,
    [string]$Container = 'postgres',
    [string]$Database = 'postgres',
    [string]$User = 'postgres',
    [string]$ReplicaContainer = 'postgres-replica',
    [string]$ReplicaDatabase = 'oms_replica',
    [string]$ReplicaUser = 'postgres'
)

$ErrorActionPreference = 'Stop'

# Order matters only for the report; TRUNCATE takes them in one statement.
$Tables = @(
    'orders',
    'executions',
    'order_events',
    'order_event_keys',
    'outbox',
    'command_log'
)

function Invoke-Psql {
    param([string]$Ctr, [string]$Db, [string]$Usr, [string]$Sql)
    $out = $Sql | docker exec -i $Ctr psql -U $Usr -d $Db -v ON_ERROR_STOP=1 -At -q -f - 2>&1
    if ($LASTEXITCODE -ne 0) { throw "psql on ${Ctr}/${Db} failed: $out" }
    return $out
}

# The tables of $Tables present in the database: a missing one (older schema) is skipped.
function Get-PresentTables {
    param([string]$Ctr, [string]$Db, [string]$Usr)
    $list = ($Tables | ForEach-Object { "'$_'" }) -join ','
    $sql = "SELECT relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace " +
           "WHERE n.nspname = 'public' AND c.relkind IN ('r','p') AND relname IN ($list);"
    $present = @(Invoke-Psql $Ctr $Db $Usr $sql | Where-Object { $_ })
    return @($Tables | Where-Object { $present -contains $_ })
}

function Show-Counts {
    param([string]$Ctr, [string]$Db, [string]$Usr, [string[]]$Present)
    $sql = ($Present | ForEach-Object { "SELECT '$_', count(*) FROM $_;" }) -join "`n"
    Invoke-Psql $Ctr $Db $Usr $sql | ForEach-Object {
        $name, $count = $_ -split '\|'
        Write-Host ("    {0,-28} {1,10}" -f $name, $count)
    }
}

function Clear-Database {
    param([string]$Label, [string]$Ctr, [string]$Db, [string]$Usr)
    Write-Host "$Label ($Ctr/$Db)"
    $present = Get-PresentTables $Ctr $Db $Usr
    if ($present.Count -eq 0) { Write-Host '    no OMS tables found, nothing to do'; return }
    Show-Counts $Ctr $Db $Usr $present
    if (-not $Execute) { return }
    # One statement, one transaction: all tables are emptied or none. No CASCADE, so a foreign key
    # from a kept table would fail the run instead of silently emptying that table too.
    Invoke-Psql $Ctr $Db $Usr ("SET lock_timeout = '10s'; TRUNCATE TABLE " + ($present -join ', ') + ';') | Out-Null
    Write-Host '    truncated'
}

try {
    $targets = @(@{ Label = 'Primary'; Ctr = $Container; Db = $Database; Usr = $User })
    if ($IncludeReplica) {
        $targets += @{ Label = 'Replica'; Ctr = $ReplicaContainer; Db = $ReplicaDatabase; Usr = $ReplicaUser }
    }

    if ($Execute -and -not $Force) {
        $names = ($targets | ForEach-Object { "$($_.Ctr)/$($_.Db)" }) -join ' and '
        $answer = Read-Host "Delete all orders, executions, events, outbox and command log in $names? Type 'yes'"
        if ($answer -ne 'yes') { Write-Host 'Aborted.'; exit 1 }
    }

    foreach ($t in $targets) { Clear-Database $t.Label $t.Ctr $t.Db $t.Usr }

    if (-not $Execute) { Write-Host "`nDry run: nothing deleted. Re-run with -Execute to clear these tables." }
    exit 0
} catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
