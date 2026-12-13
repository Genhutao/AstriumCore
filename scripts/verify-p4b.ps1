#Requires -Version 5.1
# ============================================================
#  P4b 自动验收脚本（事件桥 EventRing + 方块实体 blockentities）
#
#  依据：tools/verify/p4b-spec.md
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本绝不写入）
#
#  实测基线：
#      [events] tick=40 block=4 consumed=44 dropped=0
#      [be]     total=0 with_items=0 with_text=0        （允许 total=0）
#
#  流程：
#    1) bash scripts/ensure-bom.sh                       （容错）
#    2) build-native + build-java-rt                     （断言 1，可 -SkipBuild）
#    3) 宿主 40 --fast ×2 → [events] 行                   （断言 2 存在 + 断言 3 逐字节确定性）
#    4) 宿主 --store-load <fixture> --store-area 4 --blockentities （断言 4，含 [be] total=）
#    5) verify-g1.ps1  -SkipBuild                        （断言 5）
#    6) verify-g3a.ps1 -SkipBuild                        （断言 6）
#    7) verify-p3a/p3b/p3c/p4a -SkipBuild                （断言 7 回归）
#
#  断言（7 条）：
#    1 build      build-native 与 build-java-rt 均 exit=0（-SkipBuild 判 exe 与 java/rt/build/classes 存在）
#    2 events     `mcchajian_host.exe 40 --fast` 含 `[events] tick=40 block=4 consumed=44 dropped=0`，exit=0
#    3 determinism 同一命令两次，`[events]` 行逐字节一致
#    4 blockentities `--store-load <fixture> --store-area 4 --blockentities` 含 `[be] total=`（0 也可），exit=0
#    5 regress-g1  verify-g1.ps1  -SkipBuild → RESULT: PASS (9/9
#    6 regress-g3a verify-g3a.ps1 -SkipBuild → RESULT: PASS (8/8
#    7 regression  p3a 7/7、p3b 8/8、p3c 7/7、p4a 9/9（均 -SkipBuild）
#
#  输出：[P4b] n/7 <名称> PASS/FAIL，末行 RESULT: PASS (7/7, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p4b.ps1
#    powershell ... -File scripts/verify-p4b.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p4b.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [int]$TimeoutSec = 300,
    [double]$MaxTotalSec = 300.0,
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

$ExeRel        = 'build/native/msvc-x64-debug/mcchajian_host.exe'
$Exe           = Join-Path $Root $ExeRel
$JavaClassesRel = 'java/rt/build/classes'
$JavaClasses   = Join-Path $Root $JavaClassesRel
$FixtureRel    = 'fixtures/world-20261209/region'
$FixtureRegion = Join-Path $Root $FixtureRel

# 事件基线
# 允许 events-v2 追加的 cancelled=<c> 后缀（P5a 起）
$EventsExpected = '[events] tick=40 block=4 consumed=44 dropped=0'

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P4b {
    param([string]$Msg)
    Write-Host ("[P4b] " + $Msg)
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

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P4b ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P4b 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native + build-java-rt
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P4b 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P4b ("build: build-native exit={0}" -f $bn.ExitCode)

    Write-P4b 'build: build-java-rt.ps1'
    $bj = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $bj.Output
    Write-P4b ("build: build-java-rt exit={0}" -f $bj.ExitCode)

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

# ---------------------------------------------------------------- 断言 2 / 3：40 --fast ×2
Write-P4b 'run: 40 --fast  (x2)'
$r2a = Invoke-HostRun -Arguments '40 --fast' -OutKey 'events#1'
$r2b = Invoke-HostRun -Arguments '40 --fast' -OutKey 'events#2'
$ev1 = Get-EventsLine $r2a.Combined
$ev2 = Get-EventsLine $r2b.Combined

$c2exit  = (-not $r2a.TimedOut) -and ($r2a.ExitCode -eq 0)
$c2line  = ($ev1 -match '^\[events\]\s+tick=40\s+block=4\s+consumed=44\s+dropped=0(\s+cancelled=\d+)?$')
$p2 = $c2exit -and $c2line
$d2 = ("line='{0}' expect='{1}' match={2} exitOk={3}" -f $ev1, $EventsExpected, $c2line, $c2exit)

$c3both = ($ev1 -ne '') -and ($ev2 -ne '')
$c3same = $c3both -and [string]::Equals([string]$ev1, [string]$ev2, [System.StringComparison]::Ordinal)
$p3 = $c3same
$d3 = ("events#1='{0}' events#2='{1}' identical={2}" -f $ev1, $ev2, $c3same)

# ---------------------------------------------------------------- 断言 4：--blockentities
Write-P4b ("run: --store-load {0} --store-area 4 --blockentities" -f $FixtureRel)
$r4 = Invoke-HostRun -Arguments ('--store-load "{0}" --store-area 4 --blockentities' -f $FixtureRegion) -OutKey 'blockentities'
$c4exit = (-not $r4.TimedOut) -and ($r4.ExitCode -eq 0)
$c4be   = $r4.Combined -match '\[be\]\s+total='
$p4 = $c4exit -and $c4be
$d4 = ("[be] total= present={0} exitOk={1}" -f $c4be, $c4exit)

# ---------------------------------------------------------------- 断言 5 / 6：g1 / g3a 回归
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P4b ("regress: {0} -SkipBuild" -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return $text.Contains($Expect)
}

if ($NoRegress) {
    Write-P4b 'regress skipped (-NoRegress)'
    $p5 = $true; $d5 = 'skipped (-NoRegress)'
    $p6 = $true; $d6 = 'skipped (-NoRegress)'
    $p7 = $true; $d7 = 'skipped (-NoRegress)'
} else {
$g1ok = Test-Regress -Name 'g1'  -Script 'verify-g1.ps1'  -Expect 'RESULT: PASS (9/9'
$g3ok = Test-Regress -Name 'g3a' -Script 'verify-g3a.ps1' -Expect 'RESULT: PASS (8/8'
$p5 = $g1ok
$d5 = ("verify-g1 -SkipBuild contains 'RESULT: PASS (9/9' = {0}" -f $g1ok)
$p6 = $g3ok
$d6 = ("verify-g3a -SkipBuild contains 'RESULT: PASS (8/8' = {0}" -f $g3ok)

# ---------------------------------------------------------------- 断言 7：p3a/p3b/p3c/p4a 回归
$p3aok = Test-Regress -Name 'p3a' -Script 'verify-p3a.ps1' -Expect 'RESULT: PASS (7/7'
$p3bok = Test-Regress -Name 'p3b' -Script 'verify-p3b.ps1' -Expect 'RESULT: PASS (8/8'
$p3cok = Test-Regress -Name 'p3c' -Script 'verify-p3c.ps1' -Expect 'RESULT: PASS (7/7'
$p4aok = Test-Regress -Name 'p4a' -Script 'verify-p4a.ps1' -Expect 'RESULT: PASS (9/9'
$p7 = $p3aok -and $p3bok -and $p3cok -and $p4aok
$d7 = ("p3a 7/7={0} p3b 8/8={1} p3c 7/7={2} p4a 9/9={3}" -f `
    $p3aok, $p3bok, $p3cok, $p4aok)
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'         $p1 $d1 @('build-native','build-java-rt')
Add-Check 2 'events'        $p2 $d2 @('events#1')
Add-Check 3 'determinism'   $p3 $d3 @('events#1','events#2')
Add-Check 4 'blockentities' $p4 $d4 @('blockentities')
Add-Check 5 'regress-g1'    $p5 $d5 @('verify-g1')
Add-Check 6 'regress-g3a'   $p6 $d6 @('verify-g3a')
Add-Check 7 'regression'    $p7 $d7 @('verify-p3a','verify-p3b','verify-p3c','verify-p4a')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P4b ("{0}/{1} {2,-14} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P4b ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P4b ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P4b ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P4b '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P4b ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P4b ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P4b ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P4b '| <no output>' }
        foreach ($l in $tail) { Write-P4b ("| " + $l) }
    }
}

exit 1
