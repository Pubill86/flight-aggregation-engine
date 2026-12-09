# PostToolUse hook for Edit, MultiEdit and Write: formats the edited Java file with
# Spotless (palantir-java-format, configured in the root pom.xml) and queues it for
# the Stop hooks (unit tests and documentation check). Other files are ignored.
# Runs Maven offline (-o): the Spotless plugin must already be in the local repository.

$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [Text.Encoding]::UTF8

$payload = [Console]::In.ReadToEnd() | ConvertFrom-Json
$file = [string]$payload.tool_input.file_path
if (-not $file.EndsWith('.java', [StringComparison]::OrdinalIgnoreCase)) { exit 0 }
if (-not (Test-Path -LiteralPath $file)) { exit 0 }

$root = if ($env:CLAUDE_PROJECT_DIR) { $env:CLAUDE_PROJECT_DIR } else { (Resolve-Path "$PSScriptRoot\..\..").Path }
$root = [IO.Path]::GetFullPath($root).TrimEnd('\', '/')
$full = [IO.Path]::GetFullPath($file)
if (-not $full.StartsWith($root + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) { exit 0 }

$relative = $full.Substring($root.Length + 1)
$parts = $relative -split '[\\/]'
$modules = @('domain', 'application', 'infrastructure', 'mock-providers')
if ($parts.Length -lt 2 -or $modules -notcontains $parts[0] -or $parts -contains 'target') { exit 0 }
$module = $parts[0]

# Queue the file for the Stop hooks; each hook owns and clears its own list.
$state = Join-Path $root '.claude\hooks\state'
New-Item -ItemType Directory -Force -Path $state | Out-Null
foreach ($list in 'tests.pending', 'docs.pending') {
    [IO.File]::AppendAllText((Join-Path $state $list), $relative + [Environment]::NewLine)
}

# spotlessFiles is a regex matched against the absolute path; accept either separator.
$pattern = '.*' + (($parts | ForEach-Object { [regex]::Escape($_) }) -join '[\\/]')

# Native stderr (JVM warnings) must not become a terminating error in PowerShell 5.1.
$ErrorActionPreference = 'Continue'
Push-Location $root
try {
    $output = & mvn -q -o -pl $module spotless:apply "-DspotlessFiles=$pattern" 2>&1 |
              ForEach-Object { "$_" } |
              Where-Object { $_ -notmatch '^WARNING:|^System.Management.Automation.RemoteException$' }
    $code = $LASTEXITCODE
} finally {
    Pop-Location
}

if ($code -ne 0) {
    # Exit 2 returns the message to Claude: usually the file does not parse.
    [Console]::Error.WriteLine("Spotless could not format $relative (exit $code):")
    [Console]::Error.WriteLine((($output | Select-Object -Last 30) -join "`n"))
    exit 2
}
exit 0
