# Integration tests under CPU load: SPEC-0113 AC-1 and AC-2.
#   Starts -Spinners busy-spinning node processes (default 8: the SPEC-0113 load, 8 of the reference
#   laptop's 16 logical processors), checks that they run, then runs
#   `gradlew -p oms-core integrationTest --rerun --tests <each>` -Runs times. After each run it reads
#   build/test-results/integrationTest/TEST-*.xml, copies them to <Out>/run-<n>/ with the Gradle log,
#   and checks that every spinner is still alive.
#   A run passes only if Gradle exited 0, every requested class or method has results, there are
#   more than 0 tests with 0 failures, 0 errors and 0 skipped, and every spinner stayed alive.
#   Prints a PASS/FAIL line per run and writes <Out>/summary.tsv. Stops the spinners in any case.
# Exit 0 when every run passed, 1 otherwise. Needs Docker running and node on the PATH. Run from anywhere:
#   powershell -File oms-core/scripts/integration-load-harness.ps1                    # AC-1: the five classes, 5 runs
#   powershell -File oms-core/scripts/integration-load-harness.ps1 `
#       -Tests 'org.omslab.core.integration.TwoInstanceIntegrationTest.contentionLeavesNothingDeadLettered' -Runs 10   # AC-2
param(
    [string[]]$Classes = @(
        'org.omslab.core.integration.TwoInstanceIntegrationTest',
        'org.omslab.core.integration.ReplicaIntegrationTest',
        'org.omslab.core.integration.PointerOutboxIntegrationTest',
        'org.omslab.core.integration.OutboxNudgeIntegrationTest',
        'org.omslab.core.integration.OrderExecutionStagingIntegrationTest'),
    [string]$Tests = '',
    [int]$Runs = 5,
    [int]$Spinners = 8,
    [string]$Out = ''
)

$ErrorActionPreference = 'Continue'
$Core = Split-Path -Parent $PSScriptRoot
$ResultsDir = Join-Path $Core 'build\test-results\integrationTest'
if (-not $Out) {
    $Out = Join-Path $Core ("build\load-harness\" + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss'))
}
New-Item -ItemType Directory -Force $Out | Out-Null
$Filters = if ($Tests) { @($Tests) } else { $Classes }

# A filter's results: a class filter by its suite file, a method filter (Class.method) by that
# class's suite holding a testcase of that method.
function Test-FilterHasResults {
    param([string]$Filter, [object[]]$Suites)
    $direct = $Suites | Where-Object { $_.Name -eq $Filter }
    if ($direct) { return $true }
    $dot = $Filter.LastIndexOf('.')
    if ($dot -lt 0) { return $false }
    $class = $Filter.Substring(0, $dot)
    $method = $Filter.Substring($dot + 1)
    $suite = $Suites | Where-Object { $_.Name -eq $class }
    return [bool]($suite -and ($suite.Methods | Where-Object { $_ -eq $method -or $_ -like "$method(*" }))
}

function Read-Suites {
    $suites = @()
    foreach ($file in @(Get-ChildItem -Path $ResultsDir -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)) {
        [xml]$xml = Get-Content -Raw -Encoding UTF8 $file.FullName
        $s = $xml.testsuite
        $suites += [pscustomobject]@{
            Name = $s.name; Tests = [int]$s.tests; Failures = [int]$s.failures
            Errors = [int]$s.errors; Skipped = [int]$s.skipped
            Methods = @($s.testcase | ForEach-Object { $_.name })
            File = $file.FullName
        }
    }
    return $suites
}

$spinnerProcs = @()
$summary = New-Object System.Collections.Generic.List[string]
$summary.Add("run`tresult`tgradle_exit`ttests`tfailures`terrors`tskipped`tspinners_alive`tseconds`tmissing")
$allPassed = $true
# Keep the machine awake while the harness runs: a suspend in the middle of a run stalls the
# containers and the run, and says nothing about the tests. Released when this process exits.
Add-Type -Namespace OmsHarness -Name Power -MemberDefinition `
    '[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint flags);'
$ES_CONTINUOUS = [uint32]'0x80000000'
$ES_SYSTEM_REQUIRED = [uint32]'0x00000001'
[void][OmsHarness.Power]::SetThreadExecutionState($ES_CONTINUOUS -bor $ES_SYSTEM_REQUIRED)
try {
    for ($i = 0; $i -lt $Spinners; $i++) {
        $spinnerProcs += Start-Process -FilePath 'node' -ArgumentList '-e', '"for(;;){}"' -WindowStyle Hidden -PassThru
    }
    Start-Sleep -Milliseconds 500
    $alive = @($spinnerProcs | Where-Object { -not $_.HasExited }).Count
    Write-Host "load: $alive of $Spinners spinners running on $([Environment]::ProcessorCount) CPUs"
    if ($alive -ne $Spinners) {
        throw "only $alive of $Spinners spinners started"
    }

    $gradleArgs = @('-p', "`"$Core`"", 'integrationTest', '--rerun')
    foreach ($f in $Filters) { $gradleArgs += @('--tests', "`"$f`"") }

    for ($run = 1; $run -le $Runs; $run++) {
        $runDir = Join-Path $Out "run-$run"
        New-Item -ItemType Directory -Force $runDir | Out-Null
        $started = Get-Date
        & cmd /c "`"$(Join-Path $Core 'gradlew.bat')`" $($gradleArgs -join ' ') > `"$(Join-Path $runDir 'gradle.log')`" 2>&1"
        $exit = $LASTEXITCODE
        $seconds = [int]((Get-Date) - $started).TotalSeconds

        $suites = @(Read-Suites)
        foreach ($s in $suites) { Copy-Item $s.File $runDir }
        $tests = [int]($suites | Measure-Object -Property Tests -Sum).Sum
        $failures = [int]($suites | Measure-Object -Property Failures -Sum).Sum
        $errors = [int]($suites | Measure-Object -Property Errors -Sum).Sum
        $skipped = [int]($suites | Measure-Object -Property Skipped -Sum).Sum
        $missing = @($Filters | Where-Object { -not (Test-FilterHasResults $_ $suites) })
        $spinnersAlive = @($spinnerProcs | Where-Object { -not $_.HasExited }).Count

        $pass = ($exit -eq 0) -and ($missing.Count -eq 0) -and ($tests -gt 0) -and ($failures -eq 0) `
            -and ($errors -eq 0) -and ($skipped -eq 0) -and ($spinnersAlive -eq $Spinners)
        if (-not $pass) { $allPassed = $false }
        $result = if ($pass) { 'PASS' } else { 'FAIL' }
        Write-Host ("  run {0}/{1}: [{2}] exit {3}, {4} tests, {5} failures, {6} errors, {7} skipped, {8}/{9} spinners, {10} s{11}" -f `
                $run, $Runs, $result, $exit, $tests, $failures, $errors, $skipped, $spinnersAlive, $Spinners, $seconds, `
                $(if ($missing.Count) { ", no results for: $($missing -join ', ')" } else { '' }))
        $summary.Add("$run`t$result`t$exit`t$tests`t$failures`t$errors`t$skipped`t$spinnersAlive`t$seconds`t$($missing -join ',')")
    }
} catch {
    Write-Host "  [FAIL] $_"
    $allPassed = $false
} finally {
    foreach ($p in $spinnerProcs) {
        if (-not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue }
    }
    [void][OmsHarness.Power]::SetThreadExecutionState($ES_CONTINUOUS)
    $summary | Set-Content -Encoding utf8 (Join-Path $Out 'summary.tsv')
    Write-Host "summary: $(Join-Path $Out 'summary.tsv')"
}

if ($allPassed) { Write-Host 'ALL RUNS PASSED'; exit 0 } else { Write-Host 'SOME RUNS FAILED'; exit 1 }
