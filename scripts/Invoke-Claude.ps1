# Invoke-Claude.ps1
# Runs the claude CLI headless against a prompt file from the repo root with
# streaming telemetry and a continuous usage / subagent / hook-block audit.
# Pure ASCII, Windows PowerShell 5.1 compatible.
#
# Outputs (all under .claude/scratch/):
#   <ts>_<Tag>.jsonl        raw stream-json, flushed line by line as it arrives
#   <ts>_<Tag>.json         final "result" event (session_id, cost, modelUsage, ...)
#   <ts>_<Tag>.audit.txt    the Continuous Audit Block printed below
#
# Exit codes:
#   0   success                      1   result is_error / claude failed
#   3   no result event in stream    75  usage limit reached (process tree killed)
#   76  soft 5h ceiling reached      77  pre-flight agy quota ceiling reached
#   124 wall-clock watchdog fired (process tree killed)
#
# Example:
#   .\scripts\Invoke-Claude.ps1 -PromptFile .claude\scratch\task.md -Tag m3 -Model sonnet -MaxBudgetUsd 2

param(
    [Parameter(Mandatory = $true)][string]$PromptFile,
    [string]$SessionId = "",
    [string]$Model = "opus",
    [string]$Effort = "medium",
    [string]$Tag = "run",
    [int]$TimeoutSec = 1500,
    [double]$MaxBudgetUsd = 0,
    [double]$MaxFiveHourPct = 0,
    [double]$MaxAgyFiveHourPct = 0,
    [double]$MaxAgyWeeklyPct = 0,
    [string]$DisallowedTools = "",
    [switch]$Linear,
    [switch]$SkipUsageCheck,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$Inv = [Globalization.CultureInfo]::InvariantCulture

# Background-task wait ceiling for --print mode: 5 minutes. NEVER '0'.
$env:CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS = '300000'
# JDK 25 for Gradle: keep an existing JAVA_HOME; otherwise probe the standard install folders
# (newest jdk-25* first). No machine-specific path is hardcoded.
if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
    $jdkRoots = @()
    foreach ($pf in @($env:ProgramFiles, ${env:ProgramW6432})) {
        if (-not [string]::IsNullOrWhiteSpace($pf)) {
            $jdkRoots += (Join-Path $pf 'Java')
            $jdkRoots += (Join-Path $pf 'Eclipse Adoptium')
        }
    }
    $jdk = $null
    foreach ($root in ($jdkRoots | Select-Object -Unique)) {
        if (-not (Test-Path -LiteralPath $root)) { continue }
        $hit = Get-ChildItem -LiteralPath $root -Directory -Filter 'jdk-25*' -ErrorAction SilentlyContinue |
            Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin\java.exe') } |
            Sort-Object Name -Descending | Select-Object -First 1
        if ($null -ne $hit) { $jdk = $hit.FullName; break }
    }
    if ($null -ne $jdk) { $env:JAVA_HOME = $jdk }
}

$utf8NoBom = New-Object System.Text.UTF8Encoding $false
try { [Console]::OutputEncoding = $utf8NoBom } catch { }
$OutputEncoding = $utf8NoBom

$RepoRoot = Split-Path -Parent $PSScriptRoot
$ScratchDir = Join-Path $RepoRoot '.claude\scratch'
if (-not (Test-Path -LiteralPath $ScratchDir)) {
    New-Item -ItemType Directory -Path $ScratchDir -Force | Out-Null
}
$HookLog = Join-Path $ScratchDir 'hook-blocks.jsonl'

# ---------------------------------------------------------------- helpers ----
function Get-LineCount([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { return 0 }
    return @([IO.File]::ReadAllLines($path) | Where-Object { $_.Trim() -ne '' }).Count
}

function Get-Prop($obj, [string]$path) {
    $cur = $obj
    foreach ($part in $path.Split('.')) {
        if ($null -eq $cur) { return $null }
        $p = $cur.PSObject.Properties[$part]
        if ($null -eq $p) { return $null }
        $cur = $p.Value
    }
    return $cur
}

function Format-Num($v) {
    if ($null -eq $v) { return 'n/a' }
    if ($v -is [double] -or $v -is [decimal] -or $v -is [single]) { return ([double]$v).ToString('0.######', $Inv) }
    return [string]$v
}

function Format-Pct($v) {
    if ($null -eq $v) { return 'n/a' }
    $d = [double]$v
    if ($d -le 1.0) { $d = $d * 100.0 }
    return ($d.ToString('0.#', $Inv) + '%')
}

function ConvertTo-ArgString([string[]]$list) {
    $parts = foreach ($a in $list) {
        if ($a -eq '' -or $a -match '[\s"]') { '"' + ($a -replace '"', '\"') + '"' } else { $a }
    }
    return ($parts -join ' ')
}

function Stop-Tree($proc) {
    if ($null -eq $proc) { return }
    try {
        if (-not $proc.HasExited) {
            $null = & taskkill.exe /T /F /PID $proc.Id 2>&1
        }
    } catch { }
}

function Format-PctVal([object]$pct) {
    if ($null -eq $pct) { return 'n/a' }
    return (([double]$pct).ToString('0.#', $Inv) + '%')
}

function Get-AgyQuotaSnapshot {
    $cands = @()
    $cmd = Get-Command agy -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -ne $cmd) { $cands += $cmd.Source }
    if ($env:LOCALAPPDATA) { $cands += (Join-Path $env:LOCALAPPDATA 'agy\bin\agy.exe') }
    if ($env:USERPROFILE) { $cands += (Join-Path $env:USERPROFILE '.gemini\bin\agy.exe') }
    $agyExe = $null
    foreach ($c in $cands) {
        if ($c -and (Test-Path -LiteralPath $c -PathType Leaf)) { $agyExe = $c; break }
    }
    if ($null -eq $agyExe) { return $null }
    try {
        $rawLines = @(& $agyExe usage --json 2>$null)
        $jsonLine = $rawLines | Where-Object { $_ -match '^\s*\{' } | Select-Object -Last 1
        if (-not $jsonLine) { return $null }
        $obj = $jsonLine | ConvertFrom-Json
        $groups = Get-Prop $obj 'command.data.groups'
        if ($null -eq $groups) { return $null }
        $snap = @{}
        foreach ($g in $groups) {
            $buckets = Get-Prop $g 'buckets'
            if ($null -eq $buckets) { continue }
            foreach ($b in $buckets) {
                $id = [string](Get-Prop $b 'id')
                $rem = Get-Prop $b 'remaining_fraction'
                if ($id -ne '' -and $null -ne $rem) {
                    $usedPct = [Math]::Max(0.0, (1.0 - [double]$rem) * 100.0)
                    $snap[$id] = [Math]::Round($usedPct, 2)
                }
            }
        }
        return $snap
    } catch {
        return $null
    }
}

# ------------------------------------------------------------ prompt file ----
$resolvedPrompt = $null
if ([IO.Path]::IsPathRooted($PromptFile)) {
    if (Test-Path -LiteralPath $PromptFile -PathType Leaf) { $resolvedPrompt = $PromptFile }
} else {
    $candA = Join-Path (Get-Location).Path $PromptFile
    $candB = Join-Path $RepoRoot $PromptFile
    if (Test-Path -LiteralPath $candA -PathType Leaf) { $resolvedPrompt = $candA }
    elseif (Test-Path -LiteralPath $candB -PathType Leaf) { $resolvedPrompt = $candB }
}
if ($null -eq $resolvedPrompt) {
    [Console]::Error.WriteLine("Invoke-Claude: prompt file not found: $PromptFile")
    exit 1
}
$resolvedPrompt = (Resolve-Path -LiteralPath $resolvedPrompt).Path
$prompt = Get-Content -Raw -Encoding UTF8 -LiteralPath $resolvedPrompt
if ($null -eq $prompt) { $prompt = '' }

$safeTag = $Tag -replace '[^A-Za-z0-9_.\-]', '_'
$stamp = Get-Date -Format 'yyyyMMdd_HHmmss'
$StreamFile = Join-Path $ScratchDir ($stamp + '_' + $safeTag + '.jsonl')
$OutFile = Join-Path $ScratchDir ($stamp + '_' + $safeTag + '.json')
$AuditFile = Join-Path $ScratchDir ($stamp + '_' + $safeTag + '.audit.txt')

$claudeArgs = @(
    '-p',
    '--model', $Model,
    '--effort', $Effort,
    '--dangerously-skip-permissions',
    '--permission-mode', 'bypassPermissions',
    '--output-format', 'stream-json',
    '--verbose',
    '--include-hook-events',
    '--no-chrome',
    '--strict-mcp-config'
)
if ($Linear) {
    $claudeArgs += @('--disable-slash-commands')
    if ([string]::IsNullOrEmpty($DisallowedTools)) { $DisallowedTools = 'Agent,Task' }
}
if (-not [string]::IsNullOrEmpty($DisallowedTools)) { $claudeArgs += @('--disallowedTools', $DisallowedTools) }
if ($MaxBudgetUsd -gt 0) { $claudeArgs += @('--max-budget-usd', $MaxBudgetUsd.ToString('0.####', $Inv)) }
if (-not [string]::IsNullOrEmpty($SessionId)) { $claudeArgs += @('--resume', $SessionId) }

$hookBaseline = Get-LineCount $HookLog

$fiveHourCeiling = 0.0
if ($MaxFiveHourPct -gt 0) {
    $fiveHourCeiling = if ($MaxFiveHourPct -gt 1.0) { $MaxFiveHourPct / 100.0 } else { $MaxFiveHourPct }
}

if ($DryRun) {
    Write-Output "DRY RUN (claude not invoked)"
    Write-Output ("repo_root      : " + $RepoRoot)
    Write-Output ("prompt_file    : " + $resolvedPrompt)
    Write-Output ("prompt_length  : " + $prompt.Length)
    Write-Output ("stream_path    : " + $StreamFile)
    Write-Output ("result_path    : " + $OutFile)
    Write-Output ("session_id     : " + $SessionId)
    Write-Output ("model/effort   : " + $Model + " / " + $Effort)
    Write-Output ("linear_mode    : " + $Linear.IsPresent)
    Write-Output ("disallowed     : " + $DisallowedTools)
    Write-Output ("max_5h_pct     : " + $(if ($fiveHourCeiling -gt 0) { Format-Pct $fiveHourCeiling } else { 'none' }))
    Write-Output ("timeout_sec    : " + $TimeoutSec)
    Write-Output ("max_budget_usd : " + $MaxBudgetUsd.ToString('0.####', $Inv))
    Write-Output ("usage_check    : " + $(if ($SkipUsageCheck) { 'skipped' } else { 'enabled' }))
    Write-Output ("bg_wait_ceiling: " + $env:CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS)
    Write-Output ("hook_baseline  : " + $hookBaseline)
    Write-Output ("JAVA_HOME      : " + $env:JAVA_HOME)
    Write-Output ("args           : claude " + ($claudeArgs -join ' '))
    exit 0
}

# ------------------------------------------------------------- run claude ----
$agyStart = $null
if (-not $SkipUsageCheck) {
    $agyStart = Get-AgyQuotaSnapshot
    if ($null -ne $agyStart) {
        if ($MaxAgyFiveHourPct -gt 0 -and $agyStart.ContainsKey('gemini-5h') -and $agyStart['gemini-5h'] -ge $MaxAgyFiveHourPct) {
            [Console]::Error.WriteLine(('Invoke-Claude: pre-flight agy gemini-5h used=' + (Format-PctVal $agyStart['gemini-5h']) + ' >= MaxAgyFiveHourPct=' + (Format-PctVal $MaxAgyFiveHourPct)))
            exit 77
        }
        if ($MaxAgyWeeklyPct -gt 0 -and $agyStart.ContainsKey('gemini-weekly') -and $agyStart['gemini-weekly'] -ge $MaxAgyWeeklyPct) {
            [Console]::Error.WriteLine(('Invoke-Claude: pre-flight agy gemini-weekly used=' + (Format-PctVal $agyStart['gemini-weekly']) + ' >= MaxAgyWeeklyPct=' + (Format-PctVal $MaxAgyWeeklyPct)))
            exit 77
        }
    }
}

$claudeCmd = Get-Command claude -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
if ($null -eq $claudeCmd) {
    [Console]::Error.WriteLine('Invoke-Claude: claude CLI not found on PATH')
    exit 1
}
$claudeExe = $claudeCmd.Source

$psi = New-Object System.Diagnostics.ProcessStartInfo
if ($claudeExe -match '(?i)\.(cmd|bat)$') {
    $psi.FileName = $env:ComSpec
    $psi.Arguments = '/d /s /c "' + '"' + $claudeExe + '" ' + (ConvertTo-ArgString $claudeArgs) + '"'
} else {
    $psi.FileName = $claudeExe
    $psi.Arguments = ConvertTo-ArgString $claudeArgs
}
$psi.UseShellExecute = $false
$psi.RedirectStandardInput = $true
$psi.RedirectStandardOutput = $true
$psi.RedirectStandardError = $true
$psi.StandardOutputEncoding = $utf8NoBom
$psi.StandardErrorEncoding = $utf8NoBom
$psi.CreateNoWindow = $true
$psi.WorkingDirectory = $RepoRoot

$writer = New-Object System.IO.StreamWriter($StreamFile, $false, $utf8NoBom)
$writer.AutoFlush = $true

$state = @{
    Result = $null; ResultLine = $null; Rate = $null; FiveHStart = $null; FiveH = $null; SevenD = $null; RateStatus = $null
    LastText = ''; Agents = 0; AgentTypes = @{}; Lines = 0; HookEvents = 0; ProtectedUses = 0; SessionId = ''
    Abort = $null; AbortMsg = ''; AbortExit = 0
}

function Read-StreamLine([string]$line) {
    $state.Lines++
    $obj = $null
    try { $obj = $line | ConvertFrom-Json } catch { return }
    if ($null -eq $obj) { return }
    $type = [string](Get-Prop $obj 'type')
    $sid = [string](Get-Prop $obj 'session_id')
    if ($sid -ne '') { $state.SessionId = $sid }

    if ($type -match 'hook' -or ([string](Get-Prop $obj 'subtype')) -match 'hook') {
        $state.HookEvents++
    }

    if ($type -eq 'rate_limit_event') {
        $info = Get-Prop $obj 'rate_limit_info'
        $state.Rate = $info
        $fh = Get-Prop $info 'unifiedWindows.five_hour.utilization'
        $sd = Get-Prop $info 'unifiedWindows.seven_day.utilization'
        if ($null -ne $fh) {
            if ($null -eq $state.FiveHStart) { $state.FiveHStart = $fh }
            $state.FiveH = $fh
        }
        if ($null -ne $sd) { $state.SevenD = $sd }
        $st = [string](Get-Prop $info 'status')
        if ($st -ne '') { $state.RateStatus = $st }
        if ($st -eq 'rejected') {
            $state.Abort = 'rate_limit_rejected'
            $state.AbortMsg = ($info | ConvertTo-Json -Compress -Depth 8)
        } elseif ($fiveHourCeiling -gt 0 -and $null -ne $fh -and [double]$fh -ge $fiveHourCeiling) {
            $state.Abort = 'soft_5h_ceiling_reached'
            $state.AbortMsg = ('five_hour=' + (Format-Pct $fh) + ' >= ceiling=' + (Format-Pct $fiveHourCeiling))
        }
    }
    if ($type -eq 'assistant') {
        $content = Get-Prop $obj 'message.content'
        foreach ($blk in @($content)) {
            if ($null -eq $blk) { continue }
            $bt = [string](Get-Prop $blk 'type')
            if ($bt -eq 'text') { $state.LastText = [string](Get-Prop $blk 'text') }
            if ($bt -eq 'tool_use') {
                $tName = [string](Get-Prop $blk 'name')
                if (@('Bash', 'PowerShell', 'Write', 'Edit', 'MultiEdit', 'NotebookEdit') -contains $tName) {
                    $state.ProtectedUses++
                }
                if (@('Agent', 'Task') -contains $tName) {
                    $state.Agents++
                    $mName = [string](Get-Prop $blk 'input.model')
                    $at = [string](Get-Prop $blk 'input.subagent_type')
                    if ($at -eq '') { $at = 'default' }
                    if ($mName -ne '') { $at = $at + ':' + $mName }
                    if ($state.AgentTypes.ContainsKey($at)) { $state.AgentTypes[$at]++ } else { $state.AgentTypes[$at] = 1 }
                }
            }
        }
    }
    # usage limit signalled by the CLI itself (never by user / tool-result text)
    $errField = [string](Get-Prop $obj 'error')
    if ($errField -eq 'usage_limit_reached' -or (
            @('system', 'result', 'rate_limit_event') -contains $type -and $line.Contains('"usage_limit_reached"'))) {
        $state.Abort = 'usage_limit_reached'
        $msg = [string](Get-Prop $obj 'result')
        if ($msg -eq '') { $msg = $state.LastText }
        if ($msg -eq '') { $msg = $line }
        $state.AbortMsg = $msg
    }
    if ($type -eq 'result') {
        $state.Result = $obj
        $state.ResultLine = $line
        if ([bool](Get-Prop $obj 'is_error') -and ([string](Get-Prop $obj 'result')) -match '(?i)usage limit|hit your limit') {
            $state.Abort = 'usage_limit_reached'
            $state.AbortMsg = [string](Get-Prop $obj 'result')
        }
    }
}

$sw = [Diagnostics.Stopwatch]::StartNew()
$proc = $null
$exitCode = 0
$stderrText = ''
try {
    $proc = [Diagnostics.Process]::Start($psi)
    $inBytes = $utf8NoBom.GetBytes($prompt)
    $proc.StandardInput.BaseStream.Write($inBytes, 0, $inBytes.Length)
    $proc.StandardInput.BaseStream.Flush()
    $proc.StandardInput.Close()

    $errTask = $proc.StandardError.ReadToEndAsync()
    $lineTask = $proc.StandardOutput.ReadLineAsync()
    while ($true) {
        if ($lineTask.Wait(500)) {
            $line = $lineTask.Result
            if ($null -eq $line) { break }
            $writer.WriteLine($line)
            if ($line.Trim() -ne '') { Read-StreamLine $line }
            if ($null -ne $state.Abort) {
                Stop-Tree $proc
                [Console]::Error.WriteLine('Invoke-Claude: USAGE LIMIT REACHED (' + $state.Abort + ') - claude process tree killed.')
                [Console]::Error.WriteLine('Invoke-Claude: reset message: ' + $state.AbortMsg)
                $state.AbortExit = if ($state.Abort -eq 'soft_5h_ceiling_reached') { 76 } else { 75 }
                break
            }
            $lineTask = $proc.StandardOutput.ReadLineAsync()
        }
        if ($sw.Elapsed.TotalSeconds -gt $TimeoutSec) {
            Stop-Tree $proc
            [Console]::Error.WriteLine('Invoke-Claude: WATCHDOG timeout after ' + $TimeoutSec + 's - claude process tree killed.')
            $state.Abort = 'watchdog_timeout'
            $state.AbortExit = 124
            break
        }
    }
    if ($state.AbortExit -eq 0) {
        $proc.WaitForExit()
        $exitCode = $proc.ExitCode
        if ($errTask.Wait(5000)) { $stderrText = [string]$errTask.Result }
    }
} finally {
    $sw.Stop()
    try { $writer.Flush(); $writer.Close() } catch { }
}

if ($null -ne $state.ResultLine) {
    [IO.File]::WriteAllText($OutFile, $state.ResultLine, $utf8NoBom)
}
$res = $state.Result

# ------------------------------------------------- zero-cost /usage check ----
$usageLines = @()
if (-not $SkipUsageCheck -and $state.AbortExit -eq 0) {
    try {
        Push-Location -LiteralPath $RepoRoot
        $uRaw = '/usage' | & $claudeExe -p --output-format json 2>$null
        Pop-Location
        $uObj = ((@($uRaw) -join "`n") | ConvertFrom-Json)
        $uText = [string](Get-Prop $uObj 'result')
        $usageLines = @($uText -split "`r?`n" | Where-Object { $_ -match '^\s*Current (session|week)' } | ForEach-Object { $_.Trim() })
        if ($usageLines.Count -eq 0) { $usageLines = @('/usage: no Current session/week lines') }
    } catch {
        $usageLines = @('/usage check failed: ' + $_.Exception.Message)
    }
}

# ------------------------------------------------------ continuous audit ----
$numTurns = Get-Prop $res 'num_turns'
$denials = @(Get-Prop $res 'permission_denials' | Where-Object { $null -ne $_ }).Count

$modelLines = @()
$mu = Get-Prop $res 'modelUsage'
if ($null -ne $mu) {
    foreach ($p in $mu.PSObject.Properties) {
        $v = $p.Value
        $modelLines += ('  ' + $p.Name + ': in=' + (Format-Num (Get-Prop $v 'inputTokens')) +
            ' cacheCreate=' + (Format-Num (Get-Prop $v 'cacheCreationInputTokens')) +
            ' cacheRead=' + (Format-Num (Get-Prop $v 'cacheReadInputTokens')) +
            ' out=' + (Format-Num (Get-Prop $v 'outputTokens')) +
            ' costUSD=' + (Format-Num (Get-Prop $v 'costUSD')))
    }
}
if ($modelLines.Count -eq 0) { $modelLines = @('  (none)') }

$ss = Get-Prop $res 'subagent_stats'
if ($null -ne $ss) {
    $byType = @()
    $bt = Get-Prop $ss 'by_type'
    if ($null -ne $bt) { foreach ($p in $bt.PSObject.Properties) { $byType += ($p.Name + '=' + (Format-Num $p.Value)) } }
    $subLine = 'spawned=' + (Format-Num (Get-Prop $ss 'spawned')) + ' completed=' + (Format-Num (Get-Prop $ss 'completed')) +
        ' failed=' + (Format-Num (Get-Prop $ss 'failed')) + ' by_type={' + ($byType -join ',') + '}'
} else {
    $byType = @(); foreach ($k in $state.AgentTypes.Keys) { $byType += ($k + '=' + $state.AgentTypes[$k]) }
    $subLine = 'spawned=' + $state.Agents + ' completed=n/a failed=n/a by_type={' + ($byType -join ',') + '} (from stream)'
}

$newBlocks = @()
if (Test-Path -LiteralPath $HookLog) {
    $all = @([IO.File]::ReadAllLines($HookLog) | Where-Object { $_.Trim() -ne '' })
    if ($all.Count -gt $hookBaseline) { $newBlocks = @($all[$hookBaseline..($all.Count - 1)]) }
}

$alerts = @()
if ($null -ne $numTurns -and [int]$numTurns -gt 40) { $alerts += ('WARNING num_turns=' + $numTurns + ' > 40') }
if ($newBlocks.Count -gt 0) { $alerts += ('WARNING hook_blocks=' + $newBlocks.Count + ' > 0 (review ' + $HookLog + ')') }
if ($denials -gt 0) { $alerts += ('WARNING permission_denials=' + $denials) }
if ($state.ProtectedUses -gt 0 -and $state.HookEvents -eq 0) {
    $alerts += ('WARNING protected_tool_uses=' + $state.ProtectedUses + ' with hook_events=0 (check .claude/settings.local.json validation)')
}
if ($state.AbortExit -ne 0) { $alerts += ('ABORTED reason=' + $state.Abort + ' exit=' + $state.AbortExit) }

$fiveStr = Format-Pct $state.FiveH
if ($null -ne $state.FiveHStart -and $null -ne $state.FiveH) {
    $fiveStr = (Format-Pct $state.FiveHStart) + ' -> ' + (Format-Pct $state.FiveH)
}
$rateStr = '5h=' + $fiveStr + ' 7d=' + (Format-Pct $state.SevenD)
if ($null -ne $state.RateStatus) { $rateStr = $rateStr + ' status=' + $state.RateStatus }
if ($null -eq $state.Rate) { $rateStr = 'no rate_limit_event in stream' }

$sidOut = [string](Get-Prop $res 'session_id')
if ($sidOut -eq '') { $sidOut = $state.SessionId }
$durOut = Get-Prop $res 'duration_ms'
if ($null -eq $durOut) { $durOut = [int]$sw.ElapsedMilliseconds }

$agyEnd = $null
if (-not $SkipUsageCheck) { $agyEnd = Get-AgyQuotaSnapshot }
$agyLine = 'unavailable'
$agySnap = $(if ($null -ne $agyEnd) { $agyEnd } else { $agyStart })
if ($null -ne $agySnap) {
    $g5 = Format-PctVal $agySnap['gemini-5h']
    if ($null -ne $agyStart -and $null -ne $agyEnd -and $agyStart.ContainsKey('gemini-5h') -and $agyEnd.ContainsKey('gemini-5h')) {
        $g5 = (Format-PctVal $agyStart['gemini-5h']) + ' -> ' + (Format-PctVal $agyEnd['gemini-5h'])
    }
    $g7 = Format-PctVal $agySnap['gemini-weekly']
    $c5 = Format-PctVal $agySnap['3p-5h']
    $c7 = Format-PctVal $agySnap['3p-weekly']
    $agyLine = 'gemini 5h=' + $g5 + ' 7d=' + $g7 + ' | 3p 5h=' + $c5 + ' 7d=' + $c7
}

$audit = New-Object System.Collections.Generic.List[string]
$audit.Add('=== CONTINUOUS AUDIT [' + $safeTag + '] ===')
$audit.Add('session_id     : ' + $sidOut)
$audit.Add('duration_ms    : ' + (Format-Num $durOut))
$audit.Add('num_turns      : ' + (Format-Num $numTurns))
$audit.Add('total_cost_usd : ' + (Format-Num (Get-Prop $res 'total_cost_usd')))
$audit.Add('agy_quota      : ' + $agyLine)
$audit.Add('quota_5h_7d    : live ' + $rateStr)
foreach ($u in $usageLines) { $audit.Add('                 /usage ' + $u) }
if ($SkipUsageCheck -or $state.AbortExit -ne 0) { $audit.Add('                 /usage skipped') }
$audit.Add('models         :')
foreach ($m in $modelLines) { $audit.Add($m) }
$audit.Add('subagents      : ' + $subLine)
$audit.Add('hooks_verified : hook_events=' + $state.HookEvents + ' protected_uses=' + $state.ProtectedUses)
$audit.Add('audit_alerts   : permission_denials=' + $denials + ' hook_blocks=' + $newBlocks.Count + $(if ($alerts.Count -eq 0) { ' (clean)' } else { '' }))
foreach ($b in ($newBlocks | Select-Object -First 5)) { $audit.Add('  hook_block ' + $b) }
foreach ($a in $alerts) { $audit.Add('  ' + $a) }
$audit.Add('stream_log     : ' + $StreamFile + ' (' + $state.Lines + ' events)')
$audit.Add('result_json    : ' + $OutFile)
[IO.File]::WriteAllText($AuditFile, (($audit -join "`n") + "`n"), $utf8NoBom)

foreach ($l in $audit) { Write-Output $l }
if ($state.AbortExit -ne 0) {
    exit $state.AbortExit
}
if ($null -eq $res) {
    [Console]::Error.WriteLine("Invoke-Claude: no result event in stream (claude exit $exitCode). Stream log: $StreamFile")
    if ($stderrText.Trim() -ne '') { [Console]::Error.WriteLine($stderrText.Trim()) }
    if ($exitCode -ne 0) { exit $exitCode }
    exit 3
}
Write-Output '--- RESULT ---'
Write-Output ([string](Get-Prop $res 'result'))

if ([bool](Get-Prop $res 'is_error')) {
    [Console]::Error.WriteLine('Invoke-Claude: result is_error=true (subtype ' + (Get-Prop $res 'subtype') + ')')
    exit 1
}
if ($exitCode -ne 0) {
    [Console]::Error.WriteLine("Invoke-Claude: claude exited with code $exitCode")
    if ($stderrText.Trim() -ne '') { [Console]::Error.WriteLine($stderrText.Trim()) }
    exit $exitCode
}
exit 0
