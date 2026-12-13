#Requires -Version 5.1
# ============================================================
#  P3b 自动验收脚本（区块池 + 属性状态）
#
#  依据：tools/verify/p3b-spec.md
#  流程：
#    1) bash scripts/ensure-bom.sh                （可选，容错）
#    2) powershell -File scripts/build-native.ps1 （断言 1，可 -SkipBuild 跳过）
#    3) 宿主 --state-selftest                     （断言 2）
#    4) 宿主 --load-world <region>                （断言 3）
#    5) 宿主 --load-world <region> --world-hash   （断言 4）
#    6) 上述 state-selftest / world-hash 各再跑一次，比对确定性（断言 5）
#    7) 临时空目录 --load-world 基线              （断言 6）
#    8) verify-g1 / verify-g3a / verify-p3a 回归  （断言 7，全部 -SkipBuild）
#    9) powershell -File scripts/gen-registry.ps1 -Verify（断言 8，diff=0）
#
#  输出：[P3b] n/8 <名称> PASS/FAIL，末行 RESULT: PASS (8/8, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3b.ps1
#    powershell ... -File scripts/verify-p3b.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p3b.ps1 -TimeoutSec 300 -MaxTotalSec 240
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [int]$TimeoutSec = 300,
    [double]$MaxTotalSec = 240.0,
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

$ExeRel      = 'build\native\msvc-x64-debug\mcchajian_host.exe'
$Exe         = Join-Path $Root $ExeRel
$RegionRel   = '_testserver\world\region'
$Region      = Join-Path $Root $RegionRel
$EmptyRel    = 'build\tmp\empty-region'
$EmptyRegion = Join-Path $Root $EmptyRel

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P3b {
    param([string]$Msg)
    Write-Host ("[P3b] " + $Msg)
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

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P3b ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P3b 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P3b 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts\build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P3b ("build: build-native exit={0}" -f $bn.ExitCode)
    $p1 = ($bn.ExitCode -eq 0)
    $d1 = ("build-native exit={0}" -f $bn.ExitCode)
} else {
    $hasExe = Test-Path $Exe
    $p1 = $hasExe
    $d1 = ("skipped(-SkipBuild); artifact {0} present={1}" -f $ExeRel, $hasExe)
}

# ---------------------------------------------------------------- 断言 2：--state-selftest
Write-P3b 'run: --state-selftest'
$st1 = Invoke-HostRun -Arguments '--state-selftest' -OutKey 'state-selftest#1'
$c2pass  = $st1.Combined.Contains('[regstate] SELFTEST PASS')
$c2cov   = $st1.Combined.Contains('covered=29671')
$c2holes = $st1.Combined.Contains('holes=0')
$c2dup   = $st1.Combined.Contains('dup=0')
$c2range = $st1.Combined.Contains('range_ok=1166/1166')
$c2def   = $st1.Combined.Contains('default_ok=1166/1166')
$c2exit  = (-not $st1.TimedOut) -and ($st1.ExitCode -eq 0)
$p2 = $c2pass -and $c2cov -and $c2holes -and $c2dup -and $c2range -and $c2def -and $c2exit
$d2 = ("SELFTEST-PASS={0} covered=29671:{1} holes=0:{2} dup=0:{3} range_ok=1166/1166:{4} default_ok=1166/1166:{5} exitOk={6}" -f `
    $c2pass, $c2cov, $c2holes, $c2dup, $c2range, $c2def, $c2exit)

# ---------------------------------------------------------------- 断言 3：--load-world <region>
Write-P3b ("run: --load-world {0}" -f $RegionRel)
$ld1 = Invoke-HostRun -Arguments ('--load-world "{0}"' -f $Region) -OutKey 'load-world#1'
$mChunks   = [regex]::Match($ld1.Combined, 'chunks=(\d+)')
$mBlocks   = [regex]::Match($ld1.Combined, 'blocks=(\d+)')
$mFallback = [regex]::Match($ld1.Combined, 'fallbacks=(\d+)')
$chunksVal = -1; $blocksVal = -1; $fallbackVal = -1
if ($mChunks.Success)   { $chunksVal   = [int]$mChunks.Groups[1].Value }
if ($mBlocks.Success)   { $blocksVal   = [int]$mBlocks.Groups[1].Value }
if ($mFallback.Success) { $fallbackVal = [int]$mFallback.Groups[1].Value }
$c3chunks   = ($mChunks.Success) -and ($chunksVal -ge 9)
$c3blocks   = ($mBlocks.Success) -and ($blocksVal -eq 262144)
$c3fallback = ($mFallback.Success) -and ($fallbackVal -eq 0)
$c3exit     = (-not $ld1.TimedOut) -and ($ld1.ExitCode -eq 0)
$p3 = $c3chunks -and $c3blocks -and $c3fallback -and $c3exit
$d3 = ("chunks={0}(>=9:{1}) blocks={2}(=262144:{3}) fallbacks={4}(=0:{5}) exitOk={6}" -f `
    $chunksVal, $c3chunks, $blocksVal, $c3blocks, $fallbackVal, $c3fallback, $c3exit)

# ---------------------------------------------------------------- 断言 4：--world-hash
Write-P3b ("run: --load-world {0} --world-hash" -f $RegionRel)
$wh1 = Invoke-HostRun -Arguments ('--load-world "{0}" --world-hash' -f $Region) -OutKey 'world-hash#1'
$mHash = [regex]::Match($wh1.Combined, '\[hash\] fnv=0x[0-9A-Fa-f]{16}')
$c4hash = $mHash.Success
$c4exit = (-not $wh1.TimedOut) -and ($wh1.ExitCode -eq 0)
$hashText1 = ''
if ($mHash.Success) { $hashText1 = $mHash.Value }
$p4 = $c4hash -and $c4exit
$d4 = ("fnvMatch={0} value='{1}' exitOk={2}" -f $c4hash, $hashText1, $c4exit)

# ---------------------------------------------------------------- 断言 5：确定性
Write-P3b 'run: determinism (state-selftest x2, world-hash x2)'
$st2 = Invoke-HostRun -Arguments '--state-selftest' -OutKey 'state-selftest#2'
$wh2 = Invoke-HostRun -Arguments ('--load-world "{0}" --world-hash' -f $Region) -OutKey 'world-hash#2'
$mHash2 = [regex]::Match($wh2.Combined, '\[hash\] fnv=0x[0-9A-Fa-f]{16}')
$hashText2 = ''
if ($mHash2.Success) { $hashText2 = $mHash2.Value }
$selftestSame = [string]::Equals([string]$st1.Combined, [string]$st2.Combined, [System.StringComparison]::Ordinal)
$hashSame = ($hashText1 -ne '') -and ($hashText1 -ceq $hashText2)
$c5exit = ($st2.ExitCode -eq 0) -and ($wh2.ExitCode -eq 0)
$p5 = $selftestSame -and $hashSame -and $c5exit
$d5 = ("selftest byte-identical={0} hash-identical={1} ('{2}' vs '{3}') exitOk={4}" -f `
    $selftestSame, $hashSame, $hashText1, $hashText2, $c5exit)

# ---------------------------------------------------------------- 断言 6：空 region 基线
Write-P3b ("run: empty-region baseline ({0})" -f $EmptyRel)
$emptyPrepOk = $true
try {
    if (Test-Path $EmptyRegion) { Remove-Item $EmptyRegion -Recurse -Force -ErrorAction Stop }
    $null = New-Item -ItemType Directory -Force -Path $EmptyRegion -ErrorAction Stop
} catch {
    $emptyPrepOk = $false
    Set-CmdOut 'empty-region' @("failed to prepare empty region dir: " + $_.Exception.Message)
}
$ld0 = $null
if ($emptyPrepOk) {
    $ld0 = Invoke-HostRun -Arguments ('--load-world "{0}"' -f $EmptyRegion) -OutKey 'empty-region'
}
$m0Chunks = $null; $m0Blocks = $null
$chunks0 = -1; $blocks0 = -1
if ($null -ne $ld0) {
    $m0Chunks = [regex]::Match($ld0.Combined, 'chunks=(\d+)')
    $m0Blocks = [regex]::Match($ld0.Combined, 'blocks=(\d+)')
    if ($m0Chunks.Success) { $chunks0 = [int]$m0Chunks.Groups[1].Value }
    if ($m0Blocks.Success) { $blocks0 = [int]$m0Blocks.Groups[1].Value }
}
$c6prep   = $emptyPrepOk
$c6chunks = ($null -ne $m0Chunks) -and $m0Chunks.Success -and ($chunks0 -eq 0)
$c6blocks = ($null -ne $m0Blocks) -and $m0Blocks.Success -and ($blocks0 -eq 262144)
$c6exit   = ($null -ne $ld0) -and (-not $ld0.TimedOut) -and ($ld0.ExitCode -eq 0)
$p6 = $c6prep -and $c6chunks -and $c6blocks -and $c6exit
$d6 = ("prepOk={0} chunks={1}(=0:{2}) blocks={3}(=262144:{4}) noCrashExitOk={5}" -f `
    $c6prep, $chunks0, $c6chunks, $blocks0, $c6blocks, $c6exit)

# ---------------------------------------------------------------- 断言 7：回归（g1/g3a/p3a）
if ($NoRegress) {
    Write-P3b 'regress skipped (-NoRegress)'
    $p7 = $true
    $d7 = 'skipped (-NoRegress)'
} else {
Write-P3b 'regress: verify-g1.ps1 -SkipBuild'
$g1 = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-g1.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-g1' $g1.Output
$g1Text = ($g1.Output -join "`n")
$g1ok = $g1Text.Contains('RESULT: PASS (9/9')

Write-P3b 'regress: verify-g3a.ps1 -SkipBuild'
$g3 = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-g3a.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-g3a' $g3.Output
$g3Text = ($g3.Output -join "`n")
$g3ok = $g3Text.Contains('RESULT: PASS (8/8')

Write-P3b 'regress: verify-p3a.ps1 -SkipBuild'
$p3a = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-p3a.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-p3a' $p3a.Output
$p3aText = ($p3a.Output -join "`n")
$p3aok = $p3aText.Contains('RESULT: PASS (7/7')

$p7 = $g1ok -and $g3ok -and $p3aok
$d7 = ("g1 9/9={0} g3a 8/8={1} p3a 7/7={2}" -f $g1ok, $g3ok, $p3aok)
}

# ---------------------------------------------------------------- 断言 8：生成确定性
Write-P3b 'gen: gen-registry.ps1 -Verify'
$gr = Invoke-PsFile -Path (Join-Path $Root 'scripts\gen-registry.ps1') -ArgList @('-Verify')
Set-CmdOut 'gen-registry' $gr.Output
$grText = ($gr.Output -join "`n")
$diff0count = ([regex]::Matches($grText, 'diff=0')).Count
$p8 = ($gr.ExitCode -eq 0) -and ($diff0count -ge 2)
$d8 = ("gen-registry -Verify exit={0} diff=0 命中 {1} 次(需 >=2)" -f $gr.ExitCode, $diff0count)

# ---------------------------------------------------------------- 汇总断言（按 1..8 顺序）
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build-native'       $p1 $d1 @('build-native')
Add-Check 2 'state-selftest'     $p2 $d2 @('state-selftest#1')
Add-Check 3 'load-world'         $p3 $d3 @('load-world#1')
Add-Check 4 'world-hash'         $p4 $d4 @('world-hash#1')
Add-Check 5 'determinism'        $p5 $d5 @('state-selftest#1','state-selftest#2','world-hash#1','world-hash#2')
Add-Check 6 'empty-region'       $p6 $d6 @('empty-region')
Add-Check 7 'regression'         $p7 $d7 @('verify-g1','verify-g3a','verify-p3a')
Add-Check 8 'regen-determinism'  $p8 $d8 @('gen-registry')

# ---------------------------------------------------------------- 输出
Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P3b ("{0}/{1} {2,-18} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P3b ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P3b ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P3b ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P3b '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P3b ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P3b ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

# 失败断言相关的命令输出尾部 40 行
$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P3b ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P3b '| <no output>' }
        foreach ($l in $tail) { Write-P3b ("| " + $l) }
    }
}

exit 1
