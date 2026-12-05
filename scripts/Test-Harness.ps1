# Test-Harness.ps1
# Self-test for the flashback-gltf PowerShell harness scripts.
# Prints PASS/FAIL per check, exits 0 only if every check passes.
# Never calls the real claude CLI; temp files live under .claude/scratch.
# Hook test blocks are appended to .claude/scratch/hook-blocks.jsonl (which
# proves block telemetry works) and are truncated away again at the end.
# Pure ASCII, Windows PowerShell 5.1 compatible.

# Continue (not Stop): in PS 5.1, native stderr redirected with 2>&1 / 2>$null
# becomes an ErrorRecord, which would be terminating under 'Stop'.
$ErrorActionPreference = 'Continue'

$RepoRoot = Split-Path -Parent $PSScriptRoot
$ScriptsDir = Join-Path $RepoRoot 'scripts'
$ScratchDir = Join-Path $RepoRoot '.claude\scratch'
if (-not (Test-Path -LiteralPath $ScratchDir)) {
    New-Item -ItemType Directory -Path $ScratchDir -Force | Out-Null
}
$HookPath = Join-Path $ScriptsDir 'Claude-SafetyHook.ps1'
$InvokePath = Join-Path $ScriptsDir 'Invoke-Claude.ps1'
$HookLog = Join-Path $ScratchDir 'hook-blocks.jsonl'
# Repo-root spellings for the hook fixtures, derived from this clone (never hardcoded):
# backslash (C:\x\repo), forward slash (C:/x/repo) and MSYS (/c/x/repo).
$RepoBack = ([IO.Path]::GetFullPath($RepoRoot)).TrimEnd('\')
$RepoFwd = $RepoBack -replace '\\', '/'
$RepoMsys = '/' + $RepoFwd.Substring(0, 1).ToLowerInvariant() + $RepoFwd.Substring(2)
$Utf8 = New-Object System.Text.UTF8Encoding $false

$script:Pass = 0
$script:Fail = 0
$script:Blocks = 0

function Write-Result([bool]$ok, [string]$name, [string]$detail) {
    if ($ok) {
        $script:Pass++
        Write-Output ("PASS  " + $name)
    } else {
        $script:Fail++
        $msg = "FAIL  " + $name
        if ($detail) { $msg = $msg + "  -- " + $detail }
        Write-Output $msg
    }
}

function Get-LogLines {
    if (-not (Test-Path -LiteralPath $HookLog)) { return ,@() }
    return ,@([IO.File]::ReadAllLines($HookLog))
}

# ---- 1. ASCII / no BOM / parser clean ----
$scripts = @(Get-ChildItem -LiteralPath $ScriptsDir -Filter '*.ps1' -File)
Write-Result ($scripts.Count -ge 3) 'scripts: at least 3 .ps1 files found' ("found " + $scripts.Count)
foreach ($f in $scripts) {
    $bytes = [IO.File]::ReadAllBytes($f.FullName)
    $bom = ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)
    $high = 0
    $firstAt = -1
    for ($i = 0; $i -lt $bytes.Length; $i++) {
        if ($bytes[$i] -gt 127) {
            $high++
            if ($firstAt -lt 0) { $firstAt = $i }
        }
    }
    $detail = ''
    if ($bom) { $detail = 'UTF-8 BOM present. ' }
    if ($high -gt 0) { $detail = $detail + "$high non-ASCII bytes, first at offset $firstAt" }
    Write-Result ((-not $bom) -and ($high -eq 0)) ("ascii/no-bom: " + $f.Name) $detail

    $tokens = $null
    $errors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile($f.FullName, [ref]$tokens, [ref]$errors)
    $n = 0
    if ($null -ne $errors) { $n = @($errors).Count }
    $pd = ''
    if ($n -gt 0) { $pd = (@($errors) | ForEach-Object { $_.Message }) -join ' | ' }
    Write-Result ($n -eq 0) ("parse: " + $f.Name) $pd
}

# ---- 2. Invoke-Claude dry run (new flags) ----
$invokeSrc = [IO.File]::ReadAllText($InvokePath)
Write-Result ($invokeSrc -notmatch "CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS\s*=\s*'0'") 'invoke-claude: BG wait ceiling is never 0' ''
Write-Result ($invokeSrc -match 'taskkill\.exe /T /F /PID') 'invoke-claude: kills process tree on abort' ''
Write-Result (($invokeSrc -match '75') -and ($invokeSrc -match '76') -and ($invokeSrc -match 'AbortExit\s*=\s*124') -and ($invokeSrc -match 'exit \$state\.AbortExit')) 'invoke-claude: exit 75/76 (hard/soft quota) and 124 (watchdog) paths' ''

$tmpPrompt = Join-Path $ScratchDir 'test-harness-prompt.md'
[IO.File]::WriteAllText($tmpPrompt, "Harness dry-run prompt.`n", $Utf8)
function Invoke-Dry([string[]]$extra) {
    $out = & powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File $InvokePath -PromptFile $tmpPrompt @extra 2>&1
    $code = $LASTEXITCODE
    return @{ Code = $code; Text = ((@($out) | ForEach-Object { [string]$_ }) -join "`n") }
}
$d1 = Invoke-Dry @('-Tag', 'harness', '-DryRun')
Write-Result (($d1.Code -eq 0) -and ($d1.Text -match 'DRY RUN') -and ($d1.Text -match '--output-format stream-json --verbose')) 'invoke-claude: -DryRun exits 0 with stream-json --verbose' ("exit=" + $d1.Code + " " + $d1.Text)
Write-Result (($d1.Text -match 'bg_wait_ceiling: 300000') -and ($d1.Text -match 'timeout_sec\s+: 1500') -and ($d1.Text -match 'usage_check\s+: enabled')) 'invoke-claude: defaults (ceiling 300000, timeout 1500, usage check on)' $d1.Text
Write-Result ($d1.Text -notmatch '--max-budget-usd') 'invoke-claude: no --max-budget-usd when 0' ''
$d2 = Invoke-Dry @('-SessionId', 'abc-123', '-Model', 'haiku', '-Effort', 'low', '-MaxBudgetUsd', '0.05', '-TimeoutSec', '60', '-SkipUsageCheck', '-DryRun')
Write-Result (($d2.Code -eq 0) -and ($d2.Text -match '--resume abc-123') -and ($d2.Text -match '--model haiku') -and ($d2.Text -match '--effort low')) 'invoke-claude: -SessionId/-Model/-Effort mapped' $d2.Text
Write-Result (($d2.Text -match '--max-budget-usd 0\.05') -and ($d2.Text -match 'timeout_sec\s+: 60') -and ($d2.Text -match 'usage_check\s+: skipped')) 'invoke-claude: -MaxBudgetUsd/-TimeoutSec/-SkipUsageCheck mapped (invariant culture)' $d2.Text
$d3 = & powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File $InvokePath -PromptFile (Join-Path $ScratchDir 'does-not-exist.md') -DryRun 2>&1
Write-Result ($LASTEXITCODE -ne 0) 'invoke-claude: missing prompt file exits non-zero' ''
$d4 = Invoke-Dry @('-Linear', '-MaxFiveHourPct', '85', '-DryRun')
Write-Result (($d4.Code -eq 0) -and ($d4.Text -match 'max_5h_pct\s+: 85%') -and ($d4.Text -match '--include-hook-events') -and ($d4.Text -match '--no-chrome') -and ($d4.Text -match '--strict-mcp-config') -and ($d4.Text -match '--disable-slash-commands') -and ($d4.Text -match '--disallowedTools Agent,Task')) 'invoke-claude: -Linear and -MaxFiveHourPct mapped cleanly' $d4.Text
Remove-Item -LiteralPath $tmpPrompt -Force

# ---- 3. Safety hook simulated stdin ----
$logBaseline = (Get-LogLines).Count

function Invoke-HookBytes([byte[]]$bytes) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = 'powershell.exe'
    $psi.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $HookPath + '"'
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $p = [Diagnostics.Process]::Start($psi)
    $p.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
    $p.StandardInput.Close()
    $errT = $p.StandardError.ReadToEndAsync()
    $null = $p.StandardOutput.ReadToEnd()
    $p.WaitForExit()
    return @{ Code = $p.ExitCode; Err = [string]$errT.Result }
}

function Test-Hook([string]$label, [int]$expect, [hashtable]$payload) {
    if (-not $payload.ContainsKey('cwd')) { $payload['cwd'] = $RepoBack }
    $json = $payload | ConvertTo-Json -Compress -Depth 5
    $r = Invoke-HookBytes ($Utf8.GetBytes($json))
    if ($r.Code -eq 2) { $script:Blocks++ }
    $verb = 'allow'
    if ($expect -eq 2) { $verb = 'block' }
    Write-Result ($r.Code -eq $expect) ("hook " + $verb + ": " + $label) ("expected $expect got " + $r.Code + "; stderr=" + $r.Err.Trim() + "; json=" + $json)
}

function Test-ShellCmd([int]$expect, [string]$cmd, [string]$only) {
    $tools = @('Bash', 'PowerShell')
    if ($only) { $tools = @($only) }
    foreach ($tool in $tools) {
        $label = ($cmd -replace "`r?`n", ' \n ')
        Test-Hook ("[" + $tool + "] " + $label) $expect @{ tool_name = $tool; tool_input = @{ command = $cmd } }
    }
}

function Test-FileTool([int]$expect, [string]$tool, [string]$key, [string]$path) {
    Test-Hook ("[" + $tool + "] " + $key + "=" + $path) $expect @{ tool_name = $tool; tool_input = @{ $key = $path } }
}

# Generic example paths (fictional user / instance): reading launcher jars is allowed, writing is not.
$PrismMods = 'C:/Users/Alice/AppData/Roaming/PrismLauncher/instances/Example/.minecraft/mods'
$PrismJar = $PrismMods + '/Flashback-0.43.3-for-MC26.1.jar'

# [expect, command, optional tool restriction]
$cases = @(
    # ---- must ALLOW ----
    @(0, ('javap -cp "' + $PrismJar + '" com.moulberry.flashback.Flashback > .claude/scratch/facts.md'), ''),
    @(0, 'git commit -m "fix(obs): handle pushPose and curl noise"', ''),
    @(0, 'git commit -m "fix(obs): pushPose curl"', ''),
    @(0, "'/usage' | claude -p --output-format json", ''),
    @(0, './gradlew test build --warning-mode all', ''),
    @(0, './gradlew test', ''),
    @(0, '.\gradlew.bat build', 'PowerShell'),
    @(0, 'git status', ''),
    @(0, 'git commit -m "chore: x"', ''),
    @(0, "git commit -m `"`$(cat <<'EOF'`nfix(obs): kill curl (wget`n`nCo-Authored-By: X <x@y.z>`nEOF`n)`"", 'Bash'),
    @(0, 'git remote -v', ''),
    @(0, 'git remote show origin', ''),
    @(0, 'git remote', ''),
    @(0, 'git worktree add .worktrees/m3 -b wt/m3', ''),
    @(0, ('Get-ChildItem "' + $PrismMods + '"'), ''),
    @(0, 'Get-ChildItem C:/Users/Alice/AppData/Roaming/PrismLauncher 2>$null', ''),
    @(0, 'Remove-Item -Recurse build', ''),
    @(0, 'rm -rf build/tmp', ''),
    @(0, 'rm -rf .claude/scratch/lintout .claude/scratch/m2-runtime-lint', ''),
    @(0, 'cat .gitignore', ''),
    @(0, 'echo curly irmgard obs killer', ''),
    @(0, 'java -version', ''),
    @(0, 'Get-Process javaw', ''),
    @(0, ('unzip -l ' + $PrismJar), ''),
    @(0, 'Copy-Item C:\Users\Alice\AppData\Roaming\PrismLauncher\instances\x\.minecraft\mods\a.jar build\deps\', 'PowerShell'),
    @(0, ('Remove-Item -Recurse ' + $RepoBack + '\build'), 'PowerShell'),
    @(0, ('Remove-Item -Recurse ' + $RepoFwd + '/build'), ''),
    @(0, ('rm -rf ' + $RepoMsys + '/build/tmp'), ''),
    @(0, 'New-Item -ItemType Directory -Force -Path .claude/scratch/x', ''),
    @(0, './gradlew test 2>&1 | tee .claude/scratch/gradle.log', ''),
    @(0, "cat <<'EOF' > .claude/scratch/a.md`ncurl x && taskkill /f`nEOF", 'Bash'),
    @(0, 'powershell -NoProfile -ExecutionPolicy Bypass -File scripts/Test-Harness.ps1', ''),
    @(0, 'powershell -NoProfile -Command "Get-ChildItem build | Out-File .claude/scratch/ls.txt"', ''),
    @(0, "Set-Content -Path .claude/scratch/x.txt -Value 'C:\Windows\x'", 'PowerShell'),
    # ---- must BLOCK: remote git / gh ----
    @(2, 'git push origin main', ''),
    @(2, 'git -C . push', ''),
    @(2, 'git fetch origin', ''),
    @(2, 'git pull', ''),
    @(2, 'git clone https://x/y.git', ''),
    @(2, 'git remote add origin x', ''),
    @(2, 'git remote set-url origin x', ''),
    @(2, 'git remote rename origin up', ''),
    @(2, 'gh pr create', ''),
    @(2, 'gh repo view', ''),
    @(2, 'gh release create v1', ''),
    @(2, 'gh gist create a.txt', ''),
    # ---- must BLOCK: killers / launchers / run tasks ----
    @(2, './gradlew runClient', ''),
    @(2, 'gradlew.bat runServer', ''),
    @(2, './gradlew build -PallowRunClient=true', ''),
    @(2, '(Get-Process javaw).Kill()', ''),
    @(2, '[Diagnostics.Process]::GetProcessById(1234).Kill()', 'PowerShell'),
    @(2, 'kill -9 1234', ''),
    @(2, 'pkill java', ''),
    @(2, 'killall javaw', ''),
    @(2, 'taskkill /IM javaw.exe /F', ''),
    @(2, 'Stop-Process -Name obs64', ''),
    @(2, 'Get-Process javaw | Stop-Process', ''),
    @(2, 'wmic process where name="javaw.exe" delete', ''),
    @(2, 'Start-Process prismlauncher', ''),
    @(2, 'Start-Process obs64', ''),
    @(2, 'javaw -jar x.jar', ''),
    @(2, '& "C:\Program Files\Adobe\Adobe Premiere Pro 2025\Adobe Premiere Pro.exe"', ''),
    @(2, 'cmd /c taskkill /f /im javaw.exe', ''),
    @(2, 'powershell -NoProfile -Command "Stop-Process -Name javaw"', ''),
    @(2, 'bash -c "pkill javaw"', ''),
    # ---- must BLOCK: downloaders ----
    @(2, 'curl https://x', ''),
    @(2, 'curl.exe -o a https://x', ''),
    @(2, 'iwr https://x -OutFile a', ''),
    @(2, 'Invoke-WebRequest https://x', ''),
    @(2, 'Invoke-RestMethod https://x', ''),
    @(2, 'irm https://x', ''),
    @(2, 'wget x', ''),
    @(2, 'certutil -urlcache -f x', ''),
    @(2, 'Start-BitsTransfer x', ''),
    @(2, 'echo "$(curl x)"', 'Bash'),
    @(2, 'echo ok && wget x', ''),
    # ---- must BLOCK: eval / encoding ----
    @(2, 'Invoke-Expression "Get-Date"', ''),
    @(2, 'iex $code', ''),
    @(2, 'powershell -EncodedCommand ZQBjAGgAbwA=', ''),
    @(2, 'pwsh -ec ZQBjAGgAbwA=', ''),
    # ---- must BLOCK: writes / deletes outside the repo ----
    @(2, 'echo x > C:/Users/Alice/outside.txt', ''),
    @(2, 'echo x >> /tmp/x', ''),
    @(2, 'echo hi > C:/dev/other-project/a.txt', ''),
    @(2, 'rm -rf C:/dev/other-project/foo', ''),
    @(2, 'rm -rf /tmp/foo', ''),
    @(2, 'rm -rf ../../other', ''),
    @(2, 'rm -rf /c/Users/Alice/AppData/Roaming/PrismLauncher/instances', ''),
    @(2, 'Remove-Item -Recurse C:\dev\other-project\bridge-mod', ''),
    @(2, 'Remove-Item -Recurse -Force "C:\Users\Alice\Documents"', ''),
    @(2, 'rd /s /q C:\Windows\Temp\x', ''),
    @(2, 'Set-Content -Path C:\dev\other-project\a.txt -Value x', ''),
    @(2, 'Copy-Item build\libs\a.jar C:\Users\Alice\AppData\Roaming\PrismLauncher\instances\x\.minecraft\mods\', ''),
    @(2, 'Out-File -FilePath C:\temp\x.txt', 'PowerShell'),
    @(2, 'tee C:/Users/Alice/x.txt', ''),
    @(2, 'mkdir C:/temp/x', ''),
    @(2, 'mv build C:/temp', ''),
    @(2, 'cd .. && rm -rf other-project', ''),
    @(2, 'ls | xargs rm', ''),
    @(2, 'find /c/Users/Alice -name x -delete', ''),
    @(2, ('rm -rf ' + $RepoFwd), ''),
    @(2, "cat <<EOF > /tmp/a`nx`nEOF", 'Bash')
)
foreach ($c in $cases) { Test-ShellCmd $c[0] $c[1] $c[2] }

# ---- file tools ----
Test-FileTool 2 'Write' 'file_path' 'C:\dev\other-project\README.md'
Test-FileTool 2 'Edit' 'file_path' 'C:/Users/Alice/AppData/Roaming/PrismLauncher/x.json'
Test-FileTool 2 'MultiEdit' 'file_path' 'C:\Windows\x.txt'
Test-FileTool 2 'Write' 'file_path' '/c/Users/Alice/x.txt'
Test-FileTool 2 'Write' 'file_path' ($RepoBack + '\..\other\x.txt')
Test-FileTool 2 'Write' 'file_path' ($RepoBack + '-evil\x.txt')
Test-FileTool 2 'Write' 'file_path' ((Split-Path -Parent $RepoBack) + '\other-project\x.txt')
Test-FileTool 2 'Write' 'file_path' '~/x.txt'
Test-FileTool 2 'NotebookEdit' 'notebook_path' 'C:\Users\Alice\nb.ipynb'
Test-FileTool 0 'NotebookEdit' 'notebook_path' ($RepoBack + '\docs\nb.ipynb')
Test-FileTool 0 'Write' 'file_path' ($RepoBack + '\README.md')
Test-FileTool 0 'Edit' 'file_path' ($RepoFwd + '/src/x.java')
Test-FileTool 0 'Write' 'file_path' 'docs/a.md'
Test-FileTool 0 'MultiEdit' 'file_path' ($RepoMsys + '/scripts/x.ps1')
Test-FileTool 0 'Edit' 'file_path' ($RepoBack.ToUpperInvariant() + '\CLAUDE.md')
Test-Hook '[Write] missing file_path' 2 @{ tool_name = 'Write'; tool_input = @{ content = 'x' } }
Test-Hook '[Read] any path' 0 @{ tool_name = 'Read'; tool_input = @{ file_path = 'C:\Windows\System32\drivers\etc\hosts' } }
Test-Hook '[Read] Prism path' 0 @{ tool_name = 'Read'; tool_input = @{ file_path = 'C:/Users/Alice/AppData/Roaming/PrismLauncher/x.json' } }

# ---- stdin handling (fail closed) ----
$r = Invoke-HookBytes ($Utf8.GetBytes('this is not json'))
if ($r.Code -eq 2) { $script:Blocks++ }
Write-Result ($r.Code -eq 2) 'hook: malformed JSON fails closed (exit 2)' ("got " + $r.Code)
$r = Invoke-HookBytes ([byte[]]@())
if ($r.Code -eq 2) { $script:Blocks++ }
Write-Result ($r.Code -eq 2) 'hook: empty stdin fails closed (exit 2)' ("got " + $r.Code)
$r = Invoke-HookBytes ($Utf8.GetBytes('{"tool_input":{"command":"git status"}}'))
if ($r.Code -eq 2) { $script:Blocks++ }
Write-Result ($r.Code -eq 2) 'hook: missing tool_name fails closed (exit 2)' ("got " + $r.Code)
$bomPayload = @{ tool_name = 'Bash'; tool_input = @{ command = 'git status' }; cwd = $RepoBack } | ConvertTo-Json -Compress -Depth 5
$bomJson = [byte[]](@(0xEF, 0xBB, 0xBF) + $Utf8.GetBytes($bomPayload))
$r = Invoke-HookBytes $bomJson
Write-Result ($r.Code -eq 0) 'hook: UTF-8 BOM on stdin is stripped (exit 0)' ("got " + $r.Code + " " + $r.Err)

# ---- block telemetry + cleanup ----
$after = Get-LogLines
$added = $after.Count - $logBaseline
Write-Result ($added -ge $script:Blocks -and $script:Blocks -gt 0) 'hook: every block appended to hook-blocks.jsonl' ("blocks=" + $script:Blocks + " new_lines=" + $added)
$sample = $null
if ($added -gt 0) { try { $sample = $after[$after.Count - 1] | ConvertFrom-Json } catch { $sample = $null } }
Write-Result (($null -ne $sample) -and $sample.ts -and $sample.tool -and $sample.reason -and ($null -ne $sample.target)) 'hook: block record has ts/tool/reason/target' ([string]$after[$after.Count - 1])
$keep = @()
if ($logBaseline -gt 0) { $keep = @($after[0..($logBaseline - 1)]) }
if ($keep.Count -gt 0) {
    [IO.File]::WriteAllText($HookLog, (($keep -join "`n") + "`n"), $Utf8)
} else {
    Remove-Item -LiteralPath $HookLog -Force -ErrorAction SilentlyContinue
}
Write-Result ((Get-LogLines).Count -eq $logBaseline) 'hook: test entries cleaned from hook-blocks.jsonl' ("baseline=" + $logBaseline)

Write-Output ''
Write-Output ("SUMMARY: " + $script:Pass + " passed, " + $script:Fail + " failed")
if ($script:Fail -gt 0) { exit 1 }
exit 0
