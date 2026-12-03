# Test task split check: SPEC-0091 AC-1, AC-3 and AC-4.
#   unit-no-docker: oms-core `gradlew test --rerun` passes, its results have no failure and no skip
#                   (but the opt-in load suite), and Docker reports no Testcontainers container
#                   created while it ran (docker events, label org.testcontainers) (AC-1);
#   canary:         `gradlew integrationTest --tests *TestSplitCanaryTest check -x test -PtestSplitCanary` fails, and
#                   the failure is the integrationTest task's (AC-3);
#   aggregates:     the root `buildAll` (and root `build`) runs every build's assemble and test and not
#                   oms-core's integrationTest; `checkAll` runs integrationTest (AC-4), by dry run.
#   The canary step also checks that `check` runs integrationTest, by dry run.
# The canary step leaves only the canary in build/test-results/integrationTest; run the full
# `gradlew check` afterwards for test-split-report.mjs.
# Exit 0 when every step passes, 1 otherwise. Needs Docker running. Run from anywhere:
#   powershell -File oms-core/scripts/test-split-check.ps1 [-Steps unit-no-docker,canary,aggregates]
param(
    [string[]]$Steps = @('unit-no-docker', 'canary', 'aggregates')
)

$ErrorActionPreference = 'Continue'
$Core = Split-Path -Parent $PSScriptRoot
$Root = Split-Path -Parent $Core
$Results = New-Object System.Collections.Generic.List[object]

function Add-Result {
    param([string]$Name, [bool]$Pass, [string]$Detail = '')
    $script:Results.Add([pscustomobject]@{ Name = $Name; Pass = $Pass; Detail = $Detail })
    Write-Host ("    [{0}] {1} {2}" -f $(if ($Pass) { 'PASS' } else { 'FAIL' }), $Name, $Detail)
}

# Runs gradlew in a directory; returns its exit code and output lines.
function Invoke-Gradle {
    param([string]$Dir, [string[]]$Arguments)
    # By full path and -p: a child process starts in the process's directory, not Push-Location's.
    $output = & cmd /c "`"$(Join-Path $Dir 'gradlew.bat')`" -p `"$Dir`" $($Arguments -join ' ') 2>&1"
    return [pscustomobject]@{ Exit = $LASTEXITCODE; Output = @($output | ForEach-Object { "$_" }) }
}

if ($Steps -contains 'unit-no-docker') {
    Write-Host 'unit-no-docker (AC-1)'
    $since = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() - 1
    $run = Invoke-Gradle $Core @('test', '--rerun')
    $until = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() + 1
    Add-Result 'gradlew test passes' ($run.Exit -eq 0) "exit $($run.Exit)"
    & node (Join-Path $PSScriptRoot 'test-split-report.mjs') --tasks test | ForEach-Object { Write-Host "      $_" }
    Add-Result 'its results have no failure and no unexpected skip' ($LASTEXITCODE -eq 0)
    $created = @(& docker events --since $since --until $until --filter 'label=org.testcontainers' `
            --filter 'event=create' --format '{{.Actor.Attributes.image}}' 2>&1)
    Add-Result 'no Testcontainers container created during the run' ($LASTEXITCODE -eq 0 -and $created.Count -eq 0) `
        $(if ($created.Count) { "created: $($created -join ', ')" } else { '' })
}

if ($Steps -contains 'canary') {
    Write-Host 'canary (AC-3)'
    # check itself depends on integrationTest; the run below names integrationTest only to filter it.
    $graph = (Invoke-Gradle $Core @('check', '--dry-run')).Output -join "`n"
    Add-Result 'check runs integrationTest' ($graph -match ':integrationTest SKIPPED')
    $run = Invoke-Gradle $Core @('integrationTest', '--tests', '*TestSplitCanaryTest', 'check', '-x', 'test', '-PtestSplitCanary')
    $text = $run.Output -join "`n"
    Add-Result 'check fails when an integration test fails' ($run.Exit -ne 0) "exit $($run.Exit)"
    Add-Result 'the failing task is integrationTest' `
        ($text -match "Task :integrationTest FAILED" -or $text -match "Execution failed for task ':integrationTest'")
}

if ($Steps -contains 'aggregates') {
    Write-Host 'aggregates (AC-4)'
    $build = (Invoke-Gradle $Root @('buildAll', '--dry-run')).Output -join "`n"
    foreach ($module in @('oms-contracts', 'oms-core', 'oms-streaming-service', 'oms-exchange-simulator', 'oms-price-service', 'oms-ui')) {
        foreach ($task in @(":${module}:assemble", ":${module}:test")) {
            Add-Result "buildAll runs $task" ($build -match [regex]::Escape("$task SKIPPED"))
        }
    }
    Add-Result 'buildAll does not run :oms-core:integrationTest' (-not ($build -match ':oms-core:integrationTest'))
    # Root build delegates to buildAll; the base plugin's build -> check must not pull in checkAll.
    $rootBuild = (Invoke-Gradle $Root @('build', '--dry-run')).Output -join "`n"
    Add-Result 'root build does not run :oms-core:integrationTest' (-not ($rootBuild -match ':oms-core:integrationTest'))
    Add-Result 'root build runs :oms-core:test' ($rootBuild -match ':oms-core:test SKIPPED')
    $check = (Invoke-Gradle $Root @('checkAll', '--dry-run')).Output -join "`n"
    Add-Result 'checkAll runs :oms-core:integrationTest' ($check -match ':oms-core:integrationTest SKIPPED')
}

$failed = @($Results | Where-Object { -not $_.Pass })
Write-Host ("{0} checks, {1} failed" -f $Results.Count, $failed.Count)
exit $(if ($failed.Count -eq 0) { 0 } else { 1 })
