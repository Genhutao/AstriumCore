#Requires -Version 5.1
# ============================================================
#  P4a 自动验收脚本（区块池 + 附加数据：store / crosscheck / bench / attrs）
#
#  依据：tools/verify/p4a-spec.md
#  不可变基线：fixtures/world-20261209/region（只读，脚本不得写入）
#      storehash fnv = 0x054AFADE1715A722      （C++ --store-hash，area=4）
#      area=4  : chunks=16 sections=16 bytes=131072 blocks=20606 unresolved=0
#      area=8  : chunks=64 sections=36 bytes=294912 blocks=46422 unresolved=0
#      crosscheck: PASS  diff=0 total=262144
#      attrs   : biomes=16 heights=16 lights=32
#
#  流程：
#    1) bash scripts/ensure-bom.sh                       （容错）
#    2) 快照 fixture region/*.mca 文件名+大小清单         （证明 fixture 未被写入）
#    3) powershell -File scripts/build-native.ps1        （断言 1，可 -SkipBuild）
#    4) 宿主 --store-load <fixture> --store-area 4       （断言 2）
#    5) 宿主 --store-load <fixture> --store-hash   ×2    （断言 3 + 断言 8 的一半）
#    6) 宿主 --store-load <fixture> --store-crosscheck   （断言 4）
#    7) 宿主 --store-load <fixture> --store-area 8       （断言 5）
#    8) 宿主 --store-load <fixture> --store-bench        （断言 6）
#    9) 宿主 --store-load <fixture> --attrs        ×2    （断言 7 + 断言 8 的一半）
#   10) 复核 fixture 清单未变
#   11) verify-g1/g3a/p3a/p3b/p3c -SkipBuild             （断言 9 回归）
#
#  断言（9 条）：
#    1 build-native   build-native exit=0（-SkipBuild 判 exe 存在）
#    2 store-load     --store-area 4 → chunks=16 sections=16 unresolved=0
#    3 store-hash     --store-hash == 0x054AFADE1715A722，且两次一致
#    4 crosscheck     --store-crosscheck → [crosscheck] PASS 且 diff=0 total=262144
#    5 store-area8    --store-area 8 → chunks=64，bytes == sections*8192
#    6 store-bench    --store-bench → ns_per_op ≤ 15（且 [storebench] PASS；阈值含噪声余量）
#    7 attrs          --attrs → biomes>0 heights>0 lights>0；sample height(0,0)=-60 sky(0,0,0)=15
#    8 determinism    storehash 两次一致；attrs 统计两次一致
#    9 regression     g1 9/9、g3a 8/8、p3a 7/7、p3b 8/8、p3c 7/7
#
#  输出：[P4a] n/9 <名称> PASS/FAIL，末行 RESULT: PASS (9/9, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p4a.ps1
#    powershell ... -File scripts/verify-p4a.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p4a.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
#  fixture 只读：脚本对 fixtures/** 只读，绝不写入。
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

$ExeRel           = 'build\\native\\msvc-x64-debug\\mcchajian_host.exe'
$Exe              = Join-Path $Root $ExeRel
$FixtureRegionRel = 'fixtures\\world-20261209\\region'
$FixtureRegion    = Join-Path $Root $FixtureRegionRel

# 不可变基线（area=4 的 store 哈希）
$StoreHashBaseline = '0x054AFADE1715A722'
$CrosscheckTotal   = 262144
# 阈值 10 → 15：该基准长期实测 8.5–10.1 ns（±1.5 ns 机器抖动），10 落在噪声带内
# 会随机判红（第 10 轮实测 10.11 超线 1%）。门禁目的是**发现数量级回退**，
# 15 ns 仍能在 2× 回退时报警，同时不被抖动误伤。
$BenchNsMax        = 15.0

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P4a {
    param([string]$Msg)
    Write-Host ("[P4a] " + $Msg)
}

function Set-CmdOut {
    param([string]$Key, [string[]]$Lines)
    $script:CmdOut[$Key] = @($Lines | Where-Object { $null -ne $_ } | ForEach-Object { [string]$_ })
}

# 规范化哈希字符串：去空白 + 大写，供字符串比较
function Get-NormHash {
    param([string]$s)
    if ($null -eq $s) { return '' }
    return ($s.Trim().ToUpperInvariant())
}

# 抓取 region 目录下 *.mca 的「文件名|字节大小」清单（排序后拼接），用于检测 fixture 是否被改写
function Get-RegionSnapshot {
    param([string]$Dir)
    $items = New-Object System.Collections.Generic.List[string]
    if (Test-Path $Dir) {
        $files = Get-ChildItem -Path $Dir -Filter '*.mca' -File -ErrorAction SilentlyContinue | Sort-Object Name
        foreach ($f in $files) {
            $items.Add(("{0}|{1}" -f $f.Name, $f.Length))
        }
    }
    return ($items -join "`n")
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

# 解析一条 [store] 行，返回 @{Chunks;Sections;Bytes;Blocks;Unresolved;Ok}
function Parse-StoreLine {
    param([string]$Text)
    $m = [regex]::Match($Text, '\[store\]\s*chunks=(\d+)\s+sections=(\d+)\s+bytes=(\d+)\s+blocks=(\d+)\s+unresolved=(\d+)')
    $o = [pscustomobject]@{ Ok = $m.Success; Chunks = -1; Sections = -1; Bytes = -1; Blocks = -1; Unresolved = -1 }
    if ($m.Success) {
        $o.Chunks     = [int]$m.Groups[1].Value
        $o.Sections   = [int]$m.Groups[2].Value
        $o.Bytes      = [int]$m.Groups[3].Value
        $o.Blocks     = [int]$m.Groups[4].Value
        $o.Unresolved = [int]$m.Groups[5].Value
    }
    return $o
}

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P4a ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P4a 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- fixture 只读快照（运行前）
$fixtureSnapBefore = Get-RegionSnapshot -Dir $FixtureRegion
$fixtureFilesBefore = @()
if (Test-Path $FixtureRegion) {
    $fixtureFilesBefore = @(Get-ChildItem -Path $FixtureRegion -Filter '*.mca' -File -ErrorAction SilentlyContinue)
}
Write-P4a ("fixture: {0} 个 .mca, sigLen={1} ({2})" -f $fixtureFilesBefore.Count, $fixtureSnapBefore.Length, $FixtureRegionRel)
Write-P4a ("baseline: storehash={0} crosscheck total={1} bench ns_per_op<={2}" -f $StoreHashBaseline, $CrosscheckTotal, $BenchNsMax)

# ---------------------------------------------------------------- 断言 1：build-native
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P4a 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts\\build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P4a ("build: build-native exit={0}" -f $bn.ExitCode)
    $p1 = ($bn.ExitCode -eq 0)
    $d1 = ("build-native exit={0}" -f $bn.ExitCode)
} else {
    $hasExe = Test-Path $Exe
    $p1 = $hasExe
    $d1 = ("skipped(-SkipBuild); artifact {0} present={1}" -f $ExeRel, $hasExe)
}

# ---------------------------------------------------------------- 断言 2：--store-area 4
Write-P4a ("run: --store-load {0} --store-area 4" -f $FixtureRegionRel)
$r2 = Invoke-HostRun -Arguments ('--store-load "{0}" --store-area 4' -f $FixtureRegion) -OutKey 'store-area4'
$s2 = Parse-StoreLine -Text $r2.Combined
$c2exit = (-not $r2.TimedOut) -and ($r2.ExitCode -eq 0)
$c2chunks = ($s2.Ok) -and ($s2.Chunks -eq 16)
$c2sect   = ($s2.Ok) -and ($s2.Sections -eq 16)
$c2unres  = ($s2.Ok) -and ($s2.Unresolved -eq 0)
$p2 = $c2exit -and $c2chunks -and $c2sect -and $c2unres
$d2 = ("chunks={0}(=16:{1}) sections={2}(=16:{3}) unresolved={4}(=0:{5}) exitOk={6}" -f `
    $s2.Chunks, $c2chunks, $s2.Sections, $c2sect, $s2.Unresolved, $c2unres, $c2exit)

# ---------------------------------------------------------------- 断言 3 / 8（半）：--store-hash ×2
Write-P4a ("run: --store-load {0} --store-hash  (x2)" -f $FixtureRegionRel)
$r3a = Invoke-HostRun -Arguments ('--store-load "{0}" --store-hash' -f $FixtureRegion) -OutKey 'store-hash#1'
$r3b = Invoke-HostRun -Arguments ('--store-load "{0}" --store-hash' -f $FixtureRegion) -OutKey 'store-hash#2'
$mh1 = [regex]::Match($r3a.Combined, '\[storehash\]\s*fnv=(0x[0-9A-Fa-f]{16})')
$mh2 = [regex]::Match($r3b.Combined, '\[storehash\]\s*fnv=(0x[0-9A-Fa-f]{16})')
$hash1 = ''; $hash2 = ''
if ($mh1.Success) { $hash1 = $mh1.Groups[1].Value }
if ($mh2.Success) { $hash2 = $mh2.Groups[1].Value }
$nHash1 = Get-NormHash $hash1
$nHash2 = Get-NormHash $hash2
$nBase  = Get-NormHash $StoreHashBaseline

$c3exit = (-not $r3a.TimedOut) -and ($r3a.ExitCode -eq 0)
$c3fmt  = ($mh1.Success)
$c3eq1  = ($nBase -ne '') -and ($nHash1 -ceq $nBase)
$c3eq2  = ($nBase -ne '') -and ($nHash2 -ceq $nBase)
$p3 = $c3fmt -and $c3eq1 -and $c3eq2 -and $c3exit
$d3 = ("hash#1='{0}' hash#2='{1}' base='{2}' eq1={3} eq2={4} exitOk={5}" -f `
    $hash1, $hash2, $StoreHashBaseline, $c3eq1, $c3eq2, $c3exit)

# ---------------------------------------------------------------- 断言 4：--store-crosscheck
Write-P4a ("run: --store-load {0} --store-crosscheck" -f $FixtureRegionRel)
$r4 = Invoke-HostRun -Arguments ('--store-load "{0}" --store-crosscheck' -f $FixtureRegion) -OutKey 'store-crosscheck'
$c4exit = (-not $r4.TimedOut) -and ($r4.ExitCode -eq 0)
$c4pass = $r4.Combined -match '\[crosscheck\]\s*PASS'
$mDiff  = [regex]::Match($r4.Combined, 'diff=(\d+)\s+total=(\d+)')
$diffVal = -1; $totalVal = -1
$c4diff = $false
if ($mDiff.Success) {
    $diffVal  = [int]$mDiff.Groups[1].Value
    $totalVal = [int]$mDiff.Groups[2].Value
    $c4diff = ($diffVal -eq 0) -and ($totalVal -eq $CrosscheckTotal)
}
$p4 = $c4exit -and $c4pass -and $c4diff
$d4 = ("[crosscheck] PASS={0} diff={1}(=0) total={2}(={3}) match={4} exitOk={5}" -f `
    $c4pass, $diffVal, $totalVal, $CrosscheckTotal, $c4diff, $c4exit)

# ---------------------------------------------------------------- 断言 5：--store-area 8
Write-P4a ("run: --store-load {0} --store-area 8" -f $FixtureRegionRel)
$r5 = Invoke-HostRun -Arguments ('--store-load "{0}" --store-area 8' -f $FixtureRegion) -OutKey 'store-area8'
$s5 = Parse-StoreLine -Text $r5.Combined
$c5exit  = (-not $r5.TimedOut) -and ($r5.ExitCode -eq 0)
$c5chunk = ($s5.Ok) -and ($s5.Chunks -eq 64)
$c5shape = $false
if ($s5.Ok -and $s5.Sections -gt 0) {
    $c5shape = ($s5.Bytes -eq ($s5.Sections * 8192))
}
$p5 = $c5exit -and $c5chunk -and $c5shape
$expectBytes = -1
if ($s5.Sections -gt 0) { $expectBytes = $s5.Sections * 8192 }
$d5 = ("chunks={0}(=64:{1}) sections={2} bytes={3} sections*8192={4} bytesEq={5} exitOk={6}" -f `
    $s5.Chunks, $c5chunk, $s5.Sections, $s5.Bytes, $expectBytes, $c5shape, $c5exit)

# ---------------------------------------------------------------- 断言 6：--store-bench
Write-P4a ("run: --store-load {0} --store-bench" -f $FixtureRegionRel)
$r6 = Invoke-HostRun -Arguments ('--store-load "{0}" --store-bench' -f $FixtureRegion) -OutKey 'store-bench'
$c6exit  = (-not $r6.TimedOut) -and ($r6.ExitCode -eq 0)
$c6pass  = $r6.Combined -match '\[storebench\]\s*PASS'
$mNs = [regex]::Match($r6.Combined, 'ns_per_op=([0-9]+(?:\.[0-9]+)?)')
$nsVal = -1.0
$c6ns = $false
if ($mNs.Success) {
    $nsVal = [double]$mNs.Groups[1].Value
    $c6ns = ($nsVal -le $BenchNsMax)
}
$p6 = $c6exit -and $c6pass -and $c6ns
$d6 = ("[storebench] PASS={0} ns_per_op={1}(<={2}:{3}) exitOk={4}" -f `
    $c6pass, $nsVal, $BenchNsMax, $c6ns, $c6exit)

# ---------------------------------------------------------------- 断言 7 / 8（半）：--attrs ×2
Write-P4a ("run: --store-load {0} --attrs  (x2)" -f $FixtureRegionRel)
$r7a = Invoke-HostRun -Arguments ('--store-load "{0}" --attrs' -f $FixtureRegion) -OutKey 'attrs#1'
$r7b = Invoke-HostRun -Arguments ('--store-load "{0}" --attrs' -f $FixtureRegion) -OutKey 'attrs#2'

function Parse-AttrsStats {
    param([string]$Text)
    $m = [regex]::Match($Text, '\[attrs\]\s*biomes=(\d+)\s+heights=(\d+)\s+lights=(\d+)')
    $o = [pscustomobject]@{ Ok = $m.Success; Biomes = -1; Heights = -1; Lights = -1 }
    if ($m.Success) {
        $o.Biomes  = [int]$m.Groups[1].Value
        $o.Heights = [int]$m.Groups[2].Value
        $o.Lights  = [int]$m.Groups[3].Value
    }
    return $o
}

$at1 = Parse-AttrsStats -Text $r7a.Combined
$at2 = Parse-AttrsStats -Text $r7b.Combined

$c7exit = (-not $r7a.TimedOut) -and ($r7a.ExitCode -eq 0)
$c7bio  = ($at1.Ok) -and ($at1.Biomes  -gt 0)
$c7hei  = ($at1.Ok) -and ($at1.Heights -gt 0)
$c7lig  = ($at1.Ok) -and ($at1.Lights  -gt 0)
$c7hgt  = $r7a.Combined -match 'height\(0,0\)=-60'
$c7sky  = $r7a.Combined -match 'sky\(0,0,0\)=15'
$p7 = $c7exit -and $c7bio -and $c7hei -and $c7lig -and $c7hgt -and $c7sky
$d7 = ("biomes={0}(>0:{1}) heights={2}(>0:{3}) lights={4}(>0:{5}) height(0,0)=-60:{6} sky(0,0,0)=15:{7} exitOk={8}" -f `
    $at1.Biomes, $c7bio, $at1.Heights, $c7hei, $at1.Lights, $c7lig, $c7hgt, $c7sky, $c7exit)

# ---------------------------------------------------------------- 断言 8：确定性（storehash ×2 一致 + attrs 统计 ×2 一致）
$hashSame = ($nHash1 -ne '') -and ($nHash1 -ceq $nHash2)
$attrsSame = ($at1.Ok) -and ($at2.Ok) -and `
    ($at1.Biomes -eq $at2.Biomes) -and ($at1.Heights -eq $at2.Heights) -and ($at1.Lights -eq $at2.Lights)
$p8 = $hashSame -and $attrsSame
$d8 = ("storehash#1='{0}' #2='{1}' same={2}; attrs[1]={3}/{4}/{5} [2]={6}/{7}/{8} same={9}" -f `
    $hash1, $hash2, $hashSame, `
    $at1.Biomes, $at1.Heights, $at1.Lights, $at2.Biomes, $at2.Heights, $at2.Lights, $attrsSame)

# ---------------------------------------------------------------- fixture 只读复核（运行后）
$fixtureSnapAfter = Get-RegionSnapshot -Dir $FixtureRegion
$fixtureFilesAfter = @()
if (Test-Path $FixtureRegion) {
    $fixtureFilesAfter = @(Get-ChildItem -Path $FixtureRegion -Filter '*.mca' -File -ErrorAction SilentlyContinue)
}
$fixtureUnchanged = [string]::Equals([string]$fixtureSnapBefore, [string]$fixtureSnapAfter, [System.StringComparison]::Ordinal)
if (-not $fixtureUnchanged) {
    Set-CmdOut 'fixture-diff' @(
        '--- fixture region snapshot BEFORE ---',
        $fixtureSnapBefore,
        '--- fixture region snapshot AFTER ---',
        $fixtureSnapAfter
    )
    Write-P4a 'WARN: fixture region 清单发生变化（fixtures 只读要求被破坏）'
}

# ---------------------------------------------------------------- 断言 9：回归（g1/g3a/p3a/p3b/p3c）
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P4a ("regress: {0} -SkipBuild" -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ("scripts\\" + $Script)) -ArgList @('-SkipBuild')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return $text.Contains($Expect)
}

if ($NoRegress) {
    Write-P4a 'regress skipped (-NoRegress)'
    $p9 = $true
    $d9 = 'skipped (-NoRegress)'
} else {
$g1ok  = Test-Regress -Name 'g1'  -Script 'verify-g1.ps1'  -Expect 'RESULT: PASS (9/9'
$g3ok  = Test-Regress -Name 'g3a' -Script 'verify-g3a.ps1' -Expect 'RESULT: PASS (8/8'
$p3aok = Test-Regress -Name 'p3a' -Script 'verify-p3a.ps1' -Expect 'RESULT: PASS (7/7'
$p3bok = Test-Regress -Name 'p3b' -Script 'verify-p3b.ps1' -Expect 'RESULT: PASS (8/8'
$p3cok = Test-Regress -Name 'p3c' -Script 'verify-p3c.ps1' -Expect 'RESULT: PASS (7/7'

$p9 = $g1ok -and $g3ok -and $p3aok -and $p3bok -and $p3cok
$d9 = ("g1 9/9={0} g3a 8/8={1} p3a 7/7={2} p3b 8/8={3} p3c 7/7={4}" -f `
    $g1ok, $g3ok, $p3aok, $p3bok, $p3cok)
}

# ---------------------------------------------------------------- 汇总断言（按 1..9 顺序）
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build-native'   $p1 $d1 @('build-native')
Add-Check 2 'store-load'     $p2 $d2 @('store-area4')
Add-Check 3 'store-hash'     $p3 $d3 @('store-hash#1','store-hash#2')
Add-Check 4 'crosscheck'     $p4 $d4 @('store-crosscheck')
Add-Check 5 'store-area8'    $p5 $d5 @('store-area8')
Add-Check 6 'store-bench'    $p6 $d6 @('store-bench')
Add-Check 7 'attrs'          $p7 $d7 @('attrs#1')
Add-Check 8 'determinism'    $p8 $d8 @('store-hash#1','store-hash#2','attrs#1','attrs#2','fixture-diff')
Add-Check 9 'regression'     $p9 $d9 @('verify-g1','verify-g3a','verify-p3a','verify-p3b','verify-p3c')

# ---------------------------------------------------------------- 输出
Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P4a ("{0}/{1} {2,-14} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$fixtureGateOk = $fixtureUnchanged
$allOk = ($passed -eq $total) -and $budgetOk -and $fixtureGateOk

Write-Host ''
if ($allOk) {
    Write-P4a ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P4a ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P4a ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
if (-not $fixtureGateOk) {
    Write-P4a 'GATE  fixture region/*.mca 清单发生变化（fixtures 只读）'
}
Write-P4a '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P4a ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P4a ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

# 失败断言相关的命令输出尾部 40 行
$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P4a ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P4a '| <no output>' }
        foreach ($l in $tail) { Write-P4a ("| " + $l) }
    }
}

exit 1
