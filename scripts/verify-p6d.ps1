#Requires -Version 5.1
# ============================================================
#  P6d 自动验收脚本（句柄统一：McWorld / McPlayer）
#
#  依据：tools/verify/p6d-spec.md
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本绝不写入）
#
#  实测基线（`mcchajian_host.exe 40 --fast`，stdout+stderr 合并）新增两行：
#      [world] handle=McWorld name=world min=-64 max=320
#      [player] handle=McPlayer name=McPlayer world=world loc=(3.5,5.0,5.5)
#  其余行与 P6c 完全一致（[bukkit.json] 5/10/3/0、[entity.json] 2/4/2/1/1）。
#
#  流程：
#    1) bash scripts/ensure-bom.sh                        （容错）
#    2) build-native + build-java-rt                      （断言 1，可 -SkipBuild）
#    3) 宿主 40 --fast ×2                                  （断言 2/3/4/5/6）
#    4) verify-g1/g3a/p5a/p5b/p6a/p6b/p6c -SkipBuild -NoRegress（断言 7 回归）
#
#  断言（7 条）：
#    1 build        build-native 与 build-java-rt 均 exit=0
#                   （-SkipBuild 时判 exe 与 java/rt/build/classes 下的 .class 存在）
#    2 handles      两条新行逐字出现（[world] handle=... / [player] handle=...）；exit=0
#    3 counters     `[bukkit.json]` == {"listeners":5,"dispatched":10,"cancelled":3,
#                   "exceptions":0} 且 `[entity.json]` == 2/4/2/1/1（与 P6c 相同 → 未新增事件）
#    4 baseline     既有行逐行不变：events / revert(prev=20802) / join / demo-bukkit /
#                   place / place-revert / tickcommit / hold<=50 / 实体五行
#    5 determinism  两次运行，18 条目标行归一化（去 base=/ns_per_op=）后逐字节一致
#    6 consistency  `[player]` 的 world= == `[world]` 的 name=（均为 world），
#                   且 loc= 精确 (3.5,5.0,5.5)
#    7 regression   g1 9/9、g3a 8/8、p5a 7/7、p5b 8/8、p6a 7/7、p6b 8/8、p6c 7/7
#                   （均 -SkipBuild -NoRegress）
#
#  输出：[P6d] n/7 <名称> PASS/FAIL，末行 RESULT: PASS (7/7, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6d.ps1
#    powershell ... -File scripts/verify-p6d.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p6d.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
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

# ---------------------------------------------------------------- 冻结基线
# P6d 新增两行（逐字冻结）
$WorldHandleLine  = '[world] handle=McWorld name=world min=-64 max=320'
$PlayerHandleLine = '[player] handle=McPlayer name=McPlayer world=world loc=(3.5,5.0,5.5)'
$NewHandleLines   = @($WorldHandleLine, $PlayerHandleLine)

# P6d 结构化计数（逐字冻结，与 P6c 相同 → 证明未新增事件）
$BukkitJsonExact = '[bukkit.json] {"listeners":5,"dispatched":10,"cancelled":3,"exceptions":0}'
$EntityJsonExact = '[entity.json] {"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}'

# 既有行（P4/P5a/P5b/P6a/P6b/P6c 基线，P6d 不得改动）
$EventsRe     = '^\[events\]\s+tick=40\s+block=4\s+consumed=44\s+dropped=0\s+cancelled=1$'
$RevertRe     = '^\[demo\]\s+revert\b.*\bprev=20802\b.*\bok=1\b'
$JoinRe       = '^\[demo\]\s+join\s+player=\S+\s+event=PlayerJoinEvent$'
$DemoBukkitRe = '^\[demo\]\s+bukkit\s+event=BlockBreakEvent\s+priority=HIGH\s+cancelled=1$'
$PlaceRe      = '^\[demo\]\s+place\s+event=BlockPlaceEvent\s+cancelled=1$'
$PlaceRevertRe= '^\[demo\]\s+place-revert\s+coord=3,5,5\s+ok=1$'
$TickCommitRe = '^\[world\]\s+tickcommit\b.*\braw=12345\b.*\bok=1\b'
$HoldRe       = '^\[hold\]\s+getType\s+ns_per_op=(\d+(?:\.\d+)?)\b'
$PrevExpected = 20802
$HoldMaxNs    = 50.0

# P6d 实体五行（延续 P6c，逐字冻结）
$EntityLineSpawned = '[entity] spawned=2 e1=20 e2=20'
$EntityLineDamage1 = '[demo] damage entity=E1 amount=10.0 cancelled=1 health=20'
$EntityLineDamage2 = '[demo] damage entity=E2 amount=10.0 cancelled=0 health=10'
$EntityLineDeath   = '[demo] death entity=E2 health=0'
$EntityLineFinal   = '[entity] final e1=20 e2=0 dead=1'
$EntityExactLines  = @($EntityLineSpawned, $EntityLineDamage1, $EntityLineDamage2,
                       $EntityLineDeath, $EntityLineFinal)

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P6d {
    param([string]$Msg)
    Write-Host ("[P6d] " + $Msg)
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

# 统计若干期望行是否逐字（Ordinal）出现；返回缺失列表
function Test-ExactLines {
    param([string]$Text, [string[]]$Expected)
    $lines = @(($Text -split "`r?`n") | ForEach-Object { ([string]$_).TrimEnd() })
    $missing = New-Object System.Collections.Generic.List[string]
    foreach ($e in $Expected) {
        $hit = $false
        foreach ($l in $lines) {
            if ([string]::Equals($l, $e, [System.StringComparison]::Ordinal)) { $hit = $true; break }
        }
        if (-not $hit) { $missing.Add($e) }
    }
    return [pscustomobject]@{ Ok = ($missing.Count -eq 0); Missing = @($missing) }
}

# 解析 [bukkit.json]（字段顺序固定：listeners, dispatched, cancelled, exceptions）；失败返回 $null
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

# 解析 [entity.json]（字段顺序固定：spawned, dispatched, listeners, cancelled, dead）；失败返回 $null
function Get-EntityJson {
    param([string]$Line)
    if ([string]::IsNullOrWhiteSpace($Line)) { return $null }
    $m = [regex]::Match($Line, '^\[entity\.json\]\s*\{\s*"spawned":(\d+)\s*,\s*"dispatched":(\d+)\s*,\s*"listeners":(\d+)\s*,\s*"cancelled":(\d+)\s*,\s*"dead":(\d+)\s*\}\s*$')
    if (-not $m.Success) { return $null }
    return [pscustomobject]@{
        spawned    = [int]$m.Groups[1].Value
        dispatched = [int]$m.Groups[2].Value
        listeners  = [int]$m.Groups[3].Value
        cancelled  = [int]$m.Groups[4].Value
        dead       = [int]$m.Groups[5].Value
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
    Write-P6d ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P6d 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native + build-java-rt
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P6d 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P6d ("build: build-native exit={0}" -f $bn.ExitCode)

    Write-P6d 'build: build-java-rt.ps1'
    $bj = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $bj.Output
    Write-P6d ("build: build-java-rt exit={0}" -f $bj.ExitCode)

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
Write-P6d 'run: 40 --fast  (x2)'
$rA = Invoke-HostRun -Arguments '40 --fast' -OutKey 'run#1'
$rB = Invoke-HostRun -Arguments '40 --fast' -OutKey 'run#2'

# 单行抽取（两条新行 + 既有行）
$wl1 = Get-FirstLine $rA.Combined '^\[world\]\s+handle='
$wl2 = Get-FirstLine $rB.Combined '^\[world\]\s+handle='
$ph1 = Get-FirstLine $rA.Combined '^\[player\]\s+handle='
$ph2 = Get-FirstLine $rB.Combined '^\[player\]\s+handle='

$bk1 = Get-FirstLine $rA.Combined '^\[bukkit\]'
$bk2 = Get-FirstLine $rB.Combined '^\[bukkit\]'
$bkj1 = Get-FirstLine $rA.Combined '^\[bukkit\.json\]'
$bkj2 = Get-FirstLine $rB.Combined '^\[bukkit\.json\]'
$ej1 = Get-FirstLine $rA.Combined '^\[entity\.json\]'
$ej2 = Get-FirstLine $rB.Combined '^\[entity\.json\]'
$ev1 = Get-FirstLine $rA.Combined '^\[events\]'
$ev2 = Get-FirstLine $rB.Combined '^\[events\]'
$rv1 = Get-FirstLine $rA.Combined '^\[demo\]\s+revert\b'
$rv2 = Get-FirstLine $rB.Combined '^\[demo\]\s+revert\b'
$jn1 = Get-FirstLine $rA.Combined '^\[demo\]\s+join\b'
$jn2 = Get-FirstLine $rB.Combined '^\[demo\]\s+join\b'
$db1 = Get-FirstLine $rA.Combined '^\[demo\]\s+bukkit\b'
$db2 = Get-FirstLine $rB.Combined '^\[demo\]\s+bukkit\b'
$pl1 = Get-FirstLine $rA.Combined '^\[demo\]\s+place\s+event='
$pl2 = Get-FirstLine $rB.Combined '^\[demo\]\s+place\s+event='
$pr1 = Get-FirstLine $rA.Combined '^\[demo\]\s+place-revert\b'
$pr2 = Get-FirstLine $rB.Combined '^\[demo\]\s+place-revert\b'
$tc1 = Get-FirstLine $rA.Combined '^\[world\]\s+tickcommit\b'
$tc2 = Get-FirstLine $rB.Combined '^\[world\]\s+tickcommit\b'
$hd1 = Get-FirstLine $rA.Combined '^\[hold\]\s+getType\b'
$hd2 = Get-FirstLine $rB.Combined '^\[hold\]\s+getType\b'

# 实体目标行
$en1 = Get-FirstLine $rA.Combined '^\[entity\]\s+spawned='
$en2 = Get-FirstLine $rB.Combined '^\[entity\]\s+spawned='
$dm1 = Get-FirstLine $rA.Combined '^\[demo\]\s+damage\s+entity=E1\b'
$dm2 = Get-FirstLine $rB.Combined '^\[demo\]\s+damage\s+entity=E1\b'
$dn1 = Get-FirstLine $rA.Combined '^\[demo\]\s+damage\s+entity=E2\b'
$dn2 = Get-FirstLine $rB.Combined '^\[demo\]\s+damage\s+entity=E2\b'
$dt1 = Get-FirstLine $rA.Combined '^\[demo\]\s+death\b'
$dt2 = Get-FirstLine $rB.Combined '^\[demo\]\s+death\b'
$ef1 = Get-FirstLine $rA.Combined '^\[entity\]\s+final\b'
$ef2 = Get-FirstLine $rB.Combined '^\[entity\]\s+final\b'

# 断言 2：两条新行逐字 + exit=0
$c2exit = (-not $rA.TimedOut) -and ($rA.ExitCode -eq 0)
$ex2 = Test-ExactLines -Text $rA.Combined -Expected $NewHandleLines
$p2 = $c2exit -and $ex2.Ok
$d2 = ("exitOk={0} lines={1}/2 exact{2}" -f `
    $c2exit, (2 - @($ex2.Missing).Count), $(if ($ex2.Ok) { '' } else { '; missing: ' + (@($ex2.Missing) -join ' | ') }))

# 断言 3：[bukkit.json] 5/10/3/0 且 [entity.json] 2/4/2/1/1（逐字 + 字段解析）
$ex3 = Test-ExactLines -Text $rA.Combined -Expected @($BukkitJsonExact, $EntityJsonExact)
$bjm = Get-BukkitJson $bkj1
$ej  = Get-EntityJson $ej1
$c3fj = ($null -ne $bjm) -and ($bjm.listeners -eq 5) -and ($bjm.dispatched -eq 10) -and `
        ($bjm.cancelled -eq 3) -and ($bjm.exceptions -eq 0)
$c3fe = ($null -ne $ej) -and ($ej.spawned -eq 2) -and ($ej.dispatched -eq 4) -and `
        ($ej.listeners -eq 2) -and ($ej.cancelled -eq 1) -and ($ej.dead -eq 1)
$p3 = $ex3.Ok -and $c3fj -and $c3fe
$d3 = ("bukkit.json='{0}' fieldsExact={1}; entity.json='{2}' fieldsExact={3}; verbatimLines={4}/2{5}" -f `
    $bkj1, $c3fj, $ej1, $c3fe, (2 - @($ex3.Missing).Count), `
    $(if ($ex3.Ok) { '' } else { '; missing: ' + (@($ex3.Missing) -join ' | ') }))

# 断言 4：既有行逐行不变（八行 + 实体五行）
$holdNs = Get-HoldNs $hd1
$c4events = ($ev1 -match $EventsRe)
$c4revert = ($rv1 -match $RevertRe)
$c4join   = ($jn1 -match $JoinRe)
$c4bukkit = ($db1 -match $DemoBukkitRe)
$c4place  = ($pl1 -match $PlaceRe)
$c4prev   = ($pr1 -match $PlaceRevertRe)
$c4tick   = ($tc1 -match $TickCommitRe)
$c4present= ($hd1 -ne '') -and ($null -ne $holdNs)
$c4fast   = $false
if ($null -ne $holdNs) { $c4fast = ($holdNs -le $HoldMaxNs) }
$ex4ent   = Test-ExactLines -Text $rA.Combined -Expected $EntityExactLines
$p4 = $c4events -and $c4revert -and $c4join -and $c4bukkit -and $c4place -and $c4prev -and `
      $c4tick -and $c4present -and $c4fast -and $ex4ent.Ok
$d4 = ("events={0} revert={1}(prev={2}) join={3} demo-bukkit={4} place={5} place-revert={6} tickcommit={7} hold present={8} fast={9}(ns={10}<={11}); entityLines={12}/5{13}" -f `
    $c4events, $c4revert, $PrevExpected, $c4join, $c4bukkit, $c4place, $c4prev, $c4tick, `
    $c4present, $c4fast, $(if ($null -ne $holdNs) { $holdNs } else { 'n/a' }), $HoldMaxNs, `
    (5 - @($ex4ent.Missing).Count), $(if ($ex4ent.Ok) { '' } else { '; missing: ' + (@($ex4ent.Missing) -join ' | ') }))

# 断言 5：两次运行，18 条目标行归一化后逐字节一致
$detNames = @('world-handle', 'player-handle', 'bukkit', 'entity.json', 'bukkit.json', 'events',
              'revert', 'join', 'demo-bukkit', 'place', 'place-revert', 'tickcommit', 'hold',
              'entity-spawned', 'damage-E1', 'damage-E2', 'death', 'entity-final')
$det1 = @($wl1, $ph1, $bk1, $ej1, $bkj1, $ev1, $rv1, $jn1, $db1, $pl1, $pr1, $tc1, $hd1,
          $en1, $dm1, $dn1, $dt1, $ef1)
$det2 = @($wl2, $ph2, $bk2, $ej2, $bkj2, $ev2, $rv2, $jn2, $db2, $pl2, $pr2, $tc2, $hd2,
          $en2, $dm2, $dn2, $dt2, $ef2)
$c5present = $true
$c5same    = $true
$badDet    = New-Object System.Collections.Generic.List[string]
for ($i = 0; $i -lt $det1.Count; $i++) {
    $a = [string]$det1[$i]
    $b = [string]$det2[$i]
    if (($a -eq '') -or ($b -eq '')) { $c5present = $false; $badDet.Add($detNames[$i] + ':missing'); continue }
    $na = Normalize-Line $a
    $nb = Normalize-Line $b
    if (-not [string]::Equals($na, $nb, [System.StringComparison]::Ordinal)) {
        $c5same = $false
        $badDet.Add($detNames[$i] + ':<diff>')
    }
}
$p5 = $c5present -and $c5same
$d5 = ("present={0} same={1} lines={2}{3}" -f `
    $c5present, $c5same, $det1.Count, $(if ($badDet.Count -eq 0) { '' } else { '; bad: ' + ($badDet -join ', ') }))

# 断言 6：句柄一致性（[player].world= == [world].name=，且 loc= 精确）
$wname = ''
$pw    = ''
$ploc  = ''
if ($wl1 -match '^\[world\]\s+handle=\S+\s+name=(\S+)\s+min=') { $wname = $Matches[1] }
if ($ph1 -match '^\[player\]\s+handle=\S+\s+name=\S+\s+world=(\S+)\s+loc=\(([^)]*)\)') {
    $pw   = $Matches[1]
    $ploc = ('(' + $Matches[2] + ')')
}
$c6worldName = ($wname -eq 'world')
$c6worldEq   = ($pw -ne '') -and ($wname -ne '') -and ($pw -ceq $wname) -and ($pw -ceq 'world')
$c6loc       = ($ploc -ceq '(3.5,5.0,5.5)')
$p6 = $c6worldName -and $c6worldEq -and $c6loc
$d6 = ("world.name='{0}' (==world:{1}); player.world='{2}' equals name:{3}; player.loc='{4}' equals (3.5,5.0,5.5):{5}" -f `
    $wname, $c6worldName, $pw, $c6worldEq, $ploc, $c6loc)

# ---------------------------------------------------------------- 断言 7：回归 g1/g3a/p5a/p5b/p6a/p6b/p6c
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P6d ("regress: {0} -SkipBuild -NoRegress" -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild', '-NoRegress')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return [pscustomobject]@{ Ok = $text.Contains($Expect); ExitCode = $r.ExitCode }
}

if ($NoRegress) {
    Write-P6d 'regress skipped (-NoRegress)'
    $p7 = $true
    $d7 = 'skipped (-NoRegress)'
} else {
    $g1  = Test-Regress -Name 'g1'  -Script 'verify-g1.ps1'  -Expect 'RESULT: PASS (9/9'
    $g3  = Test-Regress -Name 'g3a' -Script 'verify-g3a.ps1' -Expect 'RESULT: PASS (8/8'
    $p5a = Test-Regress -Name 'p5a' -Script 'verify-p5a.ps1' -Expect 'RESULT: PASS (7/7'
    $p5b = Test-Regress -Name 'p5b' -Script 'verify-p5b.ps1' -Expect 'RESULT: PASS (8/8'
    $p6a = Test-Regress -Name 'p6a' -Script 'verify-p6a.ps1' -Expect 'RESULT: PASS (7/7'
    $p6b = Test-Regress -Name 'p6b' -Script 'verify-p6b.ps1' -Expect 'RESULT: PASS (8/8'
    $p6c = Test-Regress -Name 'p6c' -Script 'verify-p6c.ps1' -Expect 'RESULT: PASS (7/7'
    $p7 = $g1.Ok -and $g3.Ok -and $p5a.Ok -and $p5b.Ok -and $p6a.Ok -and $p6b.Ok -and $p6c.Ok
    $d7 = ("g1 9/9={0}(exit {1}) g3a 8/8={2}(exit {3}) p5a 7/7={4}(exit {5}) p5b 8/8={6}(exit {7}) p6a 7/7={8}(exit {9}) p6b 8/8={10}(exit {11}) p6c 7/7={12}(exit {13})" -f `
        $g1.Ok, $g1.ExitCode, $g3.Ok, $g3.ExitCode, $p5a.Ok, $p5a.ExitCode, `
        $p5b.Ok, $p5b.ExitCode, $p6a.Ok, $p6a.ExitCode, $p6b.Ok, $p6b.ExitCode, `
        $p6c.Ok, $p6c.ExitCode)
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'        $p1 $d1 @('build-native','build-java-rt')
Add-Check 2 'handles'      $p2 $d2 @('run#1')
Add-Check 3 'counters'     $p3 $d3 @('run#1')
Add-Check 4 'baseline'     $p4 $d4 @('run#1')
Add-Check 5 'determinism'  $p5 $d5 @('run#1','run#2')
Add-Check 6 'consistency'  $p6 $d6 @('run#1')
Add-Check 7 'regression'   $p7 $d7 @('verify-g1','verify-g3a','verify-p5a','verify-p5b','verify-p6a','verify-p6b','verify-p6c')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P6d ("{0}/{1} {2,-12} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P6d ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P6d ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P6d ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P6d '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P6d ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P6d ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P6d ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P6d '| <no output>' }
        foreach ($l in $tail) { Write-P6d ("| " + $l) }
    }
}

exit 1
