#Requires -Version 5.1
# ============================================================
#  P8b-3 自动验收脚本（双解码：events2 环形消费 BLOCK2 + 真实坐标 sample 复算）
#
#  依据：tools/verify/p8b3-spec.md
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本对 fixtures/** 只读，绝不写入）
#
#  被测两套运行（stdout+stderr 合并后按行断言，工作目录 = 仓库根）：
#
#   A) 挂载 + emit（契约 v1.1 口径：dispatched = 5 tick 的 block/join/place + 3 次 BLOCK2）
#      mcchajian_host.exe --store-attach "fixtures\\world-20261209\\region" `
#                         --store-area 4 --store-emit --probe 5 --fast
#      [events]   tick=5 block=0 consumed=5 dropped=0 cancelled=0      （P8b-4a 基线）
#      [events2]  bl2=6 consumed=11 sample=(1,-64,1);(5,-59,5);(63,63,63)
#      [bukkit.json] {"listeners":5,"dispatched":10,"cancelled":1,"exceptions":0}
#
#   B) 非挂载（纯基线，不得被 BLOCK2 路径污染）
#      mcchajian_host.exe 40 --fast
#      [events]   tick=40 block=4 consumed=44 dropped=0 cancelled=1
#      [events2]  bl2=0 consumed=44 sample=          <- sample 必须**为空**（显式断言）
#      [bukkit.json] {"listeners":5,"dispatched":10,"cancelled":3,"exceptions":0}
#
#  `[events2]` 是第二解码器（BLOCK2/type=3 环形消费）的观测行：
#    bl2      = 本轮消费到的 type=3(BLOCK2) 事件数
#    consumed = 该解码器消费总数（= [events] consumed + bl2，挂载时 8+3=11，非挂载 44+0=44）
#    sample   = 前 3 条 BLOCK2 事件携带的真实方块坐标 (x,y,z)（非挂载必须为空串）
#
#  断言（7 条）：
#    1 build        build-native.ps1 与 build-java-rt.ps1 均 exit=0
#                   （-SkipBuild 时判产物：宿主 exe + java/rt 与 java/demo 的 .class 计数 > 0）
#    2 nonmount     非挂载运行 exit=0；`[events]` 逐字 == tick=40 基线；
#                   `[events2]` 逐字 == `bl2=0 consumed=44 sample=`，且 **sample 为空被显式断言**
#                   （字段 == '' 且整行不含任何 (x,y,z) 坐标）；`[bukkit.json]` == 5/10/3/0
#    3 mount-events2 挂载运行 exit=0；`[events2]` 逐字 ==
#                   `bl2=6 consumed=11 sample=(1,-64,1);(5,-59,5);(63,63,63)`；字段 bl2=6 consumed=11，
#                   sample 非空且恰为 3 组坐标
#    4 mount-dispatch 挂载 `[events]` 逐字 == tick=5 block=0 consumed=5 dropped=0 cancelled=0，
#                   字段 == 5/0/5/0/0；`[bukkit.json]` dispatched == 10（5 tick + 3 种子 + 2 次 demo 写）
#    5 repack       取挂载 sample 的三组坐标 (x,y,z)，按冻结公式
#                   a = x | (z<<6) | ((y+64)<<12) 复算，必须分别 == 65 / 20805 / 524287
#                   （**不抄 sample 字符串**：只解析坐标再复算，与 P8b-2 的反解方向互为反证）
#    6 determinism  两次挂载 emit、两次非挂载运行，目标行（[events]/[events2]/[bukkit]/[bukkit.json]）
#                   各自逐字一致
#    7 regression   g1 9/9、g3a 8/8、p5a 7/7、p5b 8/8、p6a 7/7、p6b 8/8、p6c 7/7、p6d 7/7、
#                   p7c 8/8、p8a 8/8、p8b 6/6、p8b2 7/7（均 -SkipBuild -NoRegress）
#
#  输出：[P8b3] n/7 <名称> PASS/FAIL，末行 RESULT: PASS (7/7, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印断言明细、排查提示 + 相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b3.ps1
#    powershell ... -File scripts/verify-p8b3.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p8b3.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 500
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [int]$TimeoutSec = 300,
    [double]$MaxTotalSec = 500.0,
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

$ExeRel      = 'build/native/msvc-x64-debug/mcchajian_host.exe'
$Exe         = Join-Path $Root $ExeRel
$RtClassRel  = 'java/rt/build/classes'
$DemoClassRel = 'java/demo/build/classes'

# ---------------------------------------------------------------- 冻结基线与常量
$FixtureArg = 'fixtures\\world-20261209\\region'
$AreaArg    = '4'

# A) 挂载 + emit（与 P8b-2 同一挂载命令，P8b-3 增加 [events2] 观测）
$MountArgs = '--store-attach "' + $FixtureArg + '" --store-area ' + $AreaArg + ' --store-emit --probe 5 --fast'

# B) 非挂载纯基线
$NonMountArgs = '40 --fast'

# 逐字冻结行（Ordinal 比较）
# P8b-4a 起：attach 模式下 demo 的写改经 storeSet → EV_BLOCK2（block 归 0、bl2 6）
$MountEventsLine    = '[events] tick=5 block=0 consumed=5 dropped=0 cancelled=0'
$MountEvents2Line   = '[events2] bl2=6 consumed=11 sample=(1,-64,1);(5,-59,5);(63,63,63)'
$NonEventsLine      = '[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1'
$NonEvents2Line     = '[events2] bl2=0 consumed=44 sample='

# 挂载 sample 的三组真实坐标（用于断言 3 的坐标级复核）
$SeedX = @(1, 5, 63)
$SeedY = @(-64, -59, 63)
$SeedZ = @(1, 5, 63)

# 断言 5：a 的冻结值（复算目标）
$ExpA = @(65L, 20805L, 524287L)

# 断言 4：契约 v1.1 口径 —— dispatched = 5(tick 的 join/block/place) + 3(BLOCK2)
$MountDispatchedExpect = 10

# 断言 2：非挂载 bukkit.json 口径
$NonJsonExpect = @{ listeners = 5L; dispatched = 10L; cancelled = 3L; exceptions = 0L }
# 断言 3/4：挂载 bukkit.json 口径
$MountJsonExpect = @{ listeners = 5L; dispatched = 10L; cancelled = 1L; exceptions = 0L }

# 正则（本文件所有 .ps1 字符串字面量按原样进 .NET 正则）
$EventsRe     = '^\[events\]\s+tick=(\d+)\s+block=(\d+)\s+consumed=(\d+)\s+dropped=(\d+)\s+cancelled=(\d+)\s*$'
$Events2Re    = '^\[events2\]\s+bl2=(\d+)\s+consumed=(\d+)\s+sample=(.*)$'
$BukkitLineRe = '^\[bukkit\]\s+'
$BukkitJsonRe = '^\[bukkit\.json\]\s+\{.*\}\s*$'
$CoordRe      = '\(\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*\)'
# 断言 2 的"sample 必须为空"用：整行不得出现任何坐标三元组
$AnyCoordRe   = '\(\s*-?\d+\s*,\s*-?\d+\s*,\s*-?\d+\s*\)'
# 目标行（断言 6 的确定性比较对象）
$TargetLineRe = '^\[(events|events2|bukkit|bukkit\.json)\]'

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

# ---------------------------------------------------------------- 断言辅助
function Write-P8b3 {
    param([string]$Msg)
    Write-Host ('[P8b3] ' + $Msg)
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
            StdOut = ''; StdErr = ('failed to start process: ' + $_.Exception.Message)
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
            StdOut = ''; StdErr = ('host exe NOT FOUND -> ' + $ExeRel)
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
        $s = ([string]$ln).TrimEnd("`r")
        if ($s -match $Pattern) { return $s }
    }
    return ''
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

# 抽所有目标行（[events]/[events2]/[bukkit]/[bukkit.json]），保持原顺序
function Get-TargetLines {
    param([string]$Text)
    $res = New-Object System.Collections.Generic.List[string]
    foreach ($ln in ($Text -split "`r?`n")) {
        $s = ([string]$ln).TrimEnd("`r")
        if ($s -match $TargetLineRe) { $res.Add($s) }
    }
    return $res.ToArray()
}

# 解析 [events] 行；失败返回 $null
function Get-EventsFields {
    param([string]$Text)
    $line = Get-FirstLine $Text $EventsRe
    if ($line -eq '') { return $null }
    $m = [regex]::Match($line, $EventsRe)
    if (-not $m.Success) { return $null }
    return [pscustomobject]@{
        tick = [int]$m.Groups[1].Value
        block = [int]$m.Groups[2].Value
        consumed = [int]$m.Groups[3].Value
        dropped = [int]$m.Groups[4].Value
        cancelled = [int]$m.Groups[5].Value
        Line = $line
    }
}

# 解析 [events2] 行（bl2 / consumed / sample 原文）；失败返回 $null
function Get-Events2Fields {
    param([string]$Text)
    $line = Get-FirstLine $Text $Events2Re
    if ($line -eq '') { return $null }
    $m = [regex]::Match($line.TrimEnd(), $Events2Re)
    if (-not $m.Success) { return $null }
    return [pscustomobject]@{
        bl2 = [int]$m.Groups[1].Value
        consumed = [int]$m.Groups[2].Value
        sample = [string]$m.Groups[3].Value
        Line = $line.TrimEnd()
    }
}

# 解析 [bukkit.json] 的所有数值键值（键名 -> long）；行缺失返回空表
function Get-BukkitJsonNums {
    param([string]$Text)
    $h = @{}
    $line = Get-FirstLine $Text $BukkitJsonRe
    if ($line -eq '') { return $h }
    foreach ($m in [regex]::Matches($line, '"([A-Za-z0-9_]+)"\s*:\s*(-?\d+)')) {
        $h[$m.Groups[1].Value] = [long]$m.Groups[2].Value
    }
    return $h
}

# 从 sample 文本解析坐标三元组 (x,y,z)
function Get-SampleCoords {
    param([string]$SampleText)
    $coords = New-Object System.Collections.Generic.List[object]
    if ([string]::IsNullOrEmpty($SampleText)) { return @() }
    foreach ($m in [regex]::Matches($SampleText, $CoordRe)) {
        $coords.Add([pscustomobject]@{
            x = [int]$m.Groups[1].Value
            y = [int]$m.Groups[2].Value
            z = [int]$m.Groups[3].Value
        })
    }
    return @($coords.ToArray())
}

# 坐标 -> 打包值 a：a = x | (z<<6) | ((y+64)<<12)
# （与 P8b-2 的 Unpack-A 互为反方向；此处只做复算，不读任何冻结 a 文本）
function Pack-A {
    param([int]$x, [int]$y, [int]$z)
    $xi = $x -band 63
    $zi = $z -band 63
    $yi = ($y + 64) -band 511
    $a = ($xi -bor (($zi -shl 6) -bor ($yi -shl 12)))
    return [long]$a
}

# 判 [bukkit.json] 四个口径字段是否与期望一致；返回对象
function Test-JsonExpect {
    param([hashtable]$Nums, [hashtable]$Expect)
    $ok = $true
    $parts = New-Object System.Collections.Generic.List[string]
    foreach ($k in @('listeners', 'dispatched', 'cancelled', 'exceptions')) {
        $got = 'n/a'
        if ($Nums.ContainsKey($k)) { $got = $Nums[$k] }
        $hit = $Nums.ContainsKey($k) -and ([long]$Nums[$k] -eq [long]$Expect[$k])
        if (-not $hit) { $ok = $false }
        $parts.Add(('{0}={1}(expect {2})' -f $k, $got, $Expect[$k]))
    }
    return [pscustomobject]@{ Ok = $ok; Detail = ($parts -join ' ') }
}

# 统计某目录下 .class 数量（不存在返回 0）
function Get-ClassCount {
    param([string]$DirRel)
    $dir = Join-Path $Root $DirRel
    if (-not (Test-Path $dir)) { return 0 }
    return @(Get-ChildItem -Path $dir -Recurse -Filter *.class).Count
}

# ---------------------------------------------------------------- 前置：ensure-bom（容错）
if (-not $SkipBuild) {
    if (Get-Command bash -ErrorAction SilentlyContinue) {
        $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
        Set-CmdOut 'ensure-bom' $bomOut
        Write-P8b3 ('bom: ensure-bom.sh exit={0}' -f $LASTEXITCODE)
    } else {
        Write-P8b3 'bom: bash not found, skip ensure-bom (tolerated)'
    }
}

# ---------------------------------------------------------------- 断言 1：构建（native + java-rt）
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P8b3 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P8b3 ('build: build-native exit={0}' -f $bn.ExitCode)

    Write-P8b3 'build: build-java-rt.ps1'
    $bj = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $bj.Output
    Write-P8b3 ('build: build-java-rt exit={0}' -f $bj.ExitCode)

    $hasExe = Test-Path $Exe
    $rtN = Get-ClassCount $RtClassRel
    $demoN = Get-ClassCount $DemoClassRel
    $p1 = ($bn.ExitCode -eq 0) -and ($bj.ExitCode -eq 0) -and $hasExe -and ($rtN -gt 0) -and ($demoN -gt 0)
    $d1 = ('build-native exit={0}; build-java-rt exit={1}; {2} present={3}; {4} .class={5}; {6} .class={7}' -f `
        $bn.ExitCode, $bj.ExitCode, $ExeRel, $hasExe, $RtClassRel, $rtN, $DemoClassRel, $demoN)
} else {
    $hasExe = Test-Path $Exe
    $rtN = Get-ClassCount $RtClassRel
    $demoN = Get-ClassCount $DemoClassRel
    $p1 = $hasExe -and ($rtN -gt 0) -and ($demoN -gt 0)
    $d1 = ('skipped(-SkipBuild); {0} present={1}; {2} .class={3}; {4} .class={5}' -f `
        $ExeRel, $hasExe, $RtClassRel, $rtN, $DemoClassRel, $demoN)
}

# ---------------------------------------------------------------- 运行：非挂载 #1（断言 2）
Write-P8b3 ('run: ' + $NonMountArgs + '   (non-mount #1)')
$rN1 = Invoke-HostRun -Arguments $NonMountArgs -OutKey 'run-nonmount1'

$eN1  = Get-EventsFields $rN1.Combined
$e2N1 = Get-Events2Fields $rN1.Combined
$jN1  = Get-BukkitJsonNums $rN1.Combined

$c2exit = (-not $rN1.TimedOut) -and ($rN1.ExitCode -eq 0)
$ex2ev  = Test-ExactLines -Text $rN1.Combined -Expected @($NonEventsLine)
$ex2e2  = Test-ExactLines -Text $rN1.Combined -Expected @($NonEvents2Line)
$c2events = ($null -ne $eN1) -and ($eN1.tick -eq 40) -and ($eN1.block -eq 4) -and `
            ($eN1.consumed -eq 44) -and ($eN1.dropped -eq 0) -and ($eN1.cancelled -eq 1)
# sample 空值显式断言：字段为空串 **且** 整行不含任何坐标三元组
$c2sampleEmpty = ($null -ne $e2N1) -and ([string]::IsNullOrEmpty([string]$e2N1.sample)) -and `
                 (-not [regex]::IsMatch($e2N1.Line, $AnyCoordRe))
$c2e2 = ($null -ne $e2N1) -and ($e2N1.bl2 -eq 0) -and ($e2N1.consumed -eq 44)
$j2 = Test-JsonExpect -Nums $jN1 -Expect $NonJsonExpect
$p2 = $c2exit -and $ex2ev.Ok -and $ex2e2.Ok -and $c2events -and $c2sampleEmpty -and $c2e2 -and $j2.Ok
$d2 = ("exitOk={0}(exit {1}); eventsExact={2}; events2Exact={3}; events(tick/block/consumed/dropped/cancelled)={4}; sampleEmpty={5}(sample='{6}'); events2(bl2/consumed)={7}; json[{8}]" -f `
    $c2exit, $rN1.ExitCode, $ex2ev.Ok, $ex2e2.Ok, $c2events, $c2sampleEmpty, `
    $(if ($null -ne $e2N1) { $e2N1.sample } else { '<line missing>' }), $c2e2, $j2.Detail)
if (-not $ex2ev.Ok) { $d2 = $d2 + '; missing line: ' + (@($ex2ev.Missing) -join ' | ') }
if (-not $ex2e2.Ok) { $d2 = $d2 + '; missing line: ' + (@($ex2e2.Missing) -join ' | ') }
if (-not $c2sampleEmpty) {
    $d2 = $d2 + '; HINT: 非挂载 sample 非空 -> BLOCK2 分支判断错（挂载标志位/取样条件反了），旧路径被污染'
}
if (-not $c2events) { $d2 = $d2 + '; HINT: 非挂载 [events] 偏离基线 -> 双解码改动外溢到普通路径' }

# ---------------------------------------------------------------- 运行：挂载 #1（断言 3/4/5）
Write-P8b3 ('run: ' + $MountArgs + '   (mount emit #1)')
$rM1 = Invoke-HostRun -Arguments $MountArgs -OutKey 'run-mount1'

$eM1  = Get-EventsFields $rM1.Combined
$e2M1 = Get-Events2Fields $rM1.Combined
$jM1  = Get-BukkitJsonNums $rM1.Combined
$coM1 = @(Get-SampleCoords $(if ($null -ne $e2M1) { $e2M1.sample } else { '' }))

# ---- 断言 3：[events2] 逐字 + 字段 + sample 恰为 3 组坐标
$c3exit = (-not $rM1.TimedOut) -and ($rM1.ExitCode -eq 0)
$ex3    = Test-ExactLines -Text $rM1.Combined -Expected @($MountEvents2Line)
$c3fields = ($null -ne $e2M1) -and ($e2M1.bl2 -eq 6) -and ($e2M1.consumed -eq 11)
$c3sample = ($null -ne $e2M1) -and (-not [string]::IsNullOrEmpty([string]$e2M1.sample)) -and `
            ($coM1.Count -eq 3) -and `
            ($coM1[0].x -eq $SeedX[0]) -and ($coM1[0].y -eq $SeedY[0]) -and ($coM1[0].z -eq $SeedZ[0]) -and `
            ($coM1[1].x -eq $SeedX[1]) -and ($coM1[1].y -eq $SeedY[1]) -and ($coM1[1].z -eq $SeedZ[1]) -and `
            ($coM1[2].x -eq $SeedX[2]) -and ($coM1[2].y -eq $SeedY[2]) -and ($coM1[2].z -eq $SeedZ[2])
$p3 = $c3exit -and $ex3.Ok -and $c3fields -and $c3sample
$d3 = ("exitOk={0}(exit {1}); exact={2}; bl2={3}(expect 6) consumed={4}(expect 11); sample='{5}' coords={6}(expect 3, seeds)" -f `
    $c3exit, $rM1.ExitCode, $ex3.Ok, `
    $(if ($null -ne $e2M1) { $e2M1.bl2 } else { 'n/a' }), `
    $(if ($null -ne $e2M1) { $e2M1.consumed } else { 'n/a' }), `
    $(if ($null -ne $e2M1) { $e2M1.sample } else { '<line missing>' }), $coM1.Count)
if (-not $ex3.Ok) { $d3 = $d3 + '; missing line: ' + (@($ex3.Missing) -join ' | ') }
if (-not $c3fields) {
    $d3 = $d3 + '; HINT: bl2 应为 3 种子 + demo 写入；consumed!=11 -> type=3 未计入'
}

# ---- 断言 4：挂载 [events] 逐字 + 字段；[bukkit.json] dispatched == 8
$ex4 = Test-ExactLines -Text $rM1.Combined -Expected @($MountEventsLine)
$c4events = ($null -ne $eM1) -and ($eM1.tick -eq 5) -and ($eM1.block -eq 0) -and `
            ($eM1.consumed -eq 5) -and ($eM1.dropped -eq 0) -and ($eM1.cancelled -eq 0)
$c4dispatch = $jM1.ContainsKey('dispatched') -and ([long]$jM1['dispatched'] -eq [long]$MountDispatchedExpect)
$j4 = Test-JsonExpect -Nums $jM1 -Expect $MountJsonExpect
$p4 = $c3exit -and $ex4.Ok -and $c4events -and $c4dispatch -and $j4.Ok
$d4 = ("exact={0}; events(tick/block/consumed/dropped/cancelled)={1}; dispatched={2}(expect {3} = 5+3); json[{4}]" -f `
    $ex4.Ok, $c4events, `
    $(if ($jM1.ContainsKey('dispatched')) { $jM1['dispatched'] } else { 'n/a' }), $MountDispatchedExpect, $j4.Detail)
if (-not $ex4.Ok) { $d4 = $d4 + '; missing line: ' + (@($ex4.Missing) -join ' | ') }
if (-not $c4dispatch) { $d4 = $d4 + '; HINT: dispatched 口径错（P8b-4a 起 attach 写经 storeSet 发 BLOCK2）' }

# ---- 断言 5：sample 坐标复算 a == 65 / 20805 / 524287
$c5ok = ($coM1.Count -eq 3)
$packParts = New-Object System.Collections.Generic.List[string]
for ($i = 0; $i -lt 3; $i++) {
    if ($i -ge $coM1.Count) {
        $c5ok = $false
        $packParts.Add(('k{0}=MISSING' -f $i))
        continue
    }
    $c = $coM1[$i]
    $a = Pack-A -x $c.x -y $c.y -z $c.z
    $ok = ($a -eq $ExpA[$i])
    if (-not $ok) { $c5ok = $false }
    $packParts.Add(('k{0}: ({1},{2},{3}) -> a={4} expect {5} ok={6}' -f `
        $i, $c.x, $c.y, $c.z, $a, $ExpA[$i], $ok))
}
$p5 = $c5ok
$d5 = ($packParts -join ' | ')
if (-not $c5ok) {
    $d5 = $d5 + '; HINT: 复算 != 65/20805/524287 -> 解码位移错（x 6 位 / z 6 位 / y+64 9 位），或 sample 坐标本身错误'
}

# ---------------------------------------------------------------- 运行 #2（断言 6：确定性）
Write-P8b3 ('run: ' + $MountArgs + '   (mount emit #2, determinism)')
$rM2 = Invoke-HostRun -Arguments $MountArgs -OutKey 'run-mount2'
Write-P8b3 ('run: ' + $NonMountArgs + '   (non-mount #2, determinism)')
$rN2 = Invoke-HostRun -Arguments $NonMountArgs -OutKey 'run-nonmount2'

$tgtM1 = @(Get-TargetLines $rM1.Combined)
$tgtM2 = @(Get-TargetLines $rM2.Combined)
$tgtN1 = @(Get-TargetLines $rN1.Combined)
$tgtN2 = @(Get-TargetLines $rN2.Combined)

$c6exitM2 = (-not $rM2.TimedOut) -and ($rM2.ExitCode -eq 0)
$c6exitN2 = (-not $rN2.TimedOut) -and ($rN2.ExitCode -eq 0)
$c6countM  = ($tgtM1.Count -eq 4) -and ($tgtM2.Count -eq 4)
$c6countN  = ($tgtN1.Count -eq 4) -and ($tgtN2.Count -eq 4)
$c6sameM   = $c6countM -and [string]::Equals(($tgtM1 -join "`n"), ($tgtM2 -join "`n"), [System.StringComparison]::Ordinal)
$c6sameN   = $c6countN -and [string]::Equals(($tgtN1 -join "`n"), ($tgtN2 -join "`n"), [System.StringComparison]::Ordinal)
$p6 = $c6exitM2 -and $c6exitN2 -and $c6sameM -and $c6sameN
$d6 = ("exitM2={0}(exit {1}) exitN2={2}(exit {3}); mountLines#1={4} #2={5} same={6}; nonMountLines#1={7} #2={8} same={9}" -f `
    $c6exitM2, $rM2.ExitCode, $c6exitN2, $rN2.ExitCode, `
    $tgtM1.Count, $tgtM2.Count, $c6sameM, $tgtN1.Count, $tgtN2.Count, $c6sameN)
if (-not $c6sameM) {
    $d6 = $d6 + '; mount #1=[' + ($tgtM1 -join ' || ') + '] #2=[' + ($tgtM2 -join ' || ') + ']'
}
if (-not $c6sameN) {
    $d6 = $d6 + '; non-mount #1=[' + ($tgtN1 -join ' || ') + '] #2=[' + ($tgtN2 -join ' || ') + ']'
}
if (-not $c6sameM -or -not $c6sameN) {
    $d6 = $d6 + '; HINT: 目标行两次不一致 -> BLOCK2 取样/背压截断依赖非确定状态'
}

# ---------------------------------------------------------------- 断言 7：回归 12 道门禁
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P8b3 ('regress: {0} -SkipBuild -NoRegress' -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild', '-NoRegress')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return [pscustomobject]@{
        Ok = ($r.ExitCode -eq 0) -and $text.Contains($Expect)
        ExitCode = $r.ExitCode; Expect = $Expect
    }
}

if ($NoRegress) {
    Write-P8b3 'regress skipped (-NoRegress)'
    $p7 = $true
    $d7 = 'skipped (-NoRegress)'
} else {
    $r_g1   = Test-Regress -Name 'g1'   -Script 'verify-g1.ps1'   -Expect 'RESULT: PASS (9/9'
    $r_g3a  = Test-Regress -Name 'g3a'  -Script 'verify-g3a.ps1'  -Expect 'RESULT: PASS (8/8'
    $r_p5a  = Test-Regress -Name 'p5a'  -Script 'verify-p5a.ps1'  -Expect 'RESULT: PASS (7/7'
    $r_p5b  = Test-Regress -Name 'p5b'  -Script 'verify-p5b.ps1'  -Expect 'RESULT: PASS (8/8'
    $r_p6a  = Test-Regress -Name 'p6a'  -Script 'verify-p6a.ps1'  -Expect 'RESULT: PASS (7/7'
    $r_p6b  = Test-Regress -Name 'p6b'  -Script 'verify-p6b.ps1'  -Expect 'RESULT: PASS (8/8'
    $r_p6c  = Test-Regress -Name 'p6c'  -Script 'verify-p6c.ps1'  -Expect 'RESULT: PASS (7/7'
    $r_p6d  = Test-Regress -Name 'p6d'  -Script 'verify-p6d.ps1'  -Expect 'RESULT: PASS (7/7'
    $r_p7c  = Test-Regress -Name 'p7c'  -Script 'verify-p7c.ps1'  -Expect 'RESULT: PASS (8/8'
    $r_p8a  = Test-Regress -Name 'p8a'  -Script 'verify-p8a.ps1'  -Expect 'RESULT: PASS (8/8'
    $r_p8b  = Test-Regress -Name 'p8b'  -Script 'verify-p8b.ps1'  -Expect 'RESULT: PASS (6/6'
    $r_p8b2 = Test-Regress -Name 'p8b2' -Script 'verify-p8b2.ps1' -Expect 'RESULT: PASS (7/7'
    $p7 = $r_g1.Ok -and $r_g3a.Ok -and $r_p5a.Ok -and $r_p5b.Ok -and $r_p6a.Ok -and $r_p6b.Ok -and `
          $r_p6c.Ok -and $r_p6d.Ok -and $r_p7c.Ok -and $r_p8a.Ok -and $r_p8b.Ok -and $r_p8b2.Ok
    $d7 = ('g1 9/9={0}(exit {1}) g3a 8/8={2}(exit {3}) p5a 7/7={4}(exit {5}) p5b 8/8={6}(exit {7}) ' +
           'p6a 7/7={8}(exit {9}) p6b 8/8={10}(exit {11}) p6c 7/7={12}(exit {13}) p6d 7/7={14}(exit {15}) ' +
           'p7c 8/8={16}(exit {17}) p8a 8/8={18}(exit {19}) p8b 6/6={20}(exit {21}) p8b2 7/7={22}(exit {23})') -f `
        $r_g1.Ok, $r_g1.ExitCode, $r_g3a.Ok, $r_g3a.ExitCode, $r_p5a.Ok, $r_p5a.ExitCode, `
        $r_p5b.Ok, $r_p5b.ExitCode, $r_p6a.Ok, $r_p6a.ExitCode, $r_p6b.Ok, $r_p6b.ExitCode, `
        $r_p6c.Ok, $r_p6c.ExitCode, $r_p6d.Ok, $r_p6d.ExitCode, $r_p7c.Ok, $r_p7c.ExitCode, `
        $r_p8a.Ok, $r_p8a.ExitCode, $r_p8b.Ok, $r_p8b.ExitCode, $r_p8b2.Ok, $r_p8b2.ExitCode
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'          $p1 $d1 @('build-native', 'build-java-rt')
Add-Check 2 'nonmount'       $p2 $d2 @('run-nonmount1')
Add-Check 3 'mount-events2'  $p3 $d3 @('run-mount1')
Add-Check 4 'mount-dispatch' $p4 $d4 @('run-mount1')
Add-Check 5 'repack'         $p5 $d5 @('run-mount1')
Add-Check 6 'determinism'    $p6 $d6 @('run-mount1', 'run-mount2', 'run-nonmount1', 'run-nonmount2')
Add-Check 7 'regression'     $p7 $d7 @('verify-g1', 'verify-g3a', 'verify-p5a', 'verify-p5b', `
    'verify-p6a', 'verify-p6b', 'verify-p6c', 'verify-p6d', 'verify-p7c', 'verify-p8a', 'verify-p8b', 'verify-p8b2')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P8b3 ('{0}/{1} {2,-14} {3}' -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ('{0:N1}s' -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-Host ('RESULT: PASS ({0}/{1}, {2})' -f $passed, $total, $totalStr)
    exit 0
}

Write-Host ('RESULT: FAIL ({0}/{1}, {2})' -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P8b3 ('GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s' -f $elapsedSec, $MaxTotalSec)
}
Write-P8b3 '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P8b3 ('missing artifact: {0}' -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P8b3 ('MISS  {0}. {1}  ({2})' -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P8b3 ('--- last 40 lines: {0} ---' -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P8b3 '| <no output>' }
        foreach ($l in $tail) { Write-P8b3 ('| ' + $l) }
    }
}

exit 1