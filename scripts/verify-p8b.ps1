#Requires -Version 5.1
# ============================================================
#  P8b-1 自动验收脚本（C++ store 内存写入 + 读回 + 哈希自证）
#
#  依据：tools/verify/p8b-spec.md
#  契约：docs/contracts/store-set-v1.md §3
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本对 fixtures/** 只读，绝不写入）
#
#  四条被测运行（stdout+stderr 合并后按行断言）：所有运行都从同一 fixture
#  "装载一份全新鲜 store" 起步，因此 [storehash] 是否变化 == 内存树是否被写动。
#
#    R0 基线      mcchajian_host.exe --store-load <fx> --store-area 4 --store-hash
#         [store] chunks=16 sections=16 bytes=131072 blocks=20606 unresolved=0 chunks_with_data=16 sections_used=16
#         [storehash] fnv=0x054AFADE1715A722
#    R1 写入      --store-set 5 -59 5 10 --store-load <fx> --store-area 4 --store-hash
#         [storeset] x=5 y=-59 z=5 state=10 ok=1 readback=10
#         [storehash] fnv=0xE8C3DFB4E3901D24        <- 必须 != 基线（写落地）
#    R2 越界      --store-set 5 320 5 10 ...
#         [storeset] x=5 y=320 z=5 state=10 ok=0 readback=0
#         [storehash] fnv=0x054AFADE1715A722        <- 必须 == 基线（一格未写）
#    R3 写回空气  --store-set 5 -59 5 0 ...
#         [storeset] x=5 y=-59 z=5 state=0 ok=1 readback=0
#         [storehash] fnv=0x054AFADE1715A722        <- 必须 == 基线（state=0 不分配段）
#
#  关键实现事实（native/src/host/main.cpp）：`--store-set` 只在
#  `if (!opt.store_load.empty())` 分支内执行 —— 每条写入运行都必须带
#  --store-load/--store-area，否则既不装载也不写（会退化成"空 store 哈希"而假绿）。
#
#  断言（6 条）：
#    1 build       build-native exit=0（-SkipBuild 时判 exe 存在）
#    2 baseline    基线装载：exit=0、`[store] chunks=16 sections=<16>`、
#                  `[storehash] fnv=0x054AFADE1715A722` 逐字 + 字段；
#                  且哈希 != FNV offset basis（防止"根本没装载"的空 store）
#    3 write       (5,-59,5)=10：`[storeset] ... ok=1 readback=10` 逐字 + 字段
#                  （x/y/z/state/ok/readback 全字段），且哈希 != 基线
#    4 bounds      越界 y=320：`[storeset] ... ok=0 readback=0` 逐字 + 字段，
#                  且哈希 == 基线（未写、未分配）
#    5 idempotent  写回空气 state=0：`ok=1 readback=0` 逐字 + 字段，且哈希 == 基线
#                  （0 值语义等价空气 ⇒ 不得分配段、不得污染分配统计或落错偏移）
#    6 regression  p3a 7/7、p3b 8/8、p3c 7/7、p4a 9/9、p8a 8/8（均 -SkipBuild -NoRegress）
#
#  输出：[P8b] n/6 <名称> PASS/FAIL，末行 RESULT: PASS (6/6, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印断言/命令 + 相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b.ps1
#    powershell ... -File scripts/verify-p8b.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p8b.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 400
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

# ---------------------------------------------------------------- 冻结基线
# fixture 与区域尺寸以相对路径传给宿主（工作目录已 Set-Location 到仓库根）
$FixtureArg = 'fixtures\world-20261209\region'
$AreaArg    = '4'

# 基线哈希：fixture 未改动 且 store 布局未改动时必须逐字如此
$BaselineHashExpected = '054AFADE1715A722'
# 写入 state=10 后的哈希（团队实测冻结值）：只作信息项，门禁只要求 != 基线
$WrittenHashFrozen    = 'E8C3DFB4E3901D24'
# FNV-1a64 offset basis 即"空 store"哈希：基线落在此值说明 fixture 根本没装载
$FnvOffsetBasis       = 'CBF29CE484222325'

# 写入坐标（契约 store-set-v1 §3 写死；超平坦地表 y=-60 为草，y=-59 起为空气）
$SetX     = 5
$SetY     = -59
$SetZ     = 5
$SetState = 10
$OobY     = 320        # y 域 [-64,319] 的紧邻越界值
$AirState = 0          # 空气：写回 0 必须是 no-op

$LoadChunksExpected = 16

# 逐字冻结行
$BaselineHashLine = '[storehash] fnv=0x054AFADE1715A722'
$WriteSetLine     = '[storeset] x=5 y=-59 z=5 state=10 ok=1 readback=10'
$OobSetLine       = '[storeset] x=5 y=320 z=5 state=10 ok=0 readback=0'
$AirSetLine       = '[storeset] x=5 y=-59 z=5 state=0 ok=1 readback=0'

# 正则（本文件所有 .ps1 字符串字面量按原样进 .NET 正则）
# 第13轮：`[store]` 行末尾追加了 chunks_with_data / sections_used（统计诚实化），故正则允许可选后缀
$StoreLoadRe = '^\[store\]\s+chunks=(\d+)\s+sections=(\d+)\s+bytes=(\d+)\s+blocks=(\d+)\s+unresolved=(\d+)(?:\s+chunks_with_data=\d+\s+sections_used=\d+)?\s*$'
$StoreSetRe  = '^\[storeset\]\s+x=(-?\d+)\s+y=(-?\d+)\s+z=(-?\d+)\s+state=(\d+)\s+ok=(\d+)\s+readback=(-?\d+)\s*$'
$StoreHashRe = '^\[storehash\]\s+fnv=0x([0-9A-Fa-f]{16})\s*$'

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

# ---------------------------------------------------------------- 断言辅助
function Write-P8b {
    param([string]$Msg)
    Write-Host ('[P8b] ' + $Msg)
}

function Set-CmdOut {
    param([string]$Key, [string[]]$Lines)
    $script:CmdOut[$Key] = @($Lines | Where-Object { $null -ne $_ } | ForEach-Object { [string]$_ })
}

# 构造宿主参数串：$SetPart 为空 => 纯基线；否则前置 --store-set <x> <y> <z> <state>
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

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P8b ('bom: ensure-bom.sh exit={0}' -f $LASTEXITCODE)
} else {
    Write-P8b 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P8b 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P8b ('build: build-native exit={0}' -f $bn.ExitCode)

    $hasExe = Test-Path $Exe
    $p1 = ($bn.ExitCode -eq 0) -and $hasExe
    $d1 = ('build-native exit={0}; {1} present={2}' -f $bn.ExitCode, $ExeRel, $hasExe)
} else {
    $hasExe = Test-Path $Exe
    $p1 = $hasExe
    $d1 = ('skipped(-SkipBuild); {0} present={1}' -f $ExeRel, $hasExe)
}

# ---------------------------------------------------------------- 四条运行
$BaselineArgs = Get-StoreArgs ''
$WriteArgs    = Get-StoreArgs ('{0} {1} {2} {3}' -f $SetX, $SetY, $SetZ, $SetState)
$OobArgs      = Get-StoreArgs ('{0} {1} {2} {3}' -f $SetX, $OobY, $SetZ, $SetState)
$AirArgs      = Get-StoreArgs ('{0} {1} {2} {3}' -f $SetX, $SetY, $SetZ, $AirState)

Write-P8b ('run: ' + $BaselineArgs + '   (baseline)')
$r0 = Invoke-HostRun -Arguments $BaselineArgs -OutKey 'run-baseline'

Write-P8b ('run: ' + $WriteArgs + '   (write state=10)')
$r1 = Invoke-HostRun -Arguments $WriteArgs -OutKey 'run-write'

Write-P8b ('run: ' + $OobArgs + '   (out-of-bounds y=320)')
$r2 = Invoke-HostRun -Arguments $OobArgs -OutKey 'run-oob'

Write-P8b ('run: ' + $AirArgs + '   (write-back air state=0)')
$r3 = Invoke-HostRun -Arguments $AirArgs -OutKey 'run-air'

# 基线哈希：后续三条断言都以它为参照
$hash0 = Get-StoreHashHex $r0.Combined

# ---------------------------------------------------------------- 断言 2：基线哈希
$c2exit = (-not $r0.TimedOut) -and ($r0.ExitCode -eq 0)
$ldLine0 = Get-FirstLine $r0.Combined $StoreLoadRe
$ldM0    = [regex]::Match(([string]$ldLine0).TrimEnd(), $StoreLoadRe)
$c2load  = $ldM0.Success -and ([int]$ldM0.Groups[1].Value -eq $LoadChunksExpected) -and `
           ([int]$ldM0.Groups[2].Value -eq $LoadChunksExpected)
$ex2     = Test-ExactLines -Text $r0.Combined -Expected @($BaselineHashLine)
$c2hash  = Test-HashEqual $hash0 $BaselineHashExpected
$c2notEmpty = -not (Test-HashEqual $hash0 $FnvOffsetBasis)
$p2 = $c2exit -and $ex2.Ok -and $c2load -and $c2hash -and $c2notEmpty
$d2 = ("exitOk={0}(exit {1}) hash={2} expected={3} hashOk={4}; loadLine present={5} chunks/sections={6}/{7}; notEmptyStore={8}" -f `
    $c2exit, $r0.ExitCode, $(if ($hash0 -ne '') { '0x' + $hash0 } else { 'n/a' }), `
    ('0x' + $BaselineHashExpected), $c2hash, $c2load, `
    $(if ($ldM0.Success) { $ldM0.Groups[1].Value } else { 'n/a' }), `
    $(if ($ldM0.Success) { $ldM0.Groups[2].Value } else { 'n/a' }), $c2notEmpty)
if (-not $ex2.Ok) { $d2 = $d2 + '; missing line: ' + (@($ex2.Missing) -join ' | ') }
if (-not $c2hash) { $d2 = $d2 + '; HINT: baseline 变了 -> 有人改了 store 布局或 fixture（先查 native/src/bridge/store.cpp 与 fixtures/world-20261209）' }

# ---------------------------------------------------------------- 断言 3：写入落地 + 哈希变化
$c3exit = (-not $r1.TimedOut) -and ($r1.ExitCode -eq 0)
$ssLine1 = Get-FirstLine $r1.Combined $StoreSetRe
$ss1     = Get-StoreSet $ssLine1
$ex3     = Test-ExactLines -Text $r1.Combined -Expected @($WriteSetLine)
$c3fields = ($null -ne $ss1) -and ($ss1.x -eq $SetX) -and ($ss1.y -eq $SetY) -and ($ss1.z -eq $SetZ) -and `
            ($ss1.state -eq $SetState) -and ($ss1.ok -eq 1) -and ($ss1.readback -eq $SetState)
$hash1 = Get-StoreHashHex $r1.Combined
$c3changed = ($hash1 -ne '') -and ($hash0 -ne '') -and (-not (Test-HashEqual $hash1 $hash0))
$c3frozen = Test-HashEqual $hash1 $WrittenHashFrozen
$p3 = $c3exit -and $ex3.Ok -and $c3fields -and $c3changed
$d3 = ("exitOk={0}(exit {1}); setLine='{2}' present={3}; fields={4}(x={5} y={6} z={7} state={8} ok={9} readback={10}); hash={11} baseline={12} changed={13}; frozen(0x{14}) match={15} (info only)" -f `
    $c3exit, $r1.ExitCode, $ssLine1, ($ex3.Ok -or ($null -ne $ss1)), $c3fields, `
    $(if ($null -ne $ss1) { $ss1.x } else { 'n/a' }), $(if ($null -ne $ss1) { $ss1.y } else { 'n/a' }), `
    $(if ($null -ne $ss1) { $ss1.z } else { 'n/a' }), $(if ($null -ne $ss1) { $ss1.state } else { 'n/a' }), `
    $(if ($null -ne $ss1) { $ss1.ok } else { 'n/a' }), $(if ($null -ne $ss1) { $ss1.readback } else { 'n/a' }), `
    $(if ($hash1 -ne '') { '0x' + $hash1 } else { 'n/a' }), $(if ($hash0 -ne '') { '0x' + $hash0 } else { 'n/a' }), `
    $c3changed, $WrittenHashFrozen, $c3frozen)
if (-not $ex3.Ok) { $d3 = $d3 + '; missing line: ' + (@($ex3.Missing) -join ' | ') }
if (-not $c3changed) { $d3 = $d3 + '; HINT: 写入后哈希未变 -> mc_store_set 未落地（仍在用 stub / 写到了副本）' }

# ---------------------------------------------------------------- 断言 4：越界未写（哈希回到基线）
$c4exit = (-not $r2.TimedOut) -and ($r2.ExitCode -eq 0)
$ssLine2 = Get-FirstLine $r2.Combined $StoreSetRe
$ss2     = Get-StoreSet $ssLine2
$ex4     = Test-ExactLines -Text $r2.Combined -Expected @($OobSetLine)
$c4fields = ($null -ne $ss2) -and ($ss2.x -eq $SetX) -and ($ss2.y -eq $OobY) -and ($ss2.z -eq $SetZ) -and `
            ($ss2.state -eq $SetState) -and ($ss2.ok -eq 0) -and ($ss2.readback -eq 0)
$hash2  = Get-StoreHashHex $r2.Combined
$c4same = Test-HashEqual $hash2 $hash0
$p4 = $c4exit -and $ex4.Ok -and $c4fields -and $c4same
$d4 = ("exitOk={0}(exit {1}); setLine='{2}' ok=0 fields={3}(y={4} state={5} readback={6}); hash={7} baseline={8} unchanged={9}" -f `
    $c4exit, $r2.ExitCode, $ssLine2, $c4fields, `
    $(if ($null -ne $ss2) { $ss2.y } else { 'n/a' }), $(if ($null -ne $ss2) { $ss2.state } else { 'n/a' }), `
    $(if ($null -ne $ss2) { $ss2.readback } else { 'n/a' }), `
    $(if ($hash2 -ne '') { '0x' + $hash2 } else { 'n/a' }), $(if ($hash0 -ne '') { '0x' + $hash0 } else { 'n/a' }), $c4same)
if (-not $ex4.Ok) { $d4 = $d4 + '; missing line: ' + (@($ex4.Missing) -join ' | ') }
if (($null -ne $ss2) -and ($ss2.ok -eq 1)) { $d4 = $d4 + '; HINT: 越界却 ok=1 -> 边界判定缺失（y 域应守在 [-64,319]）' }

# ---------------------------------------------------------------- 断言 5：写回空气（no-op）
$c5exit = (-not $r3.TimedOut) -and ($r3.ExitCode -eq 0)
$ssLine3 = Get-FirstLine $r3.Combined $StoreSetRe
$ss3     = Get-StoreSet $ssLine3
$ex5     = Test-ExactLines -Text $r3.Combined -Expected @($AirSetLine)
$c5fields = ($null -ne $ss3) -and ($ss3.x -eq $SetX) -and ($ss3.y -eq $SetY) -and ($ss3.z -eq $SetZ) -and `
            ($ss3.state -eq $AirState) -and ($ss3.ok -eq 1) -and ($ss3.readback -eq $AirState)
$hash3  = Get-StoreHashHex $r3.Combined
$c5same = Test-HashEqual $hash3 $hash0
$p5 = $c5exit -and $ex5.Ok -and $c5fields -and $c5same
$d5 = ("exitOk={0}(exit {1}); setLine='{2}' fields={3}(state={4} ok={5} readback={6}); hash={7} baseline={8} backToBaseline={9}" -f `
    $c5exit, $r3.ExitCode, $ssLine3, $c5fields, `
    $(if ($null -ne $ss3) { $ss3.state } else { 'n/a' }), $(if ($null -ne $ss3) { $ss3.ok } else { 'n/a' }), `
    $(if ($null -ne $ss3) { $ss3.readback } else { 'n/a' }), `
    $(if ($hash3 -ne '') { '0x' + $hash3 } else { 'n/a' }), $(if ($hash0 -ne '') { '0x' + $hash0 } else { 'n/a' }), $c5same)
if (-not $ex5.Ok) { $d5 = $d5 + '; missing line: ' + (@($ex5.Missing) -join ' | ') }
if (-not $c5same) { $d5 = $d5 + '; HINT: 写回 0 哈希未回基线 -> 段分配污染统计或写入了错偏移' }

# ---------------------------------------------------------------- 断言 6：回归 p3a/p3b/p3c/p4a/p8a
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P8b ('regress: {0} -SkipBuild -NoRegress' -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild', '-NoRegress')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return [pscustomobject]@{ Ok = $text.Contains($Expect); ExitCode = $r.ExitCode; Expect = $Expect }
}

if ($NoRegress) {
    Write-P8b 'regress skipped (-NoRegress)'
    $p6 = $true
    $d6 = 'skipped (-NoRegress)'
} else {
    $p3a = Test-Regress -Name 'p3a' -Script 'verify-p3a.ps1' -Expect 'RESULT: PASS (7/7'
    $p3b = Test-Regress -Name 'p3b' -Script 'verify-p3b.ps1' -Expect 'RESULT: PASS (8/8'
    $p3c = Test-Regress -Name 'p3c' -Script 'verify-p3c.ps1' -Expect 'RESULT: PASS (7/7'
    $p4a = Test-Regress -Name 'p4a' -Script 'verify-p4a.ps1' -Expect 'RESULT: PASS (9/9'
    $p8a = Test-Regress -Name 'p8a' -Script 'verify-p8a.ps1' -Expect 'RESULT: PASS (8/8'
    $p6 = $p3a.Ok -and $p3b.Ok -and $p3c.Ok -and $p4a.Ok -and $p8a.Ok
    $d6 = ('p3a 7/7={0}(exit {1}) p3b 8/8={2}(exit {3}) p3c 7/7={4}(exit {5}) p4a 9/9={6}(exit {7}) p8a 8/8={8}(exit {9})' -f `
        $p3a.Ok, $p3a.ExitCode, $p3b.Ok, $p3b.ExitCode, $p3c.Ok, $p3c.ExitCode, `
        $p4a.Ok, $p4a.ExitCode, $p8a.Ok, $p8a.ExitCode)
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'      $p1 $d1 @('build-native')
Add-Check 2 'baseline'   $p2 $d2 @('run-baseline')
Add-Check 3 'write'      $p3 $d3 @('run-write')
Add-Check 4 'bounds'     $p4 $d4 @('run-oob')
Add-Check 5 'idempotent' $p5 $d5 @('run-air')
Add-Check 6 'regression' $p6 $d6 @('verify-p3a', 'verify-p3b', 'verify-p3c', 'verify-p4a', 'verify-p8a')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P8b ('{0}/{1} {2,-12} {3}' -f $c.Idx, $total, $c.Name, $status)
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
    Write-P8b ('GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s' -f $elapsedSec, $MaxTotalSec)
}
Write-P8b '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P8b ('missing artifact: {0}' -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P8b ('MISS  {0}. {1}  ({2})' -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P8b ('--- last 40 lines: {0} ---' -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P8b '| <no output>' }
        foreach ($l in $tail) { Write-P8b ('| ' + $l) }
    }
}

exit 1