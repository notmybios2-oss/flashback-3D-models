# Claude-SafetyHook.ps1
# Claude Code PreToolUse hook for the flashback-gltf repo (pure ASCII, PS 5.1).
#
# Reads the hook JSON payload from stdin and exits 0 (allow) or 2 (block, with
# the reason on stderr). Every block is FIRST appended as one JSON line
# {ts, tool, reason, target} to .claude/scratch/hook-blocks.jsonl so that
# scripts/Invoke-Claude.ps1 can audit every hook block of a run.
#
# Design:
# - FAIL CLOSED: empty stdin, invalid JSON, missing tool_name, missing file
#   path or any internal error blocks the call.
# - Write / Edit / MultiEdit / NotebookEdit: file_path / notebook_path must
#   resolve inside the repo root (Test-PathAllowed). The repo root is derived
#   from this script's location ($PSScriptRoot/..), never hardcoded, so the
#   hook works in any clone; anything else (parent / sibling directories, the
#   user profile, AppData, launcher instances, /tmp) is outside and blocked.
# - Bash / PowerShell: the command is tokenized by a quote-, escape-,
#   here-string- and heredoc-aware lexer (bash, PowerShell and cmd dialects).
#   Only words in COMMAND POSITION are matched against the verb deny lists, so
#   text inside quoted arguments (commit messages, javap class names, paths)
#   never causes false positives. Redirection targets and path arguments of
#   mutating file commands must resolve inside the repo. Command substitutions
#   ($(...), backticks, <(...)), heredoc bodies with expansion and nested
#   shells (bash -c, powershell -Command, cmd /c, Start-Process, start,
#   find -exec) are scanned recursively. In the PowerShell dialect the
#   PowerShell AST (Parser::ParseInput) is also inspected for .Kill(),
#   Invoke-Expression / iex, [Diagnostics.Process]::Start(...) and
#   [IO.File]/[IO.Directory] writes with constant paths.
# - Limits: a guard rail, not a sandbox. Runtime-computed names (string
#   concatenation, variables holding command names, runtime aliases, git
#   aliases, scripts run via -File, interpreters like python -c) are not
#   resolved. Unresolvable write / delete targets ($var, ~, %VAR%) ARE blocked.

$ErrorActionPreference = 'Stop'

# Repo root = parent of scripts/, normalized like Resolve-TargetPath (lowercase, '/').
# FAIL CLOSED (exit 2) when it cannot be derived or would be a bare drive root.
$RepoRoot = $null
try {
    $hookDir = $PSScriptRoot
    if ([string]::IsNullOrWhiteSpace($hookDir)) { $hookDir = Split-Path -Parent $MyInvocation.MyCommand.Path }
    $RepoRoot = ([IO.Path]::GetFullPath([IO.Path]::Combine($hookDir, '..')) -replace '\\', '/').ToLowerInvariant().TrimEnd('/')
} catch { $RepoRoot = $null }
if ($null -eq $RepoRoot -or $RepoRoot -notmatch '^[a-z]:/[^/]+') {
    [Console]::Error.WriteLine('BLOCKED by flashback-gltf safety hook: cannot derive the repo root (fail closed)')
    exit 2
}
$BlockLog = $RepoRoot + '/.claude/scratch/hook-blocks.jsonl'
$script:ToolName = 'unknown'
$script:Base = $RepoRoot

$Killers = @('taskkill', 'tskill', 'stop-process', 'spps', 'kill', 'pkill', 'killall', 'skill', 'xkill', 'pskill')
$Downloaders = @('curl', 'wget', 'invoke-webrequest', 'iwr', 'invoke-restmethod', 'irm', 'start-bitstransfer', 'certutil', 'bitsadmin')
$Evals = @('invoke-expression', 'iex')
$Launchers = @('prismlauncher', 'obs', 'obs64', 'obs32', 'obs-studio', 'javaw')
$Prefixes = @('sudo', 'doas', 'env', 'nohup', 'time', 'exec', 'command', 'builtin', 'nice', 'ionice', 'stdbuf', 'timeout', 'xargs', '.', 'call', 'winpty', 'noglob')
$PrefixValueOpts = @{
    'xargs' = @('-I', '-n', '-P', '-L', '-s', '-d', '-E', '-a')
    'nice' = @('-n'); 'ionice' = @('-c', '-n'); 'timeout' = @('-s', '-k'); 'sudo' = @('-u', '-g')
}
$ModeAll = @('rm', 'rmdir', 'del', 'erase', 'rd', 'remove-item', 'ri', 'unlink', 'shred', 'mkdir', 'md', 'touch',
    'tee', 'tee-object', 'new-item', 'ni', 'mv', 'move', 'move-item', 'mi', 'rename-item', 'ren', 'rni', 'rename',
    'truncate', 'clear-content', 'clc', 'ln', 'tar')
$ModeFirst = @('out-file', 'set-content', 'add-content', 'sc', 'ac', 'export-csv', 'export-clixml')
$ModeDest = @('cp', 'copy', 'copy-item', 'cpi', 'xcopy', 'robocopy', 'install', 'rsync', 'unzip', 'expand-archive', 'compress-archive')
$DeleteVerbs = @('rm', 'rmdir', 'del', 'erase', 'rd', 'remove-item', 'ri', 'unlink', 'shred', 'mv', 'move', 'move-item', 'mi')
$CmdOnly = @('del', 'erase', 'rd', 'copy', 'move', 'xcopy', 'robocopy', 'ren', 'md')
$ShortOpts = @{
    'cp' = @{ 't' = 'dest'; 'S' = 'value' }; 'mv' = @{ 't' = 'dest'; 'S' = 'value' }; 'ln' = @{ 't' = 'dest'; 'S' = 'value' }
    'install' = @{ 't' = 'dest'; 'm' = 'value'; 'o' = 'value'; 'g' = 'value' }; 'mkdir' = @{ 'm' = 'value' }
    'tar' = @{ 'C' = 'path'; 'f' = 'path' }; 'unzip' = @{ 'd' = 'dest' }; 'rsync' = @{ 'e' = 'value' }
}
$PathParams = @('path', 'literalpath', 'lp', 'pspath', 'filepath', 'name', 'target', 'directory', 'file')
$DestParams = @('destination', 'destinationpath', 'target-directory')
$ValueParams = @('value', 'encoding', 'itemtype', 'type', 'filter', 'include', 'exclude', 'inputobject', 'width',
    'credential', 'stream', 'erroraction', 'ea', 'warningaction', 'wa', 'errorvariable', 'ev', 'outvariable', 'ov',
    'outbuffer', 'ob', 'pipelinevariable', 'pv', 'informationaction', 'infa', 'informationvariable', 'iv',
    'delimiter', 'mode', 'suffix', 'compressionlevel', 'newname', 'owner', 'group', 'chmod')
$ReadOnlyGit = @('status', 'log', 'diff', 'show', 'ls-files', 'ls-tree', 'rev-parse', 'describe', 'blame',
    'cat-file', 'grep', 'shortlog', 'help', 'version', 'reflog', 'rev-list', 'for-each-ref', 'show-ref')
$EncRx = '^(?i)[-/](ec|enc|enco|encod|encode|encoded|encodedc|encodedco|encodedcom|encodedcomm|encodedcomma|encodedcomman|encodedcommand)$'

# ------------------------------------------------------------------ block ----
function Block-Tool([string]$reason, [string]$target) {
    if ($null -eq $target) { $target = '' }
    if ($target.Length -gt 400) { $target = $target.Substring(0, 400) + '...' }
    try {
        $dir = [IO.Path]::GetDirectoryName($BlockLog)
        if (-not [IO.Directory]::Exists($dir)) { [void][IO.Directory]::CreateDirectory($dir) }
        $rec = [ordered]@{
            ts = [DateTime]::UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'")
            tool = $script:ToolName
            reason = $reason
            target = $target
        }
        $line = ([pscustomobject]$rec | ConvertTo-Json -Compress) + "`n"
        $enc = New-Object System.Text.UTF8Encoding $false
        for ($a = 0; $a -lt 10; $a++) {
            try { [IO.File]::AppendAllText($BlockLog, $line, $enc); break }
            catch { Start-Sleep -Milliseconds 40 }
        }
    } catch { }
    $msg = 'BLOCKED by flashback-gltf safety hook: ' + $reason
    if ($target -ne '') { $msg = $msg + ' [' + $target + ']' }
    [Console]::Error.WriteLine($msg)
    exit 2
}

# ------------------------------------------------------------------ paths ----
function Resolve-TargetPath([string]$p, $base) {
    # Returns a normalized absolute path (lowercase, forward slashes) or $null
    # when the path cannot be resolved statically.
    if ($null -eq $p) { return $null }
    $s = $p.Trim()
    if ($s -eq '') { return $null }
    $s = $s -replace '^(\$PWD|\$\{PWD\}|\$\(pwd\))(?=[\\/]|$)', '.'
    if ($s -match '^[~$%]') { return $null }
    $s = $s -replace '\\', '/'
    if ($s -match '^//') { return $null }
    if ($s -match '^/([A-Za-z])(/|$)') {
        $s = $matches[1] + ':/' + $s.Substring(2).TrimStart('/')
    } elseif ($s -match '^/') {
        return $null
    }
    if ($s -notmatch '^[A-Za-z]:') {
        if ($null -eq $base) { return $null }
        $s = $base + '/' + $s
    } elseif ($s -notmatch '^[A-Za-z]:/') {
        return $null
    }
    $s = $s -replace '[*?<>|"]', '_'
    try { $full = [IO.Path]::GetFullPath(($s -replace '/', '\')) } catch { return $null }
    $r = ($full -replace '\\', '/').ToLowerInvariant()
    if ($r.Length -gt 3) { $r = $r.TrimEnd('/') }
    return $r
}

function Test-Inside([string]$r) {
    if ($null -eq $r -or $r -eq '') { return $false }
    return ($r -eq $RepoRoot -or $r.StartsWith($RepoRoot + '/'))
}

function Test-PathAllowed([string]$p) {
    return (Test-Inside (Resolve-TargetPath $p $script:Base))
}

function Assert-PathAllowed([string]$p, [string]$what, [bool]$isDelete) {
    $r = Resolve-TargetPath $p $script:Base
    if (-not (Test-Inside $r)) {
        Block-Tool ($what + ' target outside the repo root ' + $RepoRoot + ' (or unresolvable)') $p
    }
    if ($isDelete -and ($r -eq $RepoRoot -or $r -eq ($RepoRoot + '/.git') -or $r.StartsWith($RepoRoot + '/.git/'))) {
        Block-Tool ($what + ' of the repo root or .git is not allowed') $p
    }
}

function Get-Verb([string]$v) {
    if ($null -eq $v) { return '' }
    $s = $v.Trim() -replace '^.*[\\/]', ''
    $s = $s.ToLowerInvariant() -replace '\.(exe|bat|cmd|com|ps1|sh)$', ''
    return $s
}

function Join-Quoted($vals) {
    $out = New-Object System.Collections.Generic.List[string]
    foreach ($v in $vals) {
        if ($v -match '[\s;&|<>()$`"'']' -or $v -eq '') { $out.Add("'" + ($v -replace "'", "'\''") + "'") }
        else { $out.Add($v) }
    }
    return ($out -join ' ')
}

# ------------------------------------------------------------------ lexer ----
function Find-Close([string]$t, [int]$start, [string]$open, [string]$close) {
    $depth = 1
    for ($j = $start; $j -lt $t.Length; $j++) {
        $ch = [string]$t[$j]
        if ($ch -ceq $open) { $depth++ }
        elseif ($ch -ceq $close) { $depth--; if ($depth -eq 0) { return $j } }
    }
    return -1
}

function Add-Substitutions([string]$s, $nested) {
    $p = 0
    while ($true) {
        $k = $s.IndexOf('$(', $p)
        if ($k -lt 0) { return }
        $e = Find-Close $s ($k + 2) '(' ')'
        if ($e -lt 0) { $nested.Add($s.Substring($k + 2)); return }
        $nested.Add($s.Substring($k + 2, $e - $k - 2))
        $p = $e + 1
    }
}

function Add-Word($st) {
    if ($st.InWord) {
        $st.Toks.Add(@{ K = 'w'; V = $st.Sb.ToString(); Q = $st.Quoted; U = $st.Ub.ToString() })
    }
    [void]$st.Sb.Clear(); [void]$st.Ub.Clear()
    $st.InWord = $false; $st.Quoted = $false
}

function Add-Op($st, [string]$v) {
    Add-Word $st
    $st.Toks.Add(@{ K = 'op'; V = $v; Q = $false; U = $v })
}

function Skip-Heredocs([string]$t, [int]$i, $docs, $nested) {
    $n = $t.Length
    foreach ($doc in $docs) {
        while ($i -lt $n) {
            $e = $t.IndexOf("`n", $i)
            if ($e -lt 0) { $line = $t.Substring($i); $next = $n } else { $line = $t.Substring($i, $e - $i); $next = $e + 1 }
            $cmp = $line.TrimEnd([char]13)
            if ($doc.Strip) { $cmp = $cmp.TrimStart([char]9) }
            $i = $next
            if ($cmp -ceq $doc.Delim) { break }
            if ($doc.Expand) { Add-Substitutions $line $nested }
        }
    }
    return $i
}

function Get-ShellTokens([string]$t, [string]$d, $nested) {
    $st = @{
        Toks = (New-Object System.Collections.Generic.List[object])
        Sb = (New-Object System.Text.StringBuilder)
        Ub = (New-Object System.Text.StringBuilder)
        InWord = $false; Quoted = $false
    }
    $SQ = @("'"); $DQ = @('"')
    if ($d -eq 'ps') {
        $SQ = @("'", [string][char]0x2018, [string][char]0x2019, [string][char]0x201A, [string][char]0x201B)
        $DQ = @('"', [string][char]0x201C, [string][char]0x201D, [string][char]0x201E)
    } elseif ($d -eq 'cmd') {
        $SQ = @()
    }
    $docs = New-Object System.Collections.Generic.List[object]
    $n = $t.Length
    $i = 0
    while ($i -lt $n) {
        $c = [string]$t[$i]
        $nx = ''
        if ($i + 1 -lt $n) { $nx = [string]$t[$i + 1] }

        if ($c -ceq "`n") {
            Add-Op $st 'nl'
            $i++
            if ($docs.Count -gt 0) { $i = Skip-Heredocs $t $i $docs $nested; $docs.Clear() }
            continue
        }
        if ($c -ceq ' ' -or $c -ceq "`t" -or $c -ceq "`r") { Add-Word $st; $i++; continue }
        if ($c -ceq '#' -and -not $st.InWord -and $d -ne 'cmd') {
            $e = $t.IndexOf("`n", $i)
            if ($e -lt 0) { $i = $n } else { $i = $e }
            continue
        }
        if ($d -eq 'ps' -and $c -ceq '<' -and $nx -ceq '#') {
            Add-Word $st
            $e = $t.IndexOf('#>', $i + 2)
            if ($e -lt 0) { $i = $n } else { $i = $e + 2 }
            continue
        }
        # PowerShell here-strings @' ... '@ and @" ... "@
        if ($d -eq 'ps' -and $c -ceq '@' -and -not $st.InWord -and ($nx -ceq "'" -or $nx -ceq '"')) {
            $lineEnd = $t.IndexOf("`n", $i + 2)
            if ($lineEnd -ge 0 -and $t.Substring($i + 2, $lineEnd - $i - 2).Trim() -eq '') {
                $e = $t.IndexOf("`n" + $nx + '@', $lineEnd)
                if ($e -lt 0) { $body = $t.Substring($lineEnd + 1); $i = $n }
                else {
                    $len = $e - $lineEnd - 1
                    if ($len -lt 0) { $len = 0 }
                    $body = $t.Substring($lineEnd + 1, $len)
                    $i = $e + 3
                }
                if ($nx -ceq '"') { Add-Substitutions $body $nested }
                [void]$st.Sb.Append($body); $st.InWord = $true; $st.Quoted = $true
                continue
            }
        }
        # single quotes: literal
        if ($SQ -ccontains $c) {
            $j = $i + 1
            $q = New-Object System.Text.StringBuilder
            while ($j -lt $n) {
                $cj = [string]$t[$j]
                if ($SQ -ccontains $cj) {
                    if ($d -eq 'ps' -and $j + 1 -lt $n -and ($SQ -ccontains [string]$t[$j + 1])) { [void]$q.Append("'"); $j += 2; continue }
                    break
                }
                [void]$q.Append($cj); $j++
            }
            [void]$st.Sb.Append($q.ToString()); $st.InWord = $true; $st.Quoted = $true
            $i = $j + 1
            continue
        }
        # double quotes: escapes + command substitution
        if ($DQ -ccontains $c) {
            $j = $i + 1
            $q = New-Object System.Text.StringBuilder
            while ($j -lt $n) {
                $cj = [string]$t[$j]
                $cn = ''
                if ($j + 1 -lt $n) { $cn = [string]$t[$j + 1] }
                if ($d -eq 'bash' -and $cj -ceq '\') {
                    if ($cn -ne '' -and ('$`"\' + "`n").Contains($cn)) {
                        if ($cn -cne "`n") { [void]$q.Append($cn) }
                        $j += 2; continue
                    }
                    [void]$q.Append($cj); $j++; continue
                }
                if ($d -eq 'ps' -and $cj -ceq '`') { [void]$q.Append($cn); $j += 2; continue }
                if ($d -ne 'cmd' -and $cj -ceq '$' -and $cn -ceq '(') {
                    $e = Find-Close $t ($j + 2) '(' ')'
                    if ($e -lt 0) { $nested.Add($t.Substring($j + 2)); $j = $n; break }
                    $nested.Add($t.Substring($j + 2, $e - $j - 2))
                    [void]$q.Append($t.Substring($j, $e - $j + 1))
                    $j = $e + 1; continue
                }
                if ($d -eq 'bash' -and $cj -ceq '`') {
                    $e = $t.IndexOf('`', $j + 1)
                    if ($e -lt 0) { $nested.Add($t.Substring($j + 1)); $j = $n; break }
                    $nested.Add($t.Substring($j + 1, $e - $j - 1))
                    $j = $e + 1; continue
                }
                if ($DQ -ccontains $cj) {
                    if ($d -eq 'ps' -and ($DQ -ccontains $cn)) { [void]$q.Append('"'); $j += 2; continue }
                    break
                }
                [void]$q.Append($cj); $j++
            }
            [void]$st.Sb.Append($q.ToString()); $st.InWord = $true; $st.Quoted = $true
            $i = $j + 1
            continue
        }
        # escapes outside quotes
        if (($d -eq 'bash' -and $c -ceq '\') -or ($d -eq 'ps' -and $c -ceq '`') -or ($d -eq 'cmd' -and $c -ceq '^')) {
            if ($nx -ceq "`n" -or $nx -ceq "`r") { $i += 2; continue }
            if ($nx -ne '') { [void]$st.Sb.Append($nx); [void]$st.Ub.Append($nx); $st.InWord = $true }
            $i += 2; continue
        }
        if ($d -eq 'bash' -and $c -ceq '`') {
            $e = $t.IndexOf('`', $i + 1)
            if ($e -lt 0) { $nested.Add($t.Substring($i + 1)); $i = $n; continue }
            $nested.Add($t.Substring($i + 1, $e - $i - 1))
            [void]$st.Sb.Append($t.Substring($i, $e - $i + 1)); $st.InWord = $true
            $i = $e + 1; continue
        }
        if ($d -ne 'cmd' -and $c -ceq '$' -and $nx -ceq '(') {
            $e = Find-Close $t ($i + 2) '(' ')'
            if ($e -lt 0) { $nested.Add($t.Substring($i + 2)); $i = $n; continue }
            $nested.Add($t.Substring($i + 2, $e - $i - 2))
            $raw = $t.Substring($i, $e - $i + 1)
            [void]$st.Sb.Append($raw); [void]$st.Ub.Append($raw); $st.InWord = $true
            $i = $e + 1; continue
        }
        if ($d -ne 'cmd' -and $c -ceq '$' -and $nx -ceq '{') {
            $e = $t.IndexOf('}', $i + 2)
            if ($e -lt 0) { $e = $n - 1 }
            $raw = $t.Substring($i, $e - $i + 1)
            [void]$st.Sb.Append($raw); [void]$st.Ub.Append($raw); $st.InWord = $true
            $i = $e + 1; continue
        }
        if ($d -eq 'bash' -and $c -ceq '{' -and $nx -ceq '}') {
            [void]$st.Sb.Append('{}'); [void]$st.Ub.Append('{}'); $st.InWord = $true
            $i += 2; continue
        }
        if ($c -ceq '&' -and $nx -ceq '>') { Add-Word $st; $i++; continue }
        # output redirection
        if ($c -ceq '>') {
            $w = $st.Sb.ToString()
            if ($st.InWord -and -not $st.Quoted -and $w -match '^(\d+|\*)$') {
                [void]$st.Sb.Clear(); [void]$st.Ub.Clear(); $st.InWord = $false
            } else {
                Add-Word $st
            }
            $j = $i + 1
            if ($j -lt $n -and ([string]$t[$j] -ceq '>' -or [string]$t[$j] -ceq '|')) { $j++ }
            if ($d -eq 'bash' -and $j -lt $n -and [string]$t[$j] -ceq '(') {
                $e = Find-Close $t ($j + 1) '(' ')'
                if ($e -lt 0) { $nested.Add($t.Substring($j + 1)); $i = $n; continue }
                $nested.Add($t.Substring($j + 1, $e - $j - 1))
                $i = $e + 1; continue
            }
            if ($j -lt $n -and [string]$t[$j] -ceq '&') {
                $k = $j + 1
                if ($k -lt $n -and ([string]$t[$k] -match '^[0-9-]$')) {
                    while ($k -lt $n -and ([string]$t[$k] -match '^[0-9-]$')) { $k++ }
                    $st.Toks.Add(@{ K = 'dup'; V = 'dup'; Q = $false; U = '>' })
                    $i = $k; continue
                }
                $j = $k
            }
            $st.Toks.Add(@{ K = 'redir'; V = '>'; Q = $false; U = '>' })
            $i = $j; continue
        }
        # input redirection, heredocs, process substitution
        if ($c -ceq '<') {
            Add-Word $st
            if ($d -eq 'bash' -and $nx -ceq '<') {
                if ($i + 2 -lt $n -and [string]$t[$i + 2] -ceq '<') {
                    $st.Toks.Add(@{ K = 'in'; V = '<<<'; Q = $false; U = '<' }); $i += 3; continue
                }
                $j = $i + 2; $strip = $false
                if ($j -lt $n -and [string]$t[$j] -ceq '-') { $strip = $true; $j++ }
                while ($j -lt $n -and ([string]$t[$j] -ceq ' ' -or [string]$t[$j] -ceq "`t")) { $j++ }
                $k = $j
                while ($k -lt $n -and -not (" `t`r`n;|&<>()".Contains([string]$t[$k]))) { $k++ }
                $rawDelim = $t.Substring($j, $k - $j)
                $delim = $rawDelim -replace '[''"\\]', ''
                if ($delim -ne '') { $docs.Add(@{ Delim = $delim; Strip = $strip; Expand = ($rawDelim -notmatch '[''"\\]') }) }
                $i = $k; continue
            }
            if ($d -eq 'bash' -and $nx -ceq '(') {
                $e = Find-Close $t ($i + 2) '(' ')'
                if ($e -lt 0) { $nested.Add($t.Substring($i + 2)); $i = $n; continue }
                $nested.Add($t.Substring($i + 2, $e - $i - 2))
                $i = $e + 1; continue
            }
            $st.Toks.Add(@{ K = 'in'; V = '<'; Q = $false; U = '<' }); $i++; continue
        }
        if ($c -ceq '|') {
            if ($nx -ceq '|') { Add-Op $st '||'; $i += 2 } else { Add-Op $st '|'; $i++ }
            continue
        }
        if ($c -ceq '&') {
            if ($nx -ceq '&') { Add-Op $st '&&'; $i += 2 } else { Add-Op $st '&'; $i++ }
            continue
        }
        if ($c -ceq ';' -or $c -ceq '(' -or $c -ceq ')' -or $c -ceq '{' -or $c -ceq '}') { Add-Op $st $c; $i++; continue }
        [void]$st.Sb.Append($c); [void]$st.Ub.Append($c); $st.InWord = $true
        $i++
    }
    Add-Word $st
    return ,$st.Toks
}

# ----------------------------------------------------------------- checks ----
function Test-VerbBasic([string]$verb, [string]$raw) {
    if ($Killers -contains $verb) { Block-Tool ("process killer '" + $verb + "' is not allowed") $raw }
    if ($Downloaders -contains $verb) { Block-Tool ("network downloader '" + $verb + "' is not allowed") $raw }
    if ($Evals -contains $verb) { Block-Tool ("eval bypass '" + $verb + "' is not allowed") $raw }
    if (($Launchers -contains $verb) -or ($verb -match 'premiere')) {
        Block-Tool ("launching protected app '" + $verb + "' is not allowed") $raw
    }
}

function Test-PsAst([string]$text, [int]$depth) {
    $tk = $null; $er = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseInput($text, [ref]$tk, [ref]$er)
    if ($null -eq $ast) { return }
    $members = $ast.FindAll({ param($a) $a -is [System.Management.Automation.Language.InvokeMemberExpressionAst] }, $true)
    foreach ($m in $members) {
        $name = ''
        if ($m.Member -is [System.Management.Automation.Language.StringConstantExpressionAst]) { $name = [string]$m.Member.Value }
        if ($name -ieq 'Kill') { Block-Tool 'process .Kill() call is not allowed (AST)' $m.Extent.Text }
        $target = [string]$m.Expression.Extent.Text
        $consts = @()
        $margs = $m.Arguments
        if ($null -eq $margs) { $margs = @() }
        foreach ($arg in $margs) {
            if ($arg -is [System.Management.Automation.Language.StringConstantExpressionAst]) { $consts += [string]$arg.Value }
        }
        if ($name -ieq 'Start' -and $target -match '(?i)process\]') {
            foreach ($cv in $consts) { Test-Command $cv 'ps' ($depth + 1) }
        }
        if ($target -match '(?i)(io\.)?(file|directory)\]$' -and $name -match '(?i)^(write|append|create|delete|copy|move|replace|open|set)') {
            foreach ($cv in $consts) {
                if ($cv -match '^[A-Za-z]:|^[\\/~]|\.\.') { Assert-PathAllowed $cv ('[' + $name + ']') $true }
            }
        }
    }
    $cmds = $ast.FindAll({ param($a) $a -is [System.Management.Automation.Language.CommandAst] }, $true)
    foreach ($c in $cmds) {
        $cn = $c.GetCommandName()
        if ($cn) { Test-VerbBasic (Get-Verb $cn) $cn }
    }
}

function Test-Command([string]$text, [string]$d, [int]$depth) {
    if ($depth -gt 8) { Block-Tool 'command nesting too deep to inspect' $text }
    if ([string]::IsNullOrWhiteSpace($text)) { return }
    $nested = New-Object System.Collections.Generic.List[string]
    $toks = Get-ShellTokens $text $d $nested
    $sbStrip = New-Object System.Text.StringBuilder
    foreach ($tk in $toks) { [void]$sbStrip.Append($tk.U).Append(' ') }
    $stripped = $sbStrip.ToString()
    if ($stripped -match '(?i)\.kill\s*\(') { Block-Tool 'process .Kill() call is not allowed' $text }
    foreach ($tk in $toks) {
        if ($tk.K -eq 'w' -and -not $tk.Q -and $tk.V -match $EncRx) {
            Block-Tool 'encoded command (-EncodedCommand / -ec) is not allowed' $tk.V
        }
    }
    if ($d -eq 'ps') { Test-PsAst $text $depth }

    $seg = New-Object System.Collections.Generic.List[object]
    for ($x = 0; $x -lt $toks.Count; $x++) {
        $tk = $toks[$x]
        if ($tk.K -eq 'w') { $seg.Add($tk); continue }
        if ($tk.K -eq 'redir') {
            if ($x + 1 -lt $toks.Count -and $toks[$x + 1].K -eq 'w') {
                $tv = $toks[$x + 1].V
                if ($tv -notmatch '^(?i)(/dev/null|nul|nul:|\$null|/dev/stdout|/dev/stderr|con)$') {
                    Assert-PathAllowed $tv 'redirection' $false
                }
                $x++
            }
            continue
        }
        if ($tk.K -eq 'in') {
            if ($x + 1 -lt $toks.Count -and $toks[$x + 1].K -eq 'w') { $x++ }
            continue
        }
        if ($tk.K -eq 'dup') { continue }
        Test-Segment $seg $d $depth
        $seg = New-Object System.Collections.Generic.List[object]
    }
    Test-Segment $seg $d $depth
    foreach ($s in $nested) { Test-Command $s $d ($depth + 1) }
}

function Get-Positionals($at) {
    $out = New-Object System.Collections.Generic.List[string]
    foreach ($tk in $at) {
        if (-not $tk.Q -and $tk.V.Length -gt 1 -and $tk.V.StartsWith('-')) { continue }
        $out.Add($tk.V)
    }
    return ,$out
}

function Test-Segment($words, [string]$d, [int]$depth) {
    $cnt = $words.Count
    $viaXargs = $false
    $idx = 0
    while ($idx -lt $cnt) {
        $w = $words[$idx]
        if (-not $w.Q -and $w.V -match '^[A-Za-z_][A-Za-z0-9_]*=') { $idx++; continue }
        $pv = Get-Verb $w.V
        if ($Prefixes -contains $pv) {
            if ($pv -eq 'xargs') { $viaXargs = $true }
            $vopts = @()
            if ($PrefixValueOpts.ContainsKey($pv)) { $vopts = $PrefixValueOpts[$pv] }
            $idx++
            while ($idx -lt $cnt -and -not $words[$idx].Q) {
                $ov = $words[$idx].V
                if ($vopts -ccontains $ov) { $idx += 2; continue }
                if ($ov -match '^-' -or ($pv -eq 'timeout' -and $ov -match '^[0-9.]+[smhd]?$') -or
                    ($pv -eq 'env' -and $ov -match '^[A-Za-z_][A-Za-z0-9_]*=')) { $idx++; continue }
                break
            }
            continue
        }
        break
    }
    if ($idx -ge $cnt) { return }
    $verbTok = $words[$idx]
    $verb = Get-Verb $verbTok.V
    $at = New-Object System.Collections.Generic.List[object]
    for ($k = $idx + 1; $k -lt $cnt; $k++) { $at.Add($words[$k]) }

    Test-VerbBasic $verb $verbTok.V

    if ($verb -eq 'git') { Test-Git $at; return }
    if ($verb -eq 'gh') { Test-Gh $at; return }
    if ($verb -eq 'gradlew' -or $verb -eq 'gradle') { Test-Gradle $at; return }
    if ($verb -eq 'wmic') {
        foreach ($tk in $at) { if ($tk.V -match '^(?i)process$') { Block-Tool 'wmic process is not allowed' $tk.V } }
        return
    }
    if (@('powershell', 'pwsh', 'powershell_ise') -contains $verb) { Test-PsLaunch $at $depth; return }
    if (@('bash', 'sh', 'zsh', 'dash', 'ksh', 'git-bash') -contains $verb) { Test-BashLaunch $at $depth; return }
    if ($verb -eq 'wsl') {
        $vals = New-Object System.Collections.Generic.List[string]
        foreach ($tk in $at) { $vals.Add($tk.V) }
        Test-Command (Join-Quoted $vals) 'bash' ($depth + 1)
        return
    }
    if ($verb -eq 'cmd') { Test-CmdLaunch $at $depth; return }
    if (@('start-process', 'saps') -contains $verb -or ($verb -eq 'start' -and $d -eq 'ps')) { Test-StartProcess $at $depth; return }
    if ($verb -eq 'start') { Test-CmdStart $at $depth; return }
    if (@('invoke-item', 'ii', 'explorer', 'xdg-open', 'open', 'cygstart', 'rundll32', 'runas') -contains $verb) {
        foreach ($p in (Get-Positionals $at)) { Test-VerbBasic (Get-Verb $p) $p }
        return
    }
    if ($verb -eq 'find') { Test-Find $at $depth; return }
    if (@('cd', 'chdir', 'set-location', 'sl', 'pushd', 'push-location') -contains $verb) { Update-Base $verb $at $d; return }
    if (@('popd', 'pop-location') -contains $verb) { $script:Base = $null; return }
    if ($verb -eq 'dd') {
        foreach ($tk in $at) { if ($tk.V -match '^of=(.+)$') { Assert-PathAllowed $matches[1] 'dd' $false } }
        return
    }
    if ($verb -eq 'sed') { Test-Sed $at; return }
    if ($ModeAll -contains $verb -or $ModeFirst -contains $verb -or $ModeDest -contains $verb) {
        if ($viaXargs) { Block-Tool ("mutating command '" + $verb + "' fed by xargs cannot be verified") $verbTok.V }
        Test-Mutating $verb $at $d
        return
    }
}

function Update-Base([string]$verb, $at, [string]$d) {
    $target = $null
    for ($k = 0; $k -lt $at.Count; $k++) {
        $v = $at[$k].V
        if (-not $at[$k].Q -and $v -match '^(?i)-(path|literalpath|lp)$' -and $k + 1 -lt $at.Count) { $target = $at[$k + 1].V; break }
        if (-not $at[$k].Q -and $v.Length -gt 1 -and $v.StartsWith('-')) { continue }
        $target = $v; break
    }
    if ($null -eq $target) {
        if ($d -eq 'bash') { $script:Base = $null }
        return
    }
    if ($target -eq '-') { $script:Base = $null; return }
    $script:Base = Resolve-TargetPath $target $script:Base
}

function Get-ParamKind([string]$verb, [string]$raw, [string]$name, [string]$d) {
    if ($raw -cmatch '^-[A-Za-z]$' -and $ShortOpts.ContainsKey($verb)) {
        $m = $ShortOpts[$verb]
        $letter = $raw.Substring(1)
        foreach ($key in $m.Keys) { if ($key -ceq $letter) { return $m[$key] } }
        return 'switch'
    }
    if ($PathParams -contains $name) { return 'path' }
    if ($DestParams -contains $name) { return 'dest' }
    if ($ValueParams -contains $name) { return 'value' }
    if ($d -eq 'ps' -and $name.Length -ge 3) {
        foreach ($p in $DestParams) { if ($p.StartsWith($name)) { return 'dest' } }
        foreach ($p in $PathParams) { if ($p.StartsWith($name)) { return 'path' } }
        foreach ($p in $ValueParams) { if ($p.StartsWith($name)) { return 'value' } }
    }
    return 'switch'
}

function Test-Mutating([string]$verb, $at, [string]$d) {
    $cmdStyle = ($d -eq 'cmd') -or ($CmdOnly -contains $verb)
    $isDelete = $DeleteVerbs -contains $verb
    $pos = New-Object System.Collections.Generic.List[string]
    $paramPaths = New-Object System.Collections.Generic.List[string]
    $dest = $null
    for ($k = 0; $k -lt $at.Count; $k++) {
        $tk = $at[$k]; $v = $tk.V
        if (-not $tk.Q -and $v.Length -gt 1 -and $v.StartsWith('-')) {
            $name = $v.TrimStart('-'); $val = $null
            $sepAt = $name.IndexOfAny([char[]]@('=', ':'))
            if ($sepAt -gt 0) { $val = $name.Substring($sepAt + 1); $name = $name.Substring(0, $sepAt) }
            $rawOpt = $v
            if ($sepAt -gt 0) { $rawOpt = '' }
            $kind = Get-ParamKind $verb $rawOpt $name.ToLowerInvariant() $d
            if ($kind -eq 'switch') { continue }
            if ($null -eq $val) {
                if ($k + 1 -ge $at.Count) { continue }
                $k++; $val = $at[$k].V
            }
            if ($kind -eq 'path') { $paramPaths.Add($val) }
            elseif ($kind -eq 'dest') { $dest = $val }
            continue
        }
        if ($cmdStyle -and -not $tk.Q -and $v -match '^/[A-Za-z?]{1,3}(:\S*)?$') { continue }
        if ($d -eq 'ps' -and -not $tk.Q -and $v.Contains(',')) {
            foreach ($part in $v.Split(',')) { if ($part -ne '') { $pos.Add($part) } }
        } else {
            $pos.Add($v)
        }
    }
    $check = New-Object System.Collections.Generic.List[string]
    if ($ModeAll -contains $verb) {
        foreach ($p in $paramPaths) { $check.Add($p) }
        foreach ($p in $pos) { $check.Add($p) }
        if ($null -ne $dest) { $check.Add($dest) }
    } elseif ($ModeFirst -contains $verb) {
        if ($paramPaths.Count -gt 0) { foreach ($p in $paramPaths) { $check.Add($p) } }
        elseif ($pos.Count -gt 0) { $check.Add($pos[0]) }
    } else {
        if ($null -ne $dest) { $check.Add($dest) }
        elseif ($verb -eq 'robocopy') { if ($pos.Count -ge 2) { $check.Add($pos[1]) } }
        elseif ($verb -eq 'unzip') { $check.Add('.') }
        elseif ($verb -eq 'expand-archive' -or $verb -eq 'compress-archive') {
            if ($pos.Count -ge 2) { $check.Add($pos[1]) } else { $check.Add('.') }
        }
        elseif ($pos.Count -ge 2) { $check.Add($pos[$pos.Count - 1]) }
        else { $check.Add('.') }
    }
    foreach ($p in $check) { Assert-PathAllowed $p $verb $isDelete }
}

function Test-Sed($at) {
    $inplace = $false; $scriptOpt = $false
    $pos = New-Object System.Collections.Generic.List[string]
    for ($k = 0; $k -lt $at.Count; $k++) {
        $tk = $at[$k]; $v = $tk.V
        if (-not $tk.Q -and $v.Length -gt 1 -and $v.StartsWith('-')) {
            if ($v -cmatch '^-[A-Za-z]*i' -or $v -like '--in-place*') { $inplace = $true }
            if ($v -ceq '-e' -or $v -ceq '-f') { $scriptOpt = $true; $k++ }
            elseif ($v -like '--expression*' -or $v -like '--file*') { $scriptOpt = $true }
            continue
        }
        $pos.Add($v)
    }
    if (-not $inplace) { return }
    $start = 1
    if ($scriptOpt) { $start = 0 }
    for ($k = $start; $k -lt $pos.Count; $k++) { Assert-PathAllowed $pos[$k] 'sed -i' $false }
}

function Test-Git($at) {
    $sub = $null; $cdir = $null; $k = 0
    while ($k -lt $at.Count) {
        $v = $at[$k].V
        if ($v -ceq '-C') { if ($k + 1 -lt $at.Count) { $cdir = $at[$k + 1].V }; $k += 2; continue }
        if ($v -ceq '-c' -or @('--git-dir', '--work-tree', '--namespace', '--exec-path', '--config-env') -contains $v) { $k += 2; continue }
        if ($v.StartsWith('-')) { $k++; continue }
        $sub = $v.ToLowerInvariant(); break
    }
    if ($null -eq $sub) { return }
    $rest = New-Object System.Collections.Generic.List[string]
    for ($j = $k + 1; $j -lt $at.Count; $j++) { $rest.Add($at[$j].V) }
    $firstArg = $null
    foreach ($r in $rest) { if (-not $r.StartsWith('-')) { $firstArg = $r.ToLowerInvariant(); break } }

    if (@('push', 'fetch', 'pull', 'clone') -contains $sub) { Block-Tool ('git ' + $sub + ' (remote sync) is not allowed') ('git ' + $sub) }
    if ($sub -eq 'remote' -and @('add', 'set-url', 'remove', 'rm', 'rename', 'set-head', 'set-branches', 'prune', 'update') -contains $firstArg) {
        Block-Tool ('git remote ' + $firstArg + ' is not allowed') ('git remote ' + $firstArg)
    }
    if ($sub -eq 'submodule' -and @('add', 'update', 'sync') -contains $firstArg) {
        Block-Tool ('git submodule ' + $firstArg + ' is not allowed (network)') ('git submodule ' + $firstArg)
    }
    if ($sub -eq 'worktree' -and $firstArg -eq 'add') {
        $seenAdd = $false
        for ($j = 0; $j -lt $rest.Count; $j++) {
            $r = $rest[$j]
            if (-not $seenAdd) { if ($r -eq 'add') { $seenAdd = $true }; continue }
            if (@('-b', '-B', '--reason') -ccontains $r) { $j++; continue }
            if ($r.StartsWith('-')) { continue }
            Assert-PathAllowed $r 'git worktree add' $false
            break
        }
    }
    if (-not ($ReadOnlyGit -contains $sub)) {
        if ($null -ne $cdir) {
            if (-not (Test-PathAllowed $cdir)) { Block-Tool ('mutating git ' + $sub + ' with -C outside the repo') $cdir }
        } elseif (-not (Test-Inside $script:Base)) {
            Block-Tool ('mutating git ' + $sub + ' while the working directory is outside the repo') ([string]$script:Base)
        }
    }
}

function Test-Gh($at) {
    $sub = $null
    foreach ($tk in $at) { if (-not $tk.V.StartsWith('-')) { $sub = $tk.V.ToLowerInvariant(); break } }
    if (@('pr', 'repo', 'release', 'gist') -contains $sub) { Block-Tool ('gh ' + $sub + ' is not allowed') ('gh ' + $sub) }
    if ($sub -eq 'api') {
        for ($k = 0; $k -lt $at.Count; $k++) {
            $v = $at[$k].V
            if (($v -ceq '-X' -or $v -eq '--method') -and $k + 1 -lt $at.Count -and $at[$k + 1].V -notmatch '^(?i)get$') {
                Block-Tool 'gh api with a mutating method is not allowed' $at[$k + 1].V
            }
            if ($v -match '^(?i)--method=(?!get$)') { Block-Tool 'gh api with a mutating method is not allowed' $v }
            if ($v -cmatch '^-[fF]$' -or $v -match '^--(raw-)?field|^--input') { Block-Tool 'gh api with request fields is not allowed' $v }
        }
    }
}

function Test-Gradle($at) {
    foreach ($tk in $at) {
        $v = $tk.V
        if ($v -match '(?i)allowRunClient') { Block-Tool 'enabling run tasks (-PallowRunClient) is not allowed' $v }
        if ($v.StartsWith('-')) { continue }
        if ($v -match '(?i)(^|:)run((c|s|d|g)[a-z]*)?$' -or $v -cmatch '(^|:)r[CS][a-z]*$') {
            Block-Tool ('gradle run task ' + $v + ' (launches Minecraft) is not allowed') $v
        }
    }
}

function Test-PsLaunch($at, [int]$depth) {
    $psVal = @('executionpolicy', 'windowstyle', 'outputformat', 'inputformat', 'version', 'psconsolefile',
        'configurationname', 'workingdirectory', 'settingsfile', 'custompipename')
    for ($k = 0; $k -lt $at.Count; $k++) {
        $tk = $at[$k]; $lv = $tk.V.ToLowerInvariant()
        if (-not $tk.Q -and $lv.Length -gt 1 -and ($lv.StartsWith('-') -or $lv.StartsWith('/'))) {
            $nm = $lv.Substring(1)
            if ($nm -eq 'e' -or $nm -eq 'ec' -or ($nm.Length -ge 2 -and 'encodedcommand'.StartsWith($nm))) {
                Block-Tool 'powershell -EncodedCommand is not allowed' $tk.V
            }
            if ('command'.StartsWith($nm)) {
                $vals = New-Object System.Collections.Generic.List[string]
                for ($j = $k + 1; $j -lt $at.Count; $j++) { $vals.Add($at[$j].V) }
                $inner = $vals -join ' '
                if ($inner.Trim() -eq '-') { Block-Tool 'powershell -Command - (stdin script) cannot be inspected' $inner }
                Test-Command $inner 'ps' ($depth + 1)
                return
            }
            if ('file'.StartsWith($nm)) { return }
            $isVal = (@('ep', 'ex', 'wd', 'v', 'w', 'o', 'if', 'of') -contains $nm)
            if (-not $isVal -and $nm.Length -ge 3) { foreach ($p in $psVal) { if ($p.StartsWith($nm)) { $isVal = $true } } }
            if ($isVal) { $k++ }
            continue
        }
        $vals = New-Object System.Collections.Generic.List[string]
        for ($j = $k; $j -lt $at.Count; $j++) { $vals.Add($at[$j].V) }
        Test-Command ($vals -join ' ') 'ps' ($depth + 1)
        return
    }
}

function Test-BashLaunch($at, [int]$depth) {
    for ($k = 0; $k -lt $at.Count; $k++) {
        $tk = $at[$k]
        if (-not $tk.Q -and $tk.V -cmatch '^-[A-Za-z]*c[A-Za-z]*$') {
            if ($k + 1 -lt $at.Count) { Test-Command $at[$k + 1].V 'bash' ($depth + 1) }
            return
        }
        if (-not $tk.Q -and $tk.V.StartsWith('-')) { continue }
        return
    }
}

function Test-CmdLaunch($at, [int]$depth) {
    for ($k = 0; $k -lt $at.Count; $k++) {
        if ($at[$k].V -match '^(?i)/[ck]$') {
            $vals = New-Object System.Collections.Generic.List[string]
            for ($j = $k + 1; $j -lt $at.Count; $j++) { $vals.Add($at[$j].V) }
            Test-Command ($vals -join ' ') 'cmd' ($depth + 1)
            return
        }
    }
}

function Test-CmdStart($at, [int]$depth) {
    $k = 0; $titleSeen = $false
    $vals = New-Object System.Collections.Generic.List[string]
    for (; $k -lt $at.Count; $k++) {
        $tk = $at[$k]
        if ($vals.Count -eq 0 -and -not $tk.Q -and $tk.V -match '^/') { if ($tk.V -match '^(?i)/d$') { $k++ }; continue }
        if ($vals.Count -eq 0 -and $tk.Q -and -not $titleSeen) { $titleSeen = $true; continue }
        $vals.Add($tk.V)
    }
    if ($vals.Count -gt 0) {
        Test-VerbBasic (Get-Verb $vals[0]) $vals[0]
        Test-Command (Join-Quoted $vals) 'bash' ($depth + 1)
    }
}

function Test-StartProcess($at, [int]$depth) {
    $file = $null; $argList = $null; $posN = 0
    for ($k = 0; $k -lt $at.Count; $k++) {
        $tk = $at[$k]; $v = $tk.V
        if (-not $tk.Q -and $v.Length -gt 1 -and $v.StartsWith('-')) {
            $nm = $v.Substring(1).ToLowerInvariant()
            $val = $null
            if ($k + 1 -lt $at.Count) { $val = $at[$k + 1].V }
            if ($nm.Length -ge 1 -and 'filepath'.StartsWith($nm)) { $file = $val; $k++; continue }
            if ($nm -eq 'args' -or ($nm.Length -ge 1 -and 'argumentlist'.StartsWith($nm))) { $argList = $val; $k++; continue }
            if ($nm.StartsWith('redirectstandard') -and -not 'redirectstandardinput'.StartsWith($nm)) {
                if ($null -ne $val) { Assert-PathAllowed $val 'Start-Process redirect' $false }
                $k++; continue
            }
            if (@('workingdirectory', 'verb', 'windowstyle', 'credential') | Where-Object { $_.StartsWith($nm) }) { $k++ }
            continue
        }
        if ($posN -eq 0 -and $null -eq $file) { $file = $v } elseif ($null -eq $argList) { $argList = $v }
        $posN++
    }
    if ($null -eq $file) { return }
    Test-VerbBasic (Get-Verb $file) $file
    $inner = Join-Quoted @($file)
    if ($null -ne $argList) { $inner = $inner + ' ' + ($argList -replace ',', ' ') }
    Test-Command $inner 'ps' ($depth + 1)
}

function Test-Find($at, [int]$depth) {
    $starts = New-Object System.Collections.Generic.List[string]
    $k = 0
    while ($k -lt $at.Count) {
        $v = $at[$k].V
        if ($v.StartsWith('-') -or $v -eq '(' -or $v -eq '!') { break }
        $starts.Add($v); $k++
    }
    $danger = $false
    for (; $k -lt $at.Count; $k++) {
        $v = $at[$k].V
        if (@('-delete', '-fprint', '-fprint0', '-fprintf', '-fls') -contains $v) { $danger = $true }
        if (@('-exec', '-execdir', '-ok', '-okdir') -contains $v) {
            $danger = $true
            $parts = New-Object System.Collections.Generic.List[string]
            for ($k++; $k -lt $at.Count; $k++) {
                $pv = $at[$k].V
                if ($pv -eq ';' -or $pv -eq '+') { break }
                $parts.Add($pv)
            }
            Test-Command (Join-Quoted $parts) 'bash' ($depth + 1)
        }
    }
    if ($danger) {
        if ($starts.Count -eq 0) { $starts.Add('.') }
        foreach ($s in $starts) { Assert-PathAllowed $s 'find -delete/-exec' $false }
    }
}

# ------------------------------------------------------------------- main ----
$raw = $null
try {
    $stdin = [Console]::OpenStandardInput()
    $ms = New-Object System.IO.MemoryStream
    $stdin.CopyTo($ms)
    $bytes = $ms.ToArray()
    $off = 0
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) { $off = 3 }
    $raw = (New-Object System.Text.UTF8Encoding $false).GetString($bytes, $off, $bytes.Length - $off)
    $raw = $raw.TrimStart([char]0xFEFF)
} catch {
    Block-Tool 'could not read hook stdin (fail closed)' ''
}
if ([string]::IsNullOrWhiteSpace($raw)) { Block-Tool 'empty hook stdin (fail closed)' '' }

$payload = $null
try { $payload = $raw | ConvertFrom-Json } catch { $payload = $null }
if ($null -eq $payload -or $payload -isnot [System.Management.Automation.PSCustomObject]) {
    $snip = $raw
    if ($snip.Length -gt 120) { $snip = $snip.Substring(0, 120) }
    Block-Tool 'invalid JSON on hook stdin (fail closed)' $snip
}

$tn = [string]$payload.tool_name
if ([string]::IsNullOrWhiteSpace($tn)) { Block-Tool 'payload has no tool_name (fail closed)' '' }
$script:ToolName = $tn
$toolInput = $payload.tool_input
$cwd = [string]$payload.cwd
if (-not [string]::IsNullOrWhiteSpace($cwd)) {
    $cr = Resolve-TargetPath $cwd $null
    if ($null -ne $cr) { $script:Base = $cr }
}

try {
    switch -Regex ($tn) {
        '^(Bash|PowerShell)$' {
            $command = ''
            if ($null -ne $toolInput) { $command = [string]$toolInput.command }
            if (-not [string]::IsNullOrWhiteSpace($command)) {
                $dialect = 'bash'
                if ($tn -eq 'PowerShell') { $dialect = 'ps' }
                Test-Command $command $dialect 0
            }
        }
        '^(Write|Edit|MultiEdit|NotebookEdit)$' {
            $fp = ''
            if ($null -ne $toolInput) {
                $fp = [string]$toolInput.file_path
                if ([string]::IsNullOrWhiteSpace($fp)) { $fp = [string]$toolInput.notebook_path }
            }
            if ([string]::IsNullOrWhiteSpace($fp)) { Block-Tool ($tn + ' without file_path / notebook_path (fail closed)') '' }
            if (-not (Test-PathAllowed $fp)) {
                Block-Tool ($tn + ' outside the repo root ' + $RepoRoot + ' is not allowed') $fp
            }
        }
    }
} catch {
    $where = ''
    if ($null -ne $_.InvocationInfo) { $where = ' (line ' + $_.InvocationInfo.ScriptLineNumber + ')' }
    Block-Tool ('hook internal error (fail closed): ' + $_.Exception.Message + $where) ''
}

exit 0
