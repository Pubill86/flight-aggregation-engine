# Stop hook: checks the JavaDoc and comments of the Java files changed during the turn
# (queued by format-java.ps1) against the mechanical rules of the documentation-standards
# skill. Heuristic: it flags candidates; judgment rules (redundancy, intent) stay with
# the reviewer. Loop safety as in run-unit-tests.ps1: queue cleared per run, 3 blocks max.

$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [Text.Encoding]::UTF8
$null = [Console]::In.ReadToEnd()

$root = if ($env:CLAUDE_PROJECT_DIR) { $env:CLAUDE_PROJECT_DIR } else { (Resolve-Path "$PSScriptRoot\..\..").Path }
$state = Join-Path $root '.claude\hooks\state'
$pending = Join-Path $state 'docs.pending'
$failures = Join-Path $state 'docs.failures'
if (-not (Test-Path -LiteralPath $pending)) { exit 0 }

$files = @(Get-Content -LiteralPath $pending -Encoding UTF8 | Where-Object { $_ } | Sort-Object -Unique)
Remove-Item -LiteralPath $pending -Force
if ($files.Count -eq 0) { exit 0 }

$ci = [Text.RegularExpressions.RegexOptions]::IgnoreCase
# Comment rules apply to all comments; JavaDoc rules only inside /** ... */.
$commentRules = @(
    @{ Rule = 'British spelling (use US spelling)'
       Pattern = '\b(?:behaviours?|honou?red|honours?|colours?|favou?rs?|favourite|cancell(?:ed|ing)|initialis(?:e|ed|es|ing|ation)|serialis(?:e|ed|es|ing|ation)|normalis(?:e|ed|es|ing|ation)|optimis(?:e|ed|es|ing|ation)|recognis(?:e|ed|es|ing)|analys(?:e|ed|ing)|centre|catalogue|modell(?:ed|ing)|labell(?:ed|ing)|travell(?:ed|ing)|signall(?:ed|ing)|licence)\b' },
    @{ Rule = 'Marketing or vague wording'
       Pattern = '\b(?:powerful|seamless(?:ly)?|robust(?:ly)?|simply|blazing(?:ly)?|cutting-edge|state-of-the-art|world-class|elegant(?:ly)?|magic(?:al|ally)?|super\s+fast)\b' },
    @{ Rule = 'TODO/FIXME/XXX without an owner or issue, e.g. TODO(name) or TODO #12'
       Pattern = '\b(?:TODO|FIXME|XXX)\b(?!\s*(?:\(|\[|#\d))' },
    @{ Rule = 'Exclamation mark'
       Pattern = '\w!(?:\s|$)' },
    @{ Rule = 'Emoji'
       Pattern = '[\u2600-\u27BF]|[\uD83C-\uD83E][\uDC00-\uDFFF]' },
    @{ Rule = 'First person (we, our) in JavaDoc or comments'
       Pattern = '\b(?:we|our)\b' }
)
$javadocRules = @(
    @{ Rule = 'Markdown backticks in JavaDoc (use {@code ...})'
       Pattern = '`' },
    @{ Rule = 'HTML code or tt tag in JavaDoc (use {@code ...})'
       Pattern = '</?(?:code|tt)>' },
    @{ Rule = 'Trivial @param (restates the name)'
       Pattern = '@param\s+(\w+)\s+(?:the\s+)?\1\.?\s*$' },
    @{ Rule = 'Trivial @return'
       Pattern = '@return\s+the\s+\w+\.?\s*$' },
    @{ Rule = 'Getter-style JavaDoc ("Gets the ...", "Sets the ...")'
       Pattern = '^\s*(?:/\*\*|\*)?\s*(?:Gets|Sets)\s+the\b' }
)

$findings = New-Object System.Collections.Generic.List[string]
foreach ($relative in $files) {
    $path = Join-Path $root $relative
    if (-not (Test-Path -LiteralPath $path)) { continue }
    $lines = Get-Content -LiteralPath $path -Encoding UTF8
    $inBlock = $false
    $inJavadoc = $false
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $line = [string]$lines[$i]
        $comment = $null
        if ($inBlock) {
            $comment = $line
            if ($line -match '\*/') { $inBlock = $false }
        } elseif ($line -match '^\s*/\*') {
            $comment = $line
            $inJavadoc = $line -match '^\s*/\*\*'
            $inBlock = $line -notmatch '\*/'
        } elseif ($line -match '^\s*//(.*)$') {
            $comment = $Matches[1]
            $inJavadoc = $false
        } elseif ($line -match '\s//\s(.*)$' -and $line -notmatch '"[^"]*//') {
            # Trailing comment; skipped when "//" may sit inside a string literal (URLs).
            $comment = $Matches[1]
            $inJavadoc = $false
        }
        if ($null -eq $comment) { continue }

        $rules = $commentRules
        if ($inJavadoc) { $rules = $commentRules + $javadocRules }
        foreach ($r in $rules) {
            $options = $ci
            if ($r.Rule -like 'TODO*') { $options = [Text.RegularExpressions.RegexOptions]::None }
            if ([regex]::IsMatch($comment, $r.Pattern, $options)) {
                $findings.Add(('{0}:{1}: {2}: {3}' -f $relative, ($i + 1), $r.Rule, $comment.Trim()))
            }
        }
        if (-not $inBlock) { $inJavadoc = $false }
    }
}

if ($findings.Count -eq 0) {
    Remove-Item -LiteralPath $failures -Force -ErrorAction SilentlyContinue
    exit 0
}

$count = 1
if (Test-Path -LiteralPath $failures) { $count = [int](Get-Content -LiteralPath $failures -Raw) + 1 }
Set-Content -LiteralPath $failures -Value $count -Encoding ASCII
$report = ($findings | Select-Object -First 40) -join "`n"
if ($count -gt 3) {
    Remove-Item -LiteralPath $failures -Force
    @{ systemMessage = "Documentation check still reports $($findings.Count) finding(s) after 3 attempts:`n$report" } |
        ConvertTo-Json -Compress
    exit 0
}

@{
    decision = 'block'
    reason   = "Documentation check (documentation-standards skill), attempt $count of 3. Fix real violations; leave false positives and say why:`n$report"
} | ConvertTo-Json -Compress
exit 0
