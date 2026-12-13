#Requires -Version 5.1
# ============================================================
#  P5a 自动验收脚本（事件双向闭环 / 回写不震荡）
#
#  依据：tools/verify/p5a-spec.md
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本绝不写入）
#
#  实测基线（`mcchajian_host.exe 40 --fast`）：
#      [demo] revert index=20802 state=20802 prev=20802 ok=1
#      [events] tick=40 block=4 consumed=44 dropped=0 cancelled=1
#
#  流程：
#    1) bash scripts/ensure-bom.sh                       （容错）
#    2) build-native + build-java-rt                     （断言 1，可 -SkipBuild）
#    3) 宿主 40 --fast ×2                                 （断言 2/3/4/5/7）
#    4) verify-g1/g3a/p3a/p3b/p3c/p4a/p4b -SkipBuild      （断言 6 回归）
#
#  断言（7 条）：
#    1 build         build-native 与 build-java-rt 均 exit=0
#                    （-SkipBuild 时判 exe 与 java/rt/build/classes 下的 .class 存在）
#    2 events        `40 --fast` 含 `[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1`
#    3 revert        含 `[demo] revert ... prev=20802 ... ok=1`（前值来自事件，非硬编码 0/1）
#    4 consistency   事件行自洽：cancelled=1 且 block=4，且 revert 的 prev=20802 与之相符
#    5 determinism   两次运行，`[events]` 与 `[demo] revert` 两行逐字节一致
#                    （忽略 base=/ns_per_op 抖动；仅比较这两条目标行）
#    6 regression    g1 9/9、g3a 8/8、p3a 7/7、p3b 8/8、p3c 7/7、p4a 9/9、p4b 7/7（均 -SkipBuild）
#    7 no-drop       事件行不含 `dropped=[1-9]`（dropped 必须为 0）
#
#  输出：[P5a] n/7 <名称> PASS/FAIL，末行 RESULT: PASS (7/7, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p5a.ps1
#    powershell ... -File scripts/verify-p5a.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p5a.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [int]$TimeoutSec = 300,
    [double]$MaxTotalSec = 0.0,  # 0 = 按系统 CPU 负载自适应（Get-LoadAdjustedBudgetSec）
    [switch]$NoRegress
)

$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'

$Root = Split-Path -Parent $PSScriptRoot

# ---- 构建就绪检查（并发构建期间等待宿主/DLL 可读；仅前置等待，不改变任何断言）----
. (Join-Path $PSScriptRoot 'build-lib.ps1')
$null = Wait-BuildArtifactsReady -Root $Root -Tag ([System.IO.Path]::GetFileNameWithoutExtension($PSCommandPath)) `
    -RelPaths @('build/native/msvc-x64-debug/mcchajian_host.exe', 'build/native/msvc-x64-debug/mcchajian_bridge.dll') -TimeoutSec 60
Set-Location $Root

$script:TotalSw = [System.Diagnostics.Stopwatch]::StartNew()

$ExeRel         = 'build/native/msvc-x64-debug/mcchajian_host.exe'
$Exe            = Join-Path $Root $ExeRel
$JavaClassesRel = 'java/rt/build/classes'
$JavaClasses    = Join-Path $Root $JavaClassesRel

# 事件基线（逐字节目标）
$EventsExpected = '[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1'
$PrevExpected   = 20802

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P5a {
    param([string]$Msg)
    Write-Host ("[P5a] " + $Msg)
}

function Set-CmdOut {
    param([string]$Key, [string[]]$Lines)
    $script:CmdOut[$Key] = @($Lines | Where-Object { $null -ne $_ } | ForEach-Object { [string]$_ })
}

# 调用一个 .ps1 子脚本，捕获退出码与合并输出（stdout+stderr）
function Invoke-PsFile {
    param([string]$Path, [string[]]$ArgList = @())
    $psArgs = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $Path) + $ArgList
    $out = & powershell.exe @psArgs 2>&1 | ForEach-Object { [string]$_ }
    return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = @($out) }
}

# 运行宿主进程：异步读取 stdout/stderr，避免管道死锁；超时强杀
function Invoke-HostProcess {
    param([string]$ExePath, [string]$Arguments, [int]$TimeoutSec)

    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $ExePath
    $psi.Arguments = $Arguments
    $psi.WorkingDirectory = $Root
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    try { $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8 } catch {}
    try { $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8 } catch {}

    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $null = $proc.Start()
    } catch {
        $sw.Stop()
        return [pscustomobject]@{
            Started = $false; TimedOut = $false; ExitCode = -1
            StdOut = ''; StdErr = ("failed to start process: " + $_.Exception.Message)
            Elapsed = $sw.Elapsed.TotalSeconds
        }
    }

    $outTask = $proc.StandardOutput.ReadToEndAsync()
    $errTask = $proc.StandardError.ReadToEndAsync()
    $finished = $proc.WaitForExit($TimeoutSec * 1000)

    if (-not $finished) {
        try { $proc.Kill() } catch {}
        try { $null = $proc.WaitForExit(3000) } catch {}
        $sw.Stop()
        $stdout = ''
        $stderr = ''
        try { $stdout = $outTask.Result } catch {}
        try { $stderr = $errTask.Result } catch {}
        return [pscustomobject]@{
            Started = $true; TimedOut = $true; ExitCode = -1
            StdOut = $stdout; StdErr = $stderr; Elapsed = $sw.Elapsed.TotalSeconds
        }
    }

    $proc.WaitForExit()  # 确保异步输出回调完成
    $sw.Stop()
    return [pscustomobject]@{
        Started = $true; TimedOut = $false; ExitCode = $proc.ExitCode
        StdOut = $outTask.Result; StdErr = $errTask.Result
        Elapsed = $sw.Elapsed.TotalSeconds
    }
}

function Invoke-HostRun {
    param([string]$Arguments, [string]$OutKey)
    if (-not (Test-Path $Exe)) {
        $r = [pscustomobject]@{
            Started = $false; TimedOut = $false; ExitCode = -1
            StdOut = ''; StdErr = ("host exe NOT FOUND -> " + $ExeRel)
            Elapsed = 0.0
        }
    } else {
        $r = Invoke-HostProcess -ExePath $Exe -Arguments $Arguments -TimeoutSec $TimeoutSec
    }
    $combined = ([string]$r.StdOut) + "`n" + ([string]$r.StdErr)
    Set-CmdOut $OutKey (@($combined -split "`r?`n"))
    return [pscustomobject]@{
        Combined = $combined; ExitCode = $r.ExitCode; TimedOut = $r.TimedOut
        Started = $r.Started
    }
}

# 从合并输出中抽取第一条 [events] 行（去掉行尾 CR），找不到返回 ''
function Get-EventsLine {
    param([string]$Text)
    foreach ($ln in ($Text -split "`r?`n")) {
        $s = ([string]$ln)
        if ($s -match '^\[events\]') {
            return $s.TrimEnd("`r")
        }
    }
    return ''
}

# 从合并输出中抽取第一条 [demo] revert 行（去掉行尾 CR），找不到返回 ''
function Get-RevertLine {
    param([string]$Text)
    foreach ($ln in ($Text -split "`r?`n")) {
        $s = ([string]$ln)
        if ($s -match '^\[demo\]\s+revert\b') {
            return $s.TrimEnd("`r")
        }
    }
    return ''
}

# 去掉 base=/ns_per_op 抖动后用于逐字节比较（保持其余内容不变）
function Normalize-Line {
    param([string]$Line)
    $s = [string]$Line
    $s = [regex]::Replace($s, 'base=\S+', 'base=<x>')
    $s = [regex]::Replace($s, 'ns_per_op=\S+', 'ns_per_op=<x>')
    return $s
}

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P5a ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P5a 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native + build-java-rt
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P5a 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P5a ("build: build-native exit={0}" -f $bn.ExitCode)

    Write-P5a 'build: build-java-rt.ps1'
    $bj = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $bj.Output
    Write-P5a ("build: build-java-rt exit={0}" -f $bj.ExitCode)

    $p1 = ($bn.ExitCode -eq 0) -and ($bj.ExitCode -eq 0)
    $d1 = ("build-native exit={0}; build-java-rt exit={1}" -f $bn.ExitCode, $bj.ExitCode)
} else {
    $hasExe = Test-Path $Exe
    $hasClasses = $false
    if (Test-Path $JavaClasses) {
        $cls = @(Get-ChildItem -Path $JavaClasses -Recurse -Filter '*.class' -File -ErrorAction SilentlyContinue)
        $hasClasses = ($cls.Count -gt 0)
    }
    $p1 = $hasExe -and $hasClasses
    $d1 = ("skipped(-SkipBuild); exe {0} present={1}; {2} classes present={3}" -f `
        $ExeRel, $hasExe, $JavaClassesRel, $hasClasses)
}

# ---------------------------------------------------------------- 断言 2/3/4/5/7：40 --fast ×2
Write-P5a 'run: 40 --fast  (x2)'
$r2a = Invoke-HostRun -Arguments '40 --fast' -OutKey 'run#1'
$r2b = Invoke-HostRun -Arguments '40 --fast' -OutKey 'run#2'
$ev1  = Get-EventsLine $r2a.Combined
$ev2  = Get-EventsLine $r2b.Combined
$rev1 = Get-RevertLine $r2a.Combined
$rev2 = Get-RevertLine $r2b.Combined

# 断言 2：events 行逐字段匹配冻结基线，且进程 exit=0
$c2exit = (-not $r2a.TimedOut) -and ($r2a.ExitCode -eq 0)
$c2line = ($ev1 -match '^\[events\]\s+tick=40\s+block=4\s+consumed=44\s+dropped=0\s+cancelled=1$')
$p2 = $c2exit -and $c2line
$d2 = ("line='{0}' expect='{1}' match={2} exitOk={3}" -f $ev1, $EventsExpected, $c2line, $c2exit)

# 断言 3：revert 行含 prev=20802 且 ok=1（前值来自事件，非硬编码 0/1）
$p3 = ($rev1 -ne '') -and ($rev1 -match '^\[demo\]\s+revert\b.*\bprev=20802\b.*\bok=1\b')
$d3 = ("line='{0}' expect prev={1} ok=1" -f $rev1, $PrevExpected)

# 断言 4：事件行自洽——cancelled=1 且 block=4，且 revert 的 prev 与之相符
$evBlock = -1
if ($ev1 -match 'block=(\d+)') { $evBlock = [int]$Matches[1] }
$evCancelled = -1
if ($ev1 -match 'cancelled=(\d+)') { $evCancelled = [int]$Matches[1] }
$revPrev = -999
if ($rev1 -match 'prev=(-?\d+)') { $revPrev = [int]$Matches[1] }
$p4 = ($evBlock -eq 4) -and ($evCancelled -eq 1) -and ($revPrev -eq $PrevExpected) -and ($rev1 -ne '')
$d4 = ("events block={0} cancelled={1}; revert prev={2} (expect 4 / 1 / {3})" -f `
    $evBlock, $evCancelled, $revPrev, $PrevExpected)

# 断言 5：两次运行，events 与 revert 两行逐字节一致（忽略 base=/ns_per_op 抖动）
$nEv1  = Normalize-Line $ev1
$nEv2  = Normalize-Line $ev2
$nRev1 = Normalize-Line $rev1
$nRev2 = Normalize-Line $rev2
$c5present = ($ev1 -ne '') -and ($ev2 -ne '') -and ($rev1 -ne '') -and ($rev2 -ne '')
$c5ev  = $c5present -and [string]::Equals($nEv1, $nEv2, [System.StringComparison]::Ordinal)
$c5rev = $c5present -and [string]::Equals($nRev1, $nRev2, [System.StringComparison]::Ordinal)
$p5 = $c5ev -and $c5rev
$d5 = ("events identical={0} ('{1}' vs '{2}'); revert identical={3} ('{4}' vs '{5}')" -f `
    $c5ev, $ev1, $ev2, $c5rev, $rev1, $rev2)

# 断言 7：事件行不含 dropped=[1-9]
$p7 = ($ev1 -ne '') -and (-not ($ev1 -match 'dropped=[1-9]'))
$d7 = ("line='{0}' hasNonZeroDropped={1}" -f $ev1, ($ev1 -match 'dropped=[1-9]'))

# ---------------------------------------------------------------- 断言 6：回归 g1/g3a/p3a/p3b/p3c/p4a/p4b
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P5a ("regress: {0} -SkipBuild" -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return $text.Contains($Expect)
}

if ($NoRegress) {
    Write-P5a 'regress skipped (-NoRegress)'
    $p6 = $true
    $d6 = 'skipped (-NoRegress)'
} else {
$g1ok  = Test-Regress -Name 'g1'  -Script 'verify-g1.ps1'  -Expect 'RESULT: PASS (9/9'
$g3ok  = Test-Regress -Name 'g3a' -Script 'verify-g3a.ps1' -Expect 'RESULT: PASS (8/8'
$p3aok = Test-Regress -Name 'p3a' -Script 'verify-p3a.ps1' -Expect 'RESULT: PASS (7/7'
$p3bok = Test-Regress -Name 'p3b' -Script 'verify-p3b.ps1' -Expect 'RESULT: PASS (8/8'
$p3cok = Test-Regress -Name 'p3c' -Script 'verify-p3c.ps1' -Expect 'RESULT: PASS (7/7'
$p4aok = Test-Regress -Name 'p4a' -Script 'verify-p4a.ps1' -Expect 'RESULT: PASS (9/9'
$p4bok = Test-Regress -Name 'p4b' -Script 'verify-p4b.ps1' -Expect 'RESULT: PASS (7/7'
$p6 = $g1ok -and $g3ok -and $p3aok -and $p3bok -and $p3cok -and $p4aok -and $p4bok
$d6 = ("g1 9/9={0} g3a 8/8={1} p3a 7/7={2} p3b 8/8={3} p3c 7/7={4} p4a 9/9={5} p4b 7/7={6}" -f `
    $g1ok, $g3ok, $p3aok, $p3bok, $p3cok, $p4aok, $p4bok)
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'       $p1 $d1 @('build-native','build-java-rt')
Add-Check 2 'events'      $p2 $d2 @('run#1')
Add-Check 3 'revert'      $p3 $d3 @('run#1')
Add-Check 4 'consistency' $p4 $d4 @('run#1')
Add-Check 5 'determinism' $p5 $d5 @('run#1','run#2')
Add-Check 6 'regression'  $p6 $d6 @('verify-g1','verify-g3a','verify-p3a','verify-p3b','verify-p3c','verify-p4a','verify-p4b')
Add-Check 7 'no-drop'     $p7 $d7 @('run#1')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P5a ("{0}/{1} {2,-12} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
if ($MaxTotalSec -le 0) { $MaxTotalSec = Get-LoadAdjustedBudgetSec -BaseSec 300 }
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P5a ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P5a ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P5a ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P5a '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P5a ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P5a ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P5a ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P5a '| <no output>' }
        foreach ($l in $tail) { Write-P5a ("| " + $l) }
    }
}

exit 1
