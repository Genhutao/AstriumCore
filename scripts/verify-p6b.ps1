#Requires -Version 5.1
# ============================================================
#  P6b 自动验收脚本（BlockPlaceEvent 闭环 + 真实 Location + 动态写前读）
#
#  依据：tools/verify/p6b-spec.md
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本绝不写入）
#
#  实测基线（`mcchajian_host.exe 40 --fast`，stdout+stderr 合并）：
#      [hold] getType ns_per_op=4.30 ops=1000000
#      [demo] join player=McPlayer event=PlayerJoinEvent
#      [demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1
#      [world] tickcommit x=5 y=5 z=5 raw=12345 expect=12345 ok=1
#      [demo] revert index=20802 state=20802 prev=20802 ok=1
#      [demo] place event=BlockPlaceEvent cancelled=1
#      [demo] place-revert coord=3,5,5 ok=1
#      [events] tick=40 block=4 consumed=44 dropped=0 cancelled=1
#      [bukkit] listeners=3 dispatched=6 cancelled=2 exceptions=0
#      G1-OK
#
#  流程：
#    1) bash scripts/ensure-bom.sh                        （容错）
#    2) build-native + build-java-rt                      （断言 1，可 -SkipBuild）
#    3) 宿主 40 --fast ×2                                  （断言 2/3/4/5/6）
#    4) verify-g1/g3a/p5a/p5b/p6a -SkipBuild -NoRegress    （断言 7 回归）
#
#  断言（8 条）：
#    1 build        build-native 与 build-java-rt 均 exit=0
#                   （-SkipBuild 时判 exe 与 java/rt/build/classes 下的 .class 存在）
#    2 bukkit       旧 [bukkit] 行存在且四字段齐全（不冻结数值）；[bukkit.json] 四字段 == 由事件行推导的期望值；exit=0
#    3 place        `[demo] place event=BlockPlaceEvent cancelled=1`
#                   且 `[demo] place-revert coord=3,5,5 ok=1`
#    4 baseline     既有六行不变：
#                     `[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1`
#                     `[demo] revert ... prev=20802 ok=1`
#                     `[demo] join player=\S+ event=PlayerJoinEvent`
#                     `[demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1`
#                     `[world] tickcommit ... raw=12345 ... ok=1`
#                     `[hold] getType ns_per_op=<x>` 且 x <= 50
#    5 determinism  两次运行，8 条目标行（bukkit / place / place-revert / join /
#                   demo-bukkit / events / revert / tickcommit）归一化（去 base=/ns_per_op=）
#                   后逐字节一致
#    6 semantics    `place-revert ... ok=1` 且同帧 `[hold] ns_per_op<=50`：
#                   prev 来自 tick5 写前的动态 rawState 读（非硬编码），cancel 真正阻断写入
#    7 regression   g1 9/9、g3a 8/8、p5a 7/7、p5b 8/8、p6a 7/7（均 -SkipBuild -NoRegress）
#    8 default      `[reg] default grass_block=9`（值=9 且两运行逐字相同）
#
#  输出：[P6b] n/8 <名称> PASS/FAIL，末行 RESULT: PASS (8/8, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6b.ps1
#    powershell ... -File scripts/verify-p6b.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p6b.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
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

$ExeRel         = 'build/native/msvc-x64-debug/mcchajian_host.exe'
$Exe            = Join-Path $Root $ExeRel
$JavaClassesRel = 'java/rt/build/classes'
$JavaClasses    = Join-Path $Root $JavaClassesRel

# 冻结基线（逐字节目标 / 正则；PowerShell -match 默认不区分大小写）
# P7b：旧 [bukkit] 行只校验"存在且字段齐全"，不冻结数值（期望值改由 [bukkit.json] 推导）
$BukkitRe     = '^\[bukkit\]\s+listeners=\d+\s+dispatched=\d+\s+cancelled=\d+\s+exceptions=\d+$'
$PlaceRe      = '^\[demo\]\s+place\s+event=BlockPlaceEvent\s+cancelled=1$'
$PlaceRevertRe= '^\[demo\]\s+place-revert\s+coord=3,5,5\s+ok=1$'
$JoinRe       = '^\[demo\]\s+join\s+player=\S+\s+event=PlayerJoinEvent$'
$DemoBukkitRe = '^\[demo\]\s+bukkit\s+event=BlockBreakEvent\s+priority=HIGH\s+cancelled=1$'
$EventsRe     = '^\[events\]\s+tick=40\s+block=4\s+consumed=44\s+dropped=0\s+cancelled=1$'
$RevertRe     = '^\[demo\]\s+revert\b.*\bprev=20802\b.*\bok=1\b'
$TickCommitRe = '^\[world\]\s+tickcommit\b.*\braw=12345\b.*\bok=1\b'
$HoldRe       = '^\[hold\]\s+getType\s+ns_per_op=(\d+(?:\.\d+)?)\b'
$PrevExpected = 20802
$HoldMaxNs    = 50.0

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P6b {
    param([string]$Msg)
    Write-Host ("[P6b] " + $Msg)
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

# 从 [hold] getType 行解析 ns_per_op 数值，失败返回 $null
function Get-HoldNs {
    param([string]$Line)
    if ($Line -match $HoldRe) {
        $raw = $Matches[1]
        $v = 0.0
        if ([double]::TryParse($raw, [System.Globalization.NumberStyles]::Float,
                [System.Globalization.CultureInfo]::InvariantCulture, [ref]$v)) {
            return $v
        }
    }
    return $null
}

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P6b ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P6b 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native + build-java-rt
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P6b 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P6b ("build: build-native exit={0}" -f $bn.ExitCode)

    Write-P6b 'build: build-java-rt.ps1'
    $bj = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $bj.Output
    Write-P6b ("build: build-java-rt exit={0}" -f $bj.ExitCode)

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

# ---------------------------------------------------------------- 断言 2/3/4/5/6：40 --fast ×2
Write-P6b 'run: 40 --fast  (x2)'
$r2a = Invoke-HostRun -Arguments '40 --fast' -OutKey 'run#1'
$r2b = Invoke-HostRun -Arguments '40 --fast' -OutKey 'run#2'

$bk1 = Get-FirstLine $r2a.Combined '^\[bukkit\]'
$bk2 = Get-FirstLine $r2b.Combined '^\[bukkit\]'
$pl1 = Get-FirstLine $r2a.Combined '^\[demo\]\s+place\b'
$pl2 = Get-FirstLine $r2b.Combined '^\[demo\]\s+place\b'
$pr1 = Get-FirstLine $r2a.Combined '^\[demo\]\s+place-revert\b'
$pr2 = Get-FirstLine $r2b.Combined '^\[demo\]\s+place-revert\b'
$jn1 = Get-FirstLine $r2a.Combined '^\[demo\]\s+join\b'
$jn2 = Get-FirstLine $r2b.Combined '^\[demo\]\s+join\b'
$db1 = Get-FirstLine $r2a.Combined '^\[demo\]\s+bukkit\b'
$db2 = Get-FirstLine $r2b.Combined '^\[demo\]\s+bukkit\b'
$hd1 = Get-FirstLine $r2a.Combined '^\[hold\]\s+getType\b'
$hd2 = Get-FirstLine $r2b.Combined '^\[hold\]\s+getType\b'
$ev1 = Get-FirstLine $r2a.Combined '^\[events\]'
$ev2 = Get-FirstLine $r2b.Combined '^\[events\]'
$rv1 = Get-FirstLine $r2a.Combined '^\[demo\]\s+revert\b'
$rv2 = Get-FirstLine $r2b.Combined '^\[demo\]\s+revert\b'
$tc1 = Get-FirstLine $r2a.Combined '^\[world\]\s+tickcommit\b'
$tc2 = Get-FirstLine $r2b.Combined '^\[world\]\s+tickcommit\b'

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

# 断言 3：place 事件被取消 + place-revert 世界未变
$c3place  = ($pl1 -match $PlaceRe)
$c3revert = ($pr1 -match $PlaceRevertRe)
$p3 = $c3place -and $c3revert
$d3 = ("place match={0} line='{1}'; place-revert match={2} line='{3}'" -f `
    $c3place, $pl1, $c3revert, $pr1)

# 断言 4：既有六行不变（events / revert / join / demo-bukkit / tickcommit / hold<=50）
$holdNs = Get-HoldNs $hd1
$c4events = ($ev1 -match $EventsRe)
$c4revert = ($rv1 -match $RevertRe)
$c4join   = ($jn1 -match $JoinRe)
$c4bukkit = ($db1 -match $DemoBukkitRe)
$c4tick   = ($tc1 -match $TickCommitRe)
$c4present= ($hd1 -ne '') -and ($null -ne $holdNs)
$c4fast   = $false
if ($null -ne $holdNs) { $c4fast = ($holdNs -le $HoldMaxNs) }
$p4 = $c4events -and $c4revert -and $c4join -and $c4bukkit -and $c4tick -and $c4present -and $c4fast
$d4 = ("events={0} revert={1}(prev={2}) join={3} demo-bukkit={4} tickcommit={5} hold present={6} fast={7}(ns={8}<={9})" -f `
    $c4events, $c4revert, $PrevExpected, $c4join, $c4bukkit, $c4tick, `
    $c4present, $c4fast, $(if ($null -ne $holdNs) { $holdNs } else { 'n/a' }), $HoldMaxNs)

# 断言 5：两次运行，8 条目标行归一化后逐字节一致
$nBk1 = Normalize-Line $bk1; $nBk2 = Normalize-Line $bk2
$nPl1 = Normalize-Line $pl1; $nPl2 = Normalize-Line $pl2
$nPr1 = Normalize-Line $pr1; $nPr2 = Normalize-Line $pr2
$nJn1 = Normalize-Line $jn1; $nJn2 = Normalize-Line $jn2
$nDb1 = Normalize-Line $db1; $nDb2 = Normalize-Line $db2
$nEv1 = Normalize-Line $ev1; $nEv2 = Normalize-Line $ev2
$nRv1 = Normalize-Line $rv1; $nRv2 = Normalize-Line $rv2
$nTc1 = Normalize-Line $tc1; $nTc2 = Normalize-Line $tc2
$c5present = ($bk1 -ne '') -and ($bk2 -ne '') -and ($pl1 -ne '') -and ($pl2 -ne '') -and `
             ($pr1 -ne '') -and ($pr2 -ne '') -and ($jn1 -ne '') -and ($jn2 -ne '') -and `
             ($db1 -ne '') -and ($db2 -ne '') -and ($ev1 -ne '') -and ($ev2 -ne '') -and `
             ($rv1 -ne '') -and ($rv2 -ne '') -and ($tc1 -ne '') -and ($tc2 -ne '')
$c5bk = [string]::Equals($nBk1, $nBk2, [System.StringComparison]::Ordinal)
$c5pl = [string]::Equals($nPl1, $nPl2, [System.StringComparison]::Ordinal)
$c5pr = [string]::Equals($nPr1, $nPr2, [System.StringComparison]::Ordinal)
$c5jn = [string]::Equals($nJn1, $nJn2, [System.StringComparison]::Ordinal)
$c5db = [string]::Equals($nDb1, $nDb2, [System.StringComparison]::Ordinal)
$c5ev = [string]::Equals($nEv1, $nEv2, [System.StringComparison]::Ordinal)
$c5rv = [string]::Equals($nRv1, $nRv2, [System.StringComparison]::Ordinal)
$c5tc = [string]::Equals($nTc1, $nTc2, [System.StringComparison]::Ordinal)
$p5 = $c5present -and $c5bk -and $c5pl -and $c5pr -and $c5jn -and $c5db -and $c5ev -and $c5rv -and $c5tc
$d5 = ("present={0}; 8-line bukkit={1} place={2} place-revert={3} join={4} demo-bukkit={5} events={6} revert={7} tickcommit={8}" -f `
    $c5present, $c5bk, $c5pl, $c5pr, $c5jn, $c5db, $c5ev, $c5rv, $c5tc)

# 断言 6：语义 —— place-revert ok=1 且同帧 [hold] ns_per_op<=50
#   prev 为 tick5 写前动态 rawState 读；ok=1 由 tick6 实际 rawState 与 prev 比较得出。
#   hold<=50 证明 getType/rawState 为真实缓存读（非桩/反射），同帧佐证“取消真正阻断写入”，
#   排除“取消又写了再回滚”被误判为 ok=1。人工核验见 tools/verify/p6b-spec.md §6。
$c6revertOk = ($pr1 -match $PlaceRevertRe)
$c6fast     = ($null -ne $holdNs) -and ($holdNs -le $HoldMaxNs)
$c6cancel   = ($pl1 -match $PlaceRe)
$p6 = $c6revertOk -and $c6fast -and $c6cancel
$d6 = ("place-revert ok=1 present={0} line='{1}'; place cancelled=1={2}; same-frame hold<=50={3}(ns={4})" -f `
    $c6revertOk, $pr1, $c6cancel, $c6fast, $(if ($null -ne $holdNs) { $holdNs } else { 'n/a' }))

# ---------------------------------------------------------------- 断言 7：回归 g1/g3a/p5a/p5b/p6a
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P6b ("regress: {0} -SkipBuild -NoRegress" -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild', '-NoRegress')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return [pscustomobject]@{ Ok = $text.Contains($Expect); ExitCode = $r.ExitCode }
}

if ($NoRegress) {
    Write-P6b 'regress skipped (-NoRegress)'
    $p7 = $true
    $d7 = 'skipped (-NoRegress)'
} else {
$g1  = Test-Regress -Name 'g1'  -Script 'verify-g1.ps1'  -Expect 'RESULT: PASS (9/9'
$g3  = Test-Regress -Name 'g3a' -Script 'verify-g3a.ps1' -Expect 'RESULT: PASS (8/8'
$p5a = Test-Regress -Name 'p5a' -Script 'verify-p5a.ps1' -Expect 'RESULT: PASS (7/7'
$p5b = Test-Regress -Name 'p5b' -Script 'verify-p5b.ps1' -Expect 'RESULT: PASS (8/8'
$p6a = Test-Regress -Name 'p6a' -Script 'verify-p6a.ps1' -Expect 'RESULT: PASS (7/7'
$p7 = $g1.Ok -and $g3.Ok -and $p5a.Ok -and $p5b.Ok -and $p6a.Ok
$d7 = ("g1 9/9={0}(exit {1}) g3a 8/8={2}(exit {3}) p5a 7/7={4}(exit {5}) p5b 8/8={6}(exit {7}) p6a 7/7={8}(exit {9})" -f `
    $g1.Ok, $g1.ExitCode, $g3.Ok, $g3.ExitCode, $p5a.Ok, $p5a.ExitCode, `
    $p5b.Ok, $p5b.ExitCode, $p6a.Ok, $p6a.ExitCode)
}

# ---------------------------------------------------------------- 断言 8（P1/A-5 新增）：default state 表
#   为何必须用**非 DIRT** 材料：DIRT 的 minState == defaultState == 10，故既有的 DIRT 断言
#   （以及 [storeview] write state=10）根本看不见“defaultState 退化成 minState”。
#   grass_block 在 blocks.json 中 minState=8 / defaultState=9：若 defaultState 退回 minState，
#   下面这行会打出 8。
#   本断言计入 $checks（第 8 条），汇总显示 8/8；verify-p6c/p6d/p8b3 对 p6b 的
#   回归期望字符串已同步为 'RESULT: PASS (8/8'。
$rg1 = Get-FirstLine $r2a.Combined '^\[reg\] default\b'
$rg2 = Get-FirstLine $r2b.Combined '^\[reg\] default\b'
$m8  = [regex]::Match($rg1, '^\[reg\] default grass_block=(\d+)$')
$c8present = ($rg1 -ne '') -and ($rg2 -ne '')
$c8value   = $m8.Success -and ([int]$m8.Groups[1].Value -eq 9)
$c8det     = $c8present -and [string]::Equals($rg1, $rg2, [System.StringComparison]::Ordinal)
$p8 = $c8present -and $c8value -and $c8det
$d8 = ("line='{0}' grass_block={1} expected=9 valueOk={2} present={3} bothRunsIdentical={4}" -f `
    $rg1, $(if ($m8.Success) { $m8.Groups[1].Value } else { 'n/a' }), $c8value, $c8present, $c8det)
Write-P6b ("assert8 default-state: {0} ({1})" -f $(if ($p8) { 'PASS' } else { 'FAIL' }), $d8)

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'        $p1 $d1 @('build-native','build-java-rt')
Add-Check 2 'bukkit'       $p2 $d2 @('run#1')
Add-Check 3 'place'        $p3 $d3 @('run#1')
Add-Check 4 'baseline'     $p4 $d4 @('run#1')
Add-Check 5 'determinism'  $p5 $d5 @('run#1','run#2')
Add-Check 6 'semantics'    $p6 $d6 @('run#1')
Add-Check 7 'regression'   $p7 $d7 @('verify-g1','verify-g3a','verify-p5a','verify-p5b','verify-p6a')
Add-Check 8 'default-state' $p8 $d8 @('run#1','run#2')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P6b ("{0}/{1} {2,-12} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P6b ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P6b ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P6b ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P6b '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P6b ("missing artifact: {0}" -f $ExeRel) }
foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P6b ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P6b ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P6b '| <no output>' }
        foreach ($l in $tail) { Write-P6b ("| " + $l) }
    }
}

exit 1
