#Requires -Version 5.1
# ============================================================
#  P8b-2 自动验收脚本（store 事件 emit + 打包反解 + set 行为不变 + 确定性）
#
#  依据：tools/verify/p8b2-spec.md
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本对 fixtures/** 只读，绝不写入）
#
#  被测挂载运行（stdout+stderr 合并后按行断言）：
#    E) mcchajian_host.exe --store-attach "fixtures\world-20261209\region"
#                          --store-area 4 --store-emit 5 --fast
#         [storeemit] committed=3
#         [storeemit] ev k=0 type=3 a=65     b=85 reserved=85
#         [storeemit] ev k=1 type=3 a=20805  b=10 reserved=0
#         [storeemit] ev k=2 type=3 a=524287 b=7  reserved=0
#
#  打包公式反解（a 是 x/z/y 的位打包产物）：
#    x = a & 63
#    z = (a >> 6) & 63
#    y = ((a >> 12) & 511) - 64
#  三条事件的 a 反解后必须落在 seeds： (1,-64,1) (5,-59,5) (63,63,63)。
#
#  --store-set 关键行为（与 P8b-1 一致，复用 verify-p8b 的三条）：
#    R0 基线      --store-load <fx> --store-area 4 --store-hash
#         [storehash] fnv=0x054AFADE1715A722   <- 冻结基线
#    R1 写入      --store-set 5 -59 5 10 + 装载 + hash
#         [storehash] must != 基线（写落地）
#    R2 越界      --store-set 5 320 5 10 + 装载 + hash
#         [storehash] must == 基线（未写、未分配）
#
#  断言（7 条）：
#    1 build        build-native exit=0（-SkipBuild 时判 exe 存在）
#    2 committed    E 运行 exit=0 且 `[storeemit] committed=3` 逐字 + 字段
#    3 ev-lines     三条 `[storeemit] ev` 行逐字：type=3；
#                   a=65/20805/524287；b=85/10/7；reserved=85/0/0
#    4 unpack       由 a 反解 x/z/y，与 seeds (1,-64,1)/(5,-59,5)/(63,63,63) 一致
#    5 store-set    baseline 哈希 0x054AFADE1715A722；写入后哈希变化；越界后哈希回基线
#    6 determinism  两次 emit 运行目标行（[storeemit] committed + 三条 ev）逐字一致
#    7 regression   p8b 6/6、p8a 8/8、p3a 7/7、p3b 8/8、p3c 7/7、p4a 9/9（-SkipBuild -NoRegress）
#
#  输出：[P8b2] n/7 <名称> PASS/FAIL，末行 RESULT: PASS (7/7, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印断言/命令 + 相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b2.ps1
#    powershell ... -File scripts/verify-p8b2.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p8b2.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 400
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [int]$TimeoutSec = 300,
    [double]$MaxTotalSec = 400.0,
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

$ExeRel = 'build/native/msvc-x64-debug/mcchajian_host.exe'
$Exe    = Join-Path $Root $ExeRel

# ---------------------------------------------------------------- 冻结基线与常量
$FixtureArg = 'fixtures\world-20261209\region'
$AreaArg    = '4'

# emit 挂载运行参数串（工作目录已 Set-Location 到仓库根；fixture 只读、相对路径）
$EmitArgs = '--store-attach "' + $FixtureArg + '" --store-area ' + $AreaArg + ' --store-emit 5 --fast'

# 基线哈希：fixture 未改动 且 store 布局未改动时必须逐字如此
$BaselineHashExpected = '054AFADE1715A722'

# 逐字冻结行
$CommittedLine = '[storeemit] committed=3'
$EmitLines = @(
    '[storeemit] ev k=0 type=3 a=65 b=85 reserved=85',
    '[storeemit] ev k=1 type=3 a=20805 b=10 reserved=0',
    '[storeemit] ev k=2 type=3 a=524287 b=7 reserved=0'
)

# 三条事件的期望字段（断言 3）与 seeds（断言 4，由 a 反解后比对）
$ExpType     = @(3, 3, 3)
$ExpA        = @(65, 20805, 524287)
$ExpB        = @(85, 10, 7)
$ExpReserved = @(85, 0, 0)
$SeedX       = @(1, 5, 63)
$SeedY       = @(-64, -59, 63)
$SeedZ       = @(1, 5, 63)

# store-set 关键行为（契约 store-set-v1 §3 写死）
$SetX = 5; $SetY = -59; $SetZ = 5; $SetState = 10
$OobY = 320

$BaselineHashLine = '[storehash] fnv=0x054AFADE1715A722'
$WriteSetLine     = '[storeset] x=5 y=-59 z=5 state=10 ok=1 readback=10'
$OobSetLine       = '[storeset] x=5 y=320 z=5 state=10 ok=0 readback=0'

# 正则（本文件所有 .ps1 字符串字面量按原样进 .NET 正则）
$CommittedRe = '^\[storeemit\]\s+committed=(\d+)\s*$'
$EmitEvRe    = '^\[storeemit\]\s+ev\s+k=(\d+)\s+type=(\d+)\s+a=(\d+)\s+b=(\d+)\s+reserved=(\d+)\s*$'
$StoreSetRe  = '^\[storeset\]\s+x=(-?\d+)\s+y=(-?\d+)\s+z=(-?\d+)\s+state=(\d+)\s+ok=(\d+)\s+readback=(-?\d+)\s*$'
$StoreHashRe = '^\[storehash\]\s+fnv=0x([0-9A-Fa-f]{16})\s*$'

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

# ---------------------------------------------------------------- 断言辅助
function Write-P8b2 {
    param([string]$Msg)
    Write-Host ('[P8b2] ' + $Msg)
}

function Set-CmdOut {
    param([string]$Key, [string[]]$Lines)
    $script:CmdOut[$Key] = @($Lines | Where-Object { $null -ne $_ } | ForEach-Object { [string]$_ })
}

# 构造 store-set 运行参数串：$SetPart 为空 => 纯基线；否则前置 --store-set <x> <y> <z> <state>
function Get-StoreArgs {
    param([string]$SetPart)
    $base = '--store-load ' + $FixtureArg + ' --store-area ' + $AreaArg
    if ([string]::IsNullOrEmpty($SetPart)) {
        return $base + ' --store-hash'
    }
    return '--store-set ' + $SetPart + ' ' + $base + ' --store-hash'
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

# 解析 [storeset] 行（x/y/z/state/ok/readback），失败返回 $null
function Get-StoreSet {
    param([string]$Line)
    if ([string]::IsNullOrWhiteSpace($Line)) { return $null }
    $m = [regex]::Match($Line.TrimEnd(), $StoreSetRe)
    if (-not $m.Success) { return $null }
    return [pscustomobject]@{
        x        = [int]$m.Groups[1].Value
        y        = [int]$m.Groups[2].Value
        z        = [int]$m.Groups[3].Value
        state    = [int]$m.Groups[4].Value
        ok       = [int]$m.Groups[5].Value
        readback = [int]$m.Groups[6].Value
    }
}

# 从合并输出抽 [storehash] 的 16 位十六进制（统一大写便于 Ordinal 比较），失败返回 ''
function Get-StoreHashHex {
    param([string]$Text)
    $line = Get-FirstLine $Text $StoreHashRe
    if ($line -eq '') { return '' }
    $m = [regex]::Match($line, $StoreHashRe)
    if (-not $m.Success) { return '' }
    return $m.Groups[1].Value.ToUpperInvariant()
}

# 两个哈希串是否相等（Ordinal，空串一律不相等）
function Test-HashEqual {
    param([string]$A, [string]$B)
    if ([string]::IsNullOrEmpty($A) -or [string]::IsNullOrEmpty($B)) { return $false }
    return [string]::Equals($A, $B, [System.StringComparison]::Ordinal)
}

# 抽取所有 [storeemit] 起始的行（保持原顺序）
function Get-EmitLines {
    param([string]$Text)
    $res = New-Object System.Collections.Generic.List[string]
    foreach ($ln in ($Text -split "`r?`n")) {
        $s = ([string]$ln).TrimEnd("`r")
        if ($s -match '^\[storeemit\]') { $res.Add($s) }
    }
    return $res.ToArray()
}

# 解析三条 [storeemit] ev 行，按 k 顺序返回对象数组（type/a/b/reserved）
function Get-EmitEvents {
    param([string]$Text)
    $evs = New-Object System.Collections.Generic.List[object]
    foreach ($ln in ($Text -split "`r?`n")) {
        $s = ([string]$ln).TrimEnd("`r")
        $m = [regex]::Match($s, $EmitEvRe)
        if ($m.Success) {
            $evs.Add([pscustomobject]@{
                k        = [int]$m.Groups[1].Value
                type     = [int]$m.Groups[2].Value
                a        = [long]$m.Groups[3].Value
                b        = [long]$m.Groups[4].Value
                reserved = [long]$m.Groups[5].Value
            })
        }
    }
    return $evs.ToArray()
}

# 从 [storeemit] committed 行解析数量，失败返回 -1
function Get-EmitCommitted {
    param([string]$Text)
    $line = Get-FirstLine $Text $CommittedRe
    if ($line -eq '') { return -1 }
    $m = [regex]::Match($line.TrimEnd(), $CommittedRe)
    if (-not $m.Success) { return -1 }
    return [int]$m.Groups[1].Value
}

# 打包公式反解：a -> (x, z, y)
function Unpack-A {
    param([long]$a)
    $x = $a -band 63
    $z = ($a -shr 6) -band 63
    $y = (($a -shr 12) -band 511) - 64
    return [pscustomobject]@{ x = [int]$x; z = [int]$z; y = [int]$y }
}

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P8b2 ('bom: ensure-bom.sh exit={0}' -f $LASTEXITCODE)
} else {
    Write-P8b2 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P8b2 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P8b2 ('build: build-native exit={0}' -f $bn.ExitCode)

    $hasExe = Test-Path $Exe
    $p1 = ($bn.ExitCode -eq 0) -and $hasExe
    $d1 = ('build-native exit={0}; {1} present={2}' -f $bn.ExitCode, $ExeRel, $hasExe)
} else {
    $hasExe = Test-Path $Exe
    $p1 = $hasExe
    $d1 = ('skipped(-SkipBuild); {0} present={1}' -f $ExeRel, $hasExe)
}

# ---------------------------------------------------------------- emit 运行（E1 / E2）
Write-P8b2 ('run: ' + $EmitArgs + '   (emit #1)')
$rE1 = Invoke-HostRun -Arguments $EmitArgs -OutKey 'run-emit1'

# ---------------------------------------------------------------- 断言 2：committed=3
$c2exit    = (-not $rE1.TimedOut) -and ($rE1.ExitCode -eq 0)
$c2line    = Get-FirstLine $rE1.Combined $CommittedRe
$c2committed = Get-EmitCommitted $rE1.Combined
$ex2       = Test-ExactLines -Text $rE1.Combined -Expected @($CommittedLine)
$p2 = $c2exit -and $ex2.Ok -and ($c2committed -eq 3)
$d2 = ("exitOk={0}(exit {1}); committedLine='{2}' present={3}; parsed={4} expect=3" -f `
    $c2exit, $rE1.ExitCode, $c2line, $ex2.Ok, $c2committed)
if (-not $ex2.Ok) { $d2 = $d2 + '; missing line: ' + (@($ex2.Missing) -join ' | ') }
if ($c2committed -ne 3) { $d2 = $d2 + '; HINT: committed!=3 -> 覆盖层背压或 set 过滤' }

# ---------------------------------------------------------------- 断言 3：三条 ev 行逐字 + 字段
$events1  = Get-EmitEvents $rE1.Combined
$ex3      = Test-ExactLines -Text $rE1.Combined -Expected $EmitLines
$c3count  = ($events1.Count -eq 3)
$c3fields = $true
$detailParts = New-Object System.Collections.Generic.List[string]
for ($i = 0; $i -lt 3; $i++) {
    if ($i -ge $events1.Count) {
        $c3fields = $false
        $detailParts.Add(('k{0}=MISSING' -f $i))
        continue
    }
    $ev = $events1[$i]
    $ok = ($ev.k -eq $i) -and ($ev.type -eq $ExpType[$i]) -and ($ev.a -eq $ExpA[$i]) -and `
          ($ev.b -eq $ExpB[$i]) -and ($ev.reserved -eq $ExpReserved[$i])
    if (-not $ok) { $c3fields = $false }
    $detailParts.Add(('k{0}: k={1} type={2} a={3} b={4} reserved={5} ok={6}' -f `
        $i, $ev.k, $ev.type, $ev.a, $ev.b, $ev.reserved, $ok))
}
$p3 = $ex3.Ok -and $c3count -and $c3fields
$d3 = ('exact={0} count={1}; {2}' -f $ex3.Ok, $events1.Count, ($detailParts -join ' | '))
if (-not $ex3.Ok) { $d3 = $d3 + '; missing line: ' + (@($ex3.Missing) -join ' | ') }
if (-not $c3fields) {
    $d3 = $d3 + '; HINT: a 值不对 -> 打包位移错(x 6 位 / z 6 位 / y+64 9 位)；reserved 全 0 -> mc_bridge_push_event 丢了 reserved 透传'
}

# ---------------------------------------------------------------- 断言 4：打包反解
$c4ok = ($events1.Count -ge 3)
$unpackParts = New-Object System.Collections.Generic.List[string]
for ($i = 0; $i -lt 3; $i++) {
    if ($i -ge $events1.Count) {
        $c4ok = $false
        $unpackParts.Add(('k{0}=MISSING' -f $i))
        continue
    }
    $u = Unpack-A $events1[$i].a
    $ok = ($u.x -eq $SeedX[$i]) -and ($u.y -eq $SeedY[$i]) -and ($u.z -eq $SeedZ[$i])
    if (-not $ok) { $c4ok = $false }
    $unpackParts.Add(('k{0}: a={1} -> ({2},{3},{4}) expect ({5},{6},{7}) ok={8}' -f `
        $i, $events1[$i].a, $u.x, $u.y, $u.z, $SeedX[$i], $SeedY[$i], $SeedZ[$i], $ok))
}
$p4 = $c4ok
$d4 = ($unpackParts -join ' | ')
if (-not $c4ok) { $d4 = $d4 + '; HINT: a 反解与 seeds 不符 -> 打包位移错(x 6 位 / z 6 位 / y+64 9 位)' }

# ---------------------------------------------------------------- 断言 5：--store-set 关键行为
$BaselineArgs = Get-StoreArgs ''
$WriteArgs    = Get-StoreArgs ('{0} {1} {2} {3}' -f $SetX, $SetY, $SetZ, $SetState)
$OobArgs      = Get-StoreArgs ('{0} {1} {2} {3}' -f $SetX, $OobY, $SetZ, $SetState)

Write-P8b2 ('run: ' + $BaselineArgs + '   (baseline)')
$rB = Invoke-HostRun -Arguments $BaselineArgs -OutKey 'run-baseline'
Write-P8b2 ('run: ' + $WriteArgs + '   (write state=10)')
$rW = Invoke-HostRun -Arguments $WriteArgs -OutKey 'run-write'
Write-P8b2 ('run: ' + $OobArgs + '   (out-of-bounds y=320)')
$rO = Invoke-HostRun -Arguments $OobArgs -OutKey 'run-oob'

$hash0 = Get-StoreHashHex $rB.Combined
$hashW = Get-StoreHashHex $rW.Combined
$hashO = Get-StoreHashHex $rO.Combined

$c5exit = ((-not $rB.TimedOut) -and ($rB.ExitCode -eq 0)) -and `
          ((-not $rW.TimedOut) -and ($rW.ExitCode -eq 0)) -and `
          ((-not $rO.TimedOut) -and ($rO.ExitCode -eq 0))
$ex5base = Test-ExactLines -Text $rB.Combined -Expected @($BaselineHashLine)
$c5base  = Test-HashEqual $hash0 $BaselineHashExpected
$c5writeChanged = ($hashW -ne '') -and ($hash0 -ne '') -and (-not (Test-HashEqual $hashW $hash0))
$c5oobSame = Test-HashEqual $hashO $hash0
# 同时复核 storeset 语义（写 ok=1 readback=10；越界 ok=0 readback=0）
$wsLine = Get-FirstLine $rW.Combined $StoreSetRe
$wsObj  = Get-StoreSet $wsLine
$osLine = Get-FirstLine $rO.Combined $StoreSetRe
$osObj  = Get-StoreSet $osLine
$c5ws = ($null -ne $wsObj) -and ($wsObj.ok -eq 1) -and ($wsObj.readback -eq $SetState)
$c5os = ($null -ne $osObj) -and ($osObj.ok -eq 0) -and ($osObj.readback -eq 0)
$p5 = $c5exit -and $ex5base.Ok -and $c5base -and $c5writeChanged -and $c5oobSame -and $c5ws -and $c5os
$d5 = ("exitOk={0}; baseline={1}(expect 0x{2}) match={3}; write={4} changed={5}; oob={6} backToBaseline={7}; writeSet ok={8} readback={9}; oobSet ok={10} readback={11}" -f `
    $c5exit, $(if ($hash0 -ne '') { '0x' + $hash0 } else { 'n/a' }), $BaselineHashExpected, $c5base, `
    $(if ($hashW -ne '') { '0x' + $hashW } else { 'n/a' }), $c5writeChanged, `
    $(if ($hashO -ne '') { '0x' + $hashO } else { 'n/a' }), $c5oobSame, `
    $(if ($null -ne $wsObj) { $wsObj.ok } else { 'n/a' }), $(if ($null -ne $wsObj) { $wsObj.readback } else { 'n/a' }), `
    $(if ($null -ne $osObj) { $osObj.ok } else { 'n/a' }), $(if ($null -ne $osObj) { $osObj.readback } else { 'n/a' }))
if (-not $ex5base.Ok) { $d5 = $d5 + '; missing line: ' + (@($ex5base.Missing) -join ' | ') }
if (-not $c5writeChanged) { $d5 = $d5 + '; HINT: --store-set 写入后哈希未变 -> 覆盖层提交未生效' }
if (-not $c5oobSame) { $d5 = $d5 + '; HINT: 越界后哈希未回基线 -> 边界判定缺失或写落地' }

# ---------------------------------------------------------------- 断言 6：确定性（两次 emit 目标行一致）
Write-P8b2 ('run: ' + $EmitArgs + '   (emit #2, determinism)')
$rE2 = Invoke-HostRun -Arguments $EmitArgs -OutKey 'run-emit2'

$emit1 = @(Get-EmitLines $rE1.Combined)
$emit2 = @(Get-EmitLines $rE2.Combined)
$c6exit2 = (-not $rE2.TimedOut) -and ($rE2.ExitCode -eq 0)
$c6count = ($emit1.Count -eq 4) -and ($emit2.Count -eq 4)
$c6same  = $c6count -and ([string]::Equals(($emit1 -join "`n"), ($emit2 -join "`n"), [System.StringComparison]::Ordinal))
# 目标三条 ev 行两次都应逐字出现
$ex6a = Test-ExactLines -Text $rE1.Combined -Expected $EmitLines
$ex6b = Test-ExactLines -Text $rE2.Combined -Expected $EmitLines
$p6 = $c6exit2 -and $c6same -and $ex6a.Ok -and $ex6b.Ok
$d6 = ("exit2Ok={0}; lines#1={1} lines#2={2} both4={3} identical={4}; evlines#1={5} evlines#2={6}" -f `
    $c6exit2, $emit1.Count, $emit2.Count, $c6count, $c6same, $ex6a.Ok, $ex6b.Ok)
if (-not $c6same) {
    $d6 = $d6 + '; #1=[' + ($emit1 -join ' || ') + '] #2=[' + ($emit2 -join ' || ') + ']'
}

# ---------------------------------------------------------------- 断言 7：回归 p8b/p8a/p3a/p3b/p3c/p4a
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P8b2 ('regress: {0} -SkipBuild -NoRegress' -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild', '-NoRegress')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return [pscustomobject]@{ Ok = $text.Contains($Expect); ExitCode = $r.ExitCode; Expect = $Expect }
}

if ($NoRegress) {
    Write-P8b2 'regress skipped (-NoRegress)'
    $p7 = $true
    $d7 = 'skipped (-NoRegress)'
} else {
    $r_p8b = Test-Regress -Name 'p8b' -Script 'verify-p8b.ps1' -Expect 'RESULT: PASS (6/6'
    $r_p8a = Test-Regress -Name 'p8a' -Script 'verify-p8a.ps1' -Expect 'RESULT: PASS (8/8'
    $r_p3a = Test-Regress -Name 'p3a' -Script 'verify-p3a.ps1' -Expect 'RESULT: PASS (7/7'
    $r_p3b = Test-Regress -Name 'p3b' -Script 'verify-p3b.ps1' -Expect 'RESULT: PASS (8/8'
    $r_p3c = Test-Regress -Name 'p3c' -Script 'verify-p3c.ps1' -Expect 'RESULT: PASS (7/7'
    $r_p4a = Test-Regress -Name 'p4a' -Script 'verify-p4a.ps1' -Expect 'RESULT: PASS (9/9'
    $p7 = $r_p8b.Ok -and $r_p8a.Ok -and $r_p3a.Ok -and $r_p3b.Ok -and $r_p3c.Ok -and $r_p4a.Ok
    $d7 = ('p8b 6/6={0}(exit {1}) p8a 8/8={2}(exit {3}) p3a 7/7={4}(exit {5}) p3b 8/8={6}(exit {7}) p3c 7/7={8}(exit {9}) p4a 9/9={10}(exit {11})' -f `
        $r_p8b.Ok, $r_p8b.ExitCode, $r_p8a.Ok, $r_p8a.ExitCode, $r_p3a.Ok, $r_p3a.ExitCode, `
        $r_p3b.Ok, $r_p3b.ExitCode, $r_p3c.Ok, $r_p3c.ExitCode, $r_p4a.Ok, $r_p4a.ExitCode)
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'       $p1 $d1 @('build-native')
Add-Check 2 'committed'   $p2 $d2 @('run-emit1')
Add-Check 3 'ev-lines'    $p3 $d3 @('run-emit1')
Add-Check 4 'unpack'      $p4 $d4 @('run-emit1')
Add-Check 5 'store-set'   $p5 $d5 @('run-baseline', 'run-write', 'run-oob')
Add-Check 6 'determinism' $p6 $d6 @('run-emit1', 'run-emit2')
Add-Check 7 'regression'  $p7 $d7 @('verify-p8b', 'verify-p8a', 'verify-p3a', 'verify-p3b', 'verify-p3c', 'verify-p4a')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P8b2 ('{0}/{1} {2,-12} {3}' -f $c.Idx, $total, $c.Name, $status)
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
    Write-P8b2 ('GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s' -f $elapsedSec, $MaxTotalSec)
}
Write-P8b2 '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P8b2 ('missing artifact: {0}' -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P8b2 ('MISS  {0}. {1}  ({2})' -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P8b2 ('--- last 40 lines: {0} ---' -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P8b2 '| <no output>' }
        foreach ($l in $tail) { Write-P8b2 ('| ' + $l) }
    }
}

exit 1
