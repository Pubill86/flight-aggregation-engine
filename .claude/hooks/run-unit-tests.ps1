# Stop hook: runs the unit tests (surefire, no Testcontainers ITs) of the Maven modules
# whose Java files changed during the turn, as queued by format-java.ps1. On failure it
# blocks the stop and returns the failing output so Claude fixes it.
# Loop safety: the queue is cleared before each run, so the hook blocks again only after
# a new Java edit, and it stops blocking after 3 consecutive failures.

$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [Text.Encoding]::UTF8
$null = [Console]::In.ReadToEnd()

$root = if ($env:CLAUDE_PROJECT_DIR) { $env:CLAUDE_PROJECT_DIR } else { (Resolve-Path "$PSScriptRoot\..\..").Path }
$state = Join-Path $root '.claude\hooks\state'
$pending = Join-Path $state 'tests.pending'
$failures = Join-Path $state 'tests.failures'
if (-not (Test-Path -LiteralPath $pending)) { exit 0 }

$files = @(Get-Content -LiteralPath $pending -Encoding UTF8 | Where-Object { $_ } | Sort-Object -Unique)
Remove-Item -LiteralPath $pending -Force
if ($files.Count -eq 0) { exit 0 }

$modules = @($files | ForEach-Object { ($_ -split '[\\/]')[0] } | Sort-Object -Unique)
# -am builds the upstream modules from source, so a domain change cannot pass against a stale jar.
# Native stderr (JVM warnings) must not become a terminating error in PowerShell 5.1.
$ErrorActionPreference = 'Continue'
Push-Location $root
try {
    $output = & mvn -q -o test -pl ($modules -join ',') -am 2>&1 |
              ForEach-Object { "$_" } |
              Where-Object { $_ -notmatch '^WARNING:|^System.Management.Automation.RemoteException$' }
    $code = $LASTEXITCODE
} finally {
    Pop-Location
}

if ($code -eq 0) {
    Remove-Item -LiteralPath $failures -Force -ErrorAction SilentlyContinue
    @{ systemMessage = "Unit tests passed: $($modules -join ', ')." } | ConvertTo-Json -Compress
    exit 0
}

$count = 1
if (Test-Path -LiteralPath $failures) { $count = [int](Get-Content -LiteralPath $failures -Raw) + 1 }
Set-Content -LiteralPath $failures -Value $count -Encoding ASCII

$summary = ($output | Where-Object { $_ -match '\[ERROR\]|FAIL|expected|Exception' } | Select-Object -First 40) -join "`n"
if ($count -gt 3) {
    Remove-Item -LiteralPath $failures -Force
    @{ systemMessage = "Unit tests still fail in $($modules -join ', ') after 3 attempts; stopping without blocking." } |
        ConvertTo-Json -Compress
    exit 0
}

@{
    decision = 'block'
    reason   = "Unit tests failed (mvn -o test -pl $($modules -join ',') -am, attempt $count of 3). Fix the cause, not the test, unless the test is wrong:`n$summary"
} | ConvertTo-Json -Compress
exit 0
