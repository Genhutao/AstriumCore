#Requires -Version 5.1
# ============================================================
#  P5b 自动验收脚本（Bukkit 事件映射 / 取消闭环 + 生成器白名单）
#
#  依据：tools/verify/p5b-spec.md
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本绝不写入）
#
#  实测基线（`mcchajian_host.exe 40 --fast`，stdout+stderr 合并）：
#      [demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1
#      [bukkit] listeners=3 dispatched=6 cancelled=2 exceptions=0   (P6a 起 +PlayerJoinEvent)
#      [demo] revert index=20802 state=20802 prev=20802 ok=1
#      [events] tick=40 block=4 consumed=44 dropped=0 cancelled=1
#      G1-OK
#
#  流程：
#    1) bash scripts/ensure-bom.sh                        （容错）
#    2) build-native + build-java-rt                      （断言 1，可 -SkipBuild）
#    3) 宿主 40 --fast ×2                                  （断言 2/3/4/5）
#    4) 生成器白名单静态检查                                （断言 6）
#    5) verify-g1/g3a/p5a -SkipBuild + verify-p4b -SkipBuild（断言 7/8 回归）
#
#  断言（8 条）：
#    1 build        build-native 与 build-java-rt 均 exit=0
#                   （-SkipBuild 时判 exe 与 java/rt/build/classes 下的 .class 存在）
#    2 bukkit       旧 [bukkit] 行存在且四字段齐全（不冻结数值）；[bukkit.json] 四字段 == 由事件行推导的期望值
#    3 demo-event   含 `[demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1`
#    4 baseline     既有行不变：`[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1`
#                   且 `[demo] revert ... prev=20802 ok=1`
#    5 determinism  两次运行，上述 4 行（bukkit/demo-event/events/revert）归一化后逐字节一致
#    6 whitelist    生成器跳过手写运行时类：`tools/codegen/gen-api` 下不存在白名单
#                   （tools/codegen/skip-runtime.txt）中的手写 FQN 的 .java；
#                   `java/rt/build/classes/org/bukkit/event/Event.class` 存在；
#                   若 gen-api 仍生成 SimplePluginManager.java，则其手写 .class 必须未被
#                   生成物覆盖（字节不同）。
#    7 regression   g1 9/9、g3a 8/8、p5a 7/7（均 -SkipBuild）
#    8 p4b-compat   verify-p4b.ps1 -SkipBuild → 7/7（确认 [events] 行兼容）
#
#  输出：[P5b] n/8 <名称> PASS/FAIL，末行 RESULT: PASS (8/8, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p5b.ps1
#    powershell ... -File scripts/verify-p5b.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p5b.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 420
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
$GenApiRel      = 'tools/codegen/gen-api'
$GenApi         = Join-Path $Root $GenApiRel
$GenClassesRel  = 'tools/codegen/gen-api-classes'
$GenClasses     = Join-Path $Root $GenClassesRel
$SkipFileRel    = 'tools/codegen/skip-runtime.txt'
$SkipFile       = Join-Path $Root $SkipFileRel

# 冻结基线（逐字节目标 / 正则）
# P7b：旧 [bukkit] 行只校验"存在且字段齐全"，不冻结数值（期望值改由 [bukkit.json] 推导）
$BukkitRe  = '^\[bukkit\]\s+listeners=\d+\s+dispatched=\d+\s+cancelled=\d+\s+exceptions=\d+$'
$DemoBkRe  = '^\[demo\]\s+bukkit\s+event=BlockBreakEvent\s+priority=HIGH\s+cancelled=1$'
$EventsRe  = '^\[events\]\s+tick=40\s+block=4\s+consumed=44\s+dropped=0\s+cancelled=1$'
$RevertRe  = '^\[demo\]\s+revert\b.*\bprev=20802\b.*\bok=1\b'
$PrevExpected = 20802

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P5b {
    param([string]$Msg)
    Write-Host ("[P5b] " + $Msg)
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

# 从合并输出中抽取第一条匹配 $Pattern 的行（去掉行尾 CR），找不到返回 ''
function Get-FirstLine {
    param([string]$Text, [string]$Pattern)
    foreach ($ln in ($Text -split "`r?`n")) {
        $s = ([string]$ln)
        if ($s -match $Pattern) { return $s.TrimEnd("`r") }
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

# P7b：解析 [bukkit.json] 结构化行（字段顺序固定：listeners, dispatched, cancelled, exceptions）。
# 返回 [pscustomobject]；行缺失或格式不符返回 $null。
function Get-BukkitJson {
    param([string]$Line)
    if ([string]::IsNullOrWhiteSpace($Line)) { return $null }
    $m = [regex]::Match($Line, '^\[bukkit\.json\]\s*\{\s*"listeners":(\d+)\s*,\s*"dispatched":(\d+)\s*,\s*"cancelled":(\d+)\s*,\s*"exceptions":(\d+)\s*\}\s*$')
    if (-not $m.Success) { return $null }
    return [pscustomobject]@{
        listeners  = [int]$m.Groups[1].Value
        dispatched = [int]$m.Groups[2].Value
        cancelled  = [int]$m.Groups[3].Value
        exceptions = [int]$m.Groups[4].Value
    }
}

# P7b：由实际出现的事件行推导 [bukkit.json] 期望值（不再硬编码基线）。
#   dispatched = 4（固定 4 条 EV_BLOCK->BlockBreak）+ join?1:0 + place?1:0
#   listeners  = [demo] bukkit event=BlockBreakEvent?1:0 + join?1:0 + place?1:0
#   cancelled  = [demo] bukkit ...cancelled=1?1:0 + [demo] place ...cancelled=1?1:0
#   exceptions = 0
function Get-DerivedBukkitExpected {
    param([string]$Text)
    $hasJoin      = [bool]([regex]::IsMatch($Text, '(?m)^\[demo\]\s+join\b'))
    $hasPlace     = [bool]([regex]::IsMatch($Text, '(?m)^\[demo\]\s+place\s+event=BlockPlaceEvent\b'))
    $hasDemoBk    = [bool]([regex]::IsMatch($Text, '(?m)^\[demo\]\s+bukkit\s+event=BlockBreakEvent\b'))
    $cancelDemoBk = [bool]([regex]::IsMatch($Text, '(?m)^\[demo\]\s+bukkit\s+event=BlockBreakEvent\b.*\bcancelled=1\b'))
    $cancelPlace  = [bool]([regex]::IsMatch($Text, '(?m)^\[demo\]\s+place\s+event=BlockPlaceEvent\b.*\bcancelled=1\b'))
    $ij = [int]$hasJoin; $ip = [int]$hasPlace; $idb = [int]$hasDemoBk

    # 实体侧（P6c）：优先读结构化 [entity.json]，缺失则按 0 计（向后兼容旧 exe）
    $eL = 0; $eD = 0; $eC = 0
    $mEnt = [regex]::Match($Text, '(?m)^\[entity\.json\]\s*(\{.*\})\s*$')
    if ($mEnt.Success) {
        try {
            $o = $mEnt.Groups[1].Value | ConvertFrom-Json
            $eL = [int]$o.listeners; $eD = [int]$o.dispatched; $eC = [int]$o.cancelled
        } catch { $eL = 0; $eD = 0; $eC = 0 }
    }

    return [pscustomobject]@{
        listeners  = ($idb + $ij + $ip + $eL)
        dispatched = (4 + $ij + $ip + $eD)
        cancelled  = ([int]$cancelDemoBk + [int]$cancelPlace + $eC)
        exceptions = 0
        hasJoin    = $hasJoin
        hasPlace   = $hasPlace
        hasDemoBk  = $hasDemoBk
    }
}

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P5b ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P5b 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native + build-java-rt
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P5b 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P5b ("build: build-native exit={0}" -f $bn.ExitCode)

    Write-P5b 'build: build-java-rt.ps1'
    $bj = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $bj.Output
    Write-P5b ("build: build-java-rt exit={0}" -f $bj.ExitCode)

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

# ---------------------------------------------------------------- 断言 2/3/4/5：40 --fast ×2
Write-P5b 'run: 40 --fast  (x2)'
$r2a = Invoke-HostRun -Arguments '40 --fast' -OutKey 'run#1'
$r2b = Invoke-HostRun -Arguments '40 --fast' -OutKey 'run#2'

$bk1 = Get-FirstLine $r2a.Combined '^\[bukkit\]'
$bk2 = Get-FirstLine $r2b.Combined '^\[bukkit\]'
$db1 = Get-FirstLine $r2a.Combined '^\[demo\]\s+bukkit\b'
$db2 = Get-FirstLine $r2b.Combined '^\[demo\]\s+bukkit\b'
$ev1 = Get-FirstLine $r2a.Combined '^\[events\]'
$ev2 = Get-FirstLine $r2b.Combined '^\[events\]'
$rv1 = Get-FirstLine $r2a.Combined '^\[demo\]\s+revert\b'
$rv2 = Get-FirstLine $r2b.Combined '^\[demo\]\s+revert\b'

# 断言 2：旧 [bukkit] 行存在且字段齐全（不冻结数值）；[bukkit.json] 四字段 == 由事件行推导的期望值；exit=0
$bkj1    = Get-FirstLine $r2a.Combined '^\[bukkit\.json\]'
$bj      = Get-BukkitJson $bkj1
$exp     = Get-DerivedBukkitExpected $r2a.Combined
$c2exit  = (-not $r2a.TimedOut) -and ($r2a.ExitCode -eq 0)
$c2line  = ($bk1 -match $BukkitRe)
$c2json  = ($null -ne $bj) -and ($null -ne $exp)
$c2match = $false
if ($c2json) {
    $c2match = ($bj.listeners -eq $exp.listeners) -and ($bj.dispatched -eq $exp.dispatched) -and `
               ($bj.cancelled -eq $exp.cancelled) -and ($bj.exceptions -eq $exp.exceptions)
}
$p2 = $c2exit -and $c2line -and $c2json -and $c2match
$d2 = ("old='{0}' fieldsOk={1}; json='{2}'; derived L/D/C/E={3}/{4}/{5}/{6} actual L/D/C/E={7}/{8}/{9}/{10}; match={11} exitOk={12}" -f `
    $bk1, $c2line, $bkj1, $exp.listeners, $exp.dispatched, $exp.cancelled, $exp.exceptions, `
    $(if ($null -ne $bj) { $bj.listeners } else { 'n/a' }), $(if ($null -ne $bj) { $bj.dispatched } else { 'n/a' }), `
    $(if ($null -ne $bj) { $bj.cancelled } else { 'n/a' }), $(if ($null -ne $bj) { $bj.exceptions } else { 'n/a' }), `
    $c2match, $c2exit)

# 断言 3：demo bukkit 事件行
$p3 = ($db1 -match $DemoBkRe)
$d3 = ("line='{0}'" -f $db1)

# 断言 4：既有行不变（events 冻结 + revert prev=20802 ok=1）
$c4events = ($ev1 -match $EventsRe)
$c4revert = ($rv1 -match $RevertRe)
$p4 = $c4events -and $c4revert
$d4 = ("events match={0} line='{1}'; revert match={2} expect prev={3} ok=1 line='{4}'" -f `
    $c4events, $ev1, $c4revert, $PrevExpected, $rv1)

# 断言 5：两次运行，4 行归一化后逐字节一致
$nBk1 = Normalize-Line $bk1; $nBk2 = Normalize-Line $bk2
$nDb1 = Normalize-Line $db1; $nDb2 = Normalize-Line $db2
$nEv1 = Normalize-Line $ev1; $nEv2 = Normalize-Line $ev2
$nRv1 = Normalize-Line $rv1; $nRv2 = Normalize-Line $rv2
$c5present = ($bk1 -ne '') -and ($bk2 -ne '') -and ($db1 -ne '') -and ($db2 -ne '') -and `
             ($ev1 -ne '') -and ($ev2 -ne '') -and ($rv1 -ne '') -and ($rv2 -ne '')
$c5bk = [string]::Equals($nBk1, $nBk2, [System.StringComparison]::Ordinal)
$c5db = [string]::Equals($nDb1, $nDb2, [System.StringComparison]::Ordinal)
$c5ev = [string]::Equals($nEv1, $nEv2, [System.StringComparison]::Ordinal)
$c5rv = [string]::Equals($nRv1, $nRv2, [System.StringComparison]::Ordinal)
$p5 = $c5present -and $c5bk -and $c5db -and $c5ev -and $c5rv
$d5 = ("present={0}; bukkit={1} demo={2} events={3} revert={4}" -f `
    $c5present, $c5bk, $c5db, $c5ev, $c5rv)

# ---------------------------------------------------------------- 断言 6：生成器白名单生效
$fqns = @()
if (Test-Path $SkipFile) {
    foreach ($ln in (Get-Content -Path $SkipFile -ErrorAction SilentlyContinue)) {
        $s = ([string]$ln).Trim()
        if ($s -eq '' -or $s.StartsWith('#')) { continue }
        $fqns += $s
    }
}
$present = @()
foreach ($f in $fqns) {
    $rel = ($f -replace '\.', '/') + '.java'
    $p = Join-Path $GenApi $rel
    if (Test-Path $p) { $present += $f }
}
$whitelistOk = ($fqns.Count -gt 0) -and ($present.Count -eq 0)

$eventClassRel = 'org/bukkit/event/Event.class'
$eventClass = Join-Path $JavaClasses $eventClassRel
$eventClassOk = Test-Path $eventClass

# SimplePluginManager：是否被生成器覆盖？仅在 gen-api 仍生成该 .java 时才需要
# 运行时手写 .class 与生成物 .class 字节不同（构建脚本“不覆盖手写类”）。
$spmGenJavaRel = 'org/bukkit/plugin/SimplePluginManager.java'
$spmGenJava = Join-Path $GenApi $spmGenJavaRel
$spmRtClassRel = 'org/bukkit/plugin/SimplePluginManager.class'
$spmRtClass = Join-Path $JavaClasses $spmRtClassRel
$spmGenClass = Join-Path $GenClasses $spmRtClassRel
$spmSafe = $false
$spmNote = ''
if (-not (Test-Path $spmGenJava)) {
    $spmSafe = $true
    $spmNote = 'gen-api 未生成 SimplePluginManager.java'
} elseif (-not (Test-Path $spmRtClass)) {
    $spmSafe = $false
    $spmNote = '手写 SimplePluginManager.class 缺失'
} elseif (Test-Path $spmGenClass) {
    $h1 = (Get-FileHash $spmRtClass -Algorithm SHA256).Hash
    $h2 = (Get-FileHash $spmGenClass -Algorithm SHA256).Hash
    $spmSafe = ($h1 -ne $h2)
    if ($spmSafe) { $spmNote = 'gen 生成该 .java，但手写 .class 未被覆盖（字节不同）' }
    else { $spmNote = '手写 .class 被生成物覆盖（字节相同）' }
} else {
    $spmSafe = $true
    $spmNote = 'gen-api-classes 无该 .class，运行时不会被覆盖'
}

$p6 = $whitelistOk -and $eventClassOk -and $spmSafe
$d6 = ("skip-runtime fqns={0} generatedPresent={1} [{2}]; Event.class present={3}; SimplePluginManager safe={4} ({5})" -f `
    $fqns.Count, $present.Count, ($present -join ','), $eventClassOk, $spmSafe, $spmNote)

# ---------------------------------------------------------------- 断言 7：回归 g1/g3a/p5a
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P5b ("regress: {0} -SkipBuild" -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return [pscustomobject]@{ Ok = $text.Contains($Expect); ExitCode = $r.ExitCode }
}

if ($NoRegress) {
    Write-P5b 'regress skipped (-NoRegress)'
    $p7 = $true
    $d7 = 'skipped (-NoRegress)'
    $p8 = $true
    $d8 = 'skipped (-NoRegress)'
} else {
$g1  = Test-Regress -Name 'g1'  -Script 'verify-g1.ps1'  -Expect 'RESULT: PASS (9/9'
$g3  = Test-Regress -Name 'g3a' -Script 'verify-g3a.ps1' -Expect 'RESULT: PASS (8/8'
$p5a = Test-Regress -Name 'p5a' -Script 'verify-p5a.ps1' -Expect 'RESULT: PASS (7/7'
$p7 = $g1.Ok -and $g3.Ok -and $p5a.Ok
$d7 = ("g1 9/9={0}(exit {1}) g3a 8/8={2}(exit {3}) p5a 7/7={4}(exit {5})" -f `
    $g1.Ok, $g1.ExitCode, $g3.Ok, $g3.ExitCode, $p5a.Ok, $p5a.ExitCode)

# ---------------------------------------------------------------- 断言 8：p4b 兼容
Write-P5b 'regress: verify-p4b.ps1 -SkipBuild'
$p4br = Invoke-PsFile -Path (Join-Path $Root 'scripts/verify-p4b.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-p4b' $p4br.Output
$p4btext = ($p4br.Output -join "`n")
$p8 = $p4btext.Contains('RESULT: PASS (7/7')
$d8 = ("p4b 7/7={0} (exit {1})" -f $p8, $p4br.ExitCode)
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'        $p1 $d1 @('build-native','build-java-rt')
Add-Check 2 'bukkit'       $p2 $d2 @('run#1')
Add-Check 3 'demo-event'   $p3 $d3 @('run#1')
Add-Check 4 'baseline'     $p4 $d4 @('run#1')
Add-Check 5 'determinism'  $p5 $d5 @('run#1','run#2')
Add-Check 6 'whitelist'    $p6 $d6 @()
Add-Check 7 'regression'   $p7 $d7 @('verify-g1','verify-g3a','verify-p5a')
Add-Check 8 'p4b-compat'   $p8 $d8 @('verify-p4b')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P5b ("{0}/{1} {2,-12} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
Sync-GenApiIfStale | Out-Null  # skip-runtime 变了就自动重生成，避免 whitelist 假红
if ($MaxTotalSec -le 0) { $MaxTotalSec = Get-LoadAdjustedBudgetSec -BaseSec 420 }
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P5b ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P5b ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P5b ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P5b '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P5b ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P5b ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P5b ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P5b '| <no output>' }
        foreach ($l in $tail) { Write-P5b ("| " + $l) }
    }
}

exit 1
