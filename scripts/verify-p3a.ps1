#Requires -Version 5.1
# ============================================================
#  P3a 自动验收脚本（注册表 + Anvil 世界解析）
#
#  依据：tools/verify/p3a-spec.md
#  流程：
#    1) bash scripts/ensure-bom.sh                （可选，容错）
#    2) powershell -File scripts/build-native.ps1 （断言 1，可 -SkipBuild 跳过）
#    3) powershell -File scripts/build-java-rt.ps1（断言 6，可 -SkipBuild 跳过）
#    4) 运行 build/native/msvc-x64-debug/mcchajian_host.exe
#         --reg-selftest                （断言 2）
#         --anvil <真实存档 mca>         （断言 3）
#         --reg-selftest / --anvil 各再跑一次，比对确定性（断言 4）
#    5) powershell -File scripts/gen-registry.ps1 -Verify（断言 5，diff=0）
#    6) powershell -File scripts/verify-g1.ps1  -SkipBuild（断言 7，9/9）
#       powershell -File scripts/verify-g3a.ps1 -SkipBuild（断言 7，8/8）
#
#  输出：[P3a] n/7 <名称> PASS/FAIL，末行 RESULT: PASS (7/7, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3a.ps1
#    powershell ... -File scripts/verify-p3a.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p3a.ps1 -TimeoutSec 300 -MaxTotalSec 180
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [int]$TimeoutSec = 300,
    [double]$MaxTotalSec = 180.0,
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

$ExeRel   = 'build\native\msvc-x64-debug\mcchajian_host.exe'
$Exe      = Join-Path $Root $ExeRel
$AnvilRel = '_testserver\world\region\r.0.0.mca'
$Anvil    = Join-Path $Root $AnvilRel
$JavaClasses = Join-Path $Root 'java\rt\build\classes'

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P3a {
    param([string]$Msg)
    Write-Host ("[P3a] " + $Msg)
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
    Write-P3a ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P3a 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P3a 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts\build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P3a ("build: build-native exit={0}" -f $bn.ExitCode)
    $p1 = ($bn.ExitCode -eq 0)
    $d1 = ("build-native exit={0}" -f $bn.ExitCode)
} else {
    $hasExe = Test-Path $Exe
    $p1 = $hasExe
    $d1 = ("skipped(-SkipBuild); artifact {0} present={1}" -f $ExeRel, $hasExe)
}

# ---------------------------------------------------------------- 断言 6：build-java-rt（提前构建，供回归使用）
$p6 = $false; $d6 = ''
if (-not $SkipBuild) {
    Write-P3a 'build: build-java-rt.ps1'
    $jb = Invoke-PsFile -Path (Join-Path $Root 'scripts\build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $jb.Output
    Write-P3a ("build: build-java-rt exit={0}" -f $jb.ExitCode)
    $p6 = ($jb.ExitCode -eq 0)
    $d6 = ("build-java-rt exit={0}" -f $jb.ExitCode)
} else {
    $hasCls = Test-Path $JavaClasses
    $p6 = $hasCls
    $d6 = ("skipped(-SkipBuild); java/rt/build/classes present={0}" -f $hasCls)
}

# ---------------------------------------------------------------- 断言 2：--reg-selftest
Write-P3a 'run: --reg-selftest'
$st1 = Invoke-HostRun -Arguments '--reg-selftest' -OutKey 'reg-selftest#1'
$c2a = $st1.Combined.Contains('[reg] SELFTEST PASS')
$c2b = $st1.Combined.Contains('blocks=1166/1166')
$c2c = $st1.Combined.Contains('states=29671/29671')
$c2d = $st1.Combined.Contains('errors=0')
$c2e = (-not $st1.TimedOut) -and ($st1.ExitCode -eq 0)
$p2 = $c2a -and $c2b -and $c2c -and $c2d -and $c2e
$d2 = ("SELFTEST-PASS={0} blocks=1166/1166:{1} states=29671/29671:{2} errors=0:{3} exitOk={4}" -f `
    $c2a, $c2b, $c2c, $c2d, $c2e)

# ---------------------------------------------------------------- 断言 3：--anvil
Write-P3a ("run: --anvil {0}" -f $AnvilRel)
$an1 = Invoke-HostRun -Arguments ('--anvil "{0}"' -f $Anvil) -OutKey 'anvil#1'
$c3ok = $an1.Combined.Contains('ANVIL-OK')
$mRead   = [regex]::Match($an1.Combined, 'read=(\d+)')
$mUnres  = [regex]::Match($an1.Combined, 'unresolved=(\d+)')
$mMax    = [regex]::Match($an1.Combined, 'max_state=(\d+)')
$c3bed   = $an1.Combined.Contains('bedrock_ok=1')
$readVal = -1; $unresVal = -1; $maxVal = -1
if ($mRead.Success)  { $readVal  = [int]$mRead.Groups[1].Value }
if ($mUnres.Success) { $unresVal = [int]$mUnres.Groups[1].Value }
if ($mMax.Success)   { $maxVal   = [int]$mMax.Groups[1].Value }
$c3read  = ($mRead.Success) -and ($readVal -gt 0)
$c3unres = ($mUnres.Success) -and ($unresVal -eq 0)
$c3max   = ($mMax.Success) -and ($maxVal -ge 0) -and ($maxVal -lt 29671)
$c3exit  = (-not $an1.TimedOut) -and ($an1.ExitCode -eq 0)
$p3 = $c3ok -and $c3read -and $c3unres -and $c3max -and $c3bed -and $c3exit
$d3 = ("ANVIL-OK={0} read={1}(>0:{2}) unresolved={3}(=0:{4}) max_state={5}(<29671:{6}) bedrock_ok=1:{7} exitOk={8}" -f `
    $c3ok, $readVal, $c3read, $unresVal, $c3unres, $maxVal, $c3max, $c3bed, $c3exit)

# ---------------------------------------------------------------- 断言 4：确定性
Write-P3a 'run: determinism (selftest x2, anvil x2)'
$st2 = Invoke-HostRun -Arguments '--reg-selftest' -OutKey 'reg-selftest#2'
$an2 = Invoke-HostRun -Arguments ('--anvil "{0}"' -f $Anvil) -OutKey 'anvil#2'
$selftestSame = [string]::Equals([string]$st1.Combined, [string]$st2.Combined, [System.StringComparison]::Ordinal)
$anLine1 = ([regex]::Match([string]$an1.Combined, '\[anvil\][^\r\n]*')).Value
$anLine2 = ([regex]::Match([string]$an2.Combined, '\[anvil\][^\r\n]*')).Value
$anvilSame = ($anLine1 -ne '') -and ($anLine1 -ceq $anLine2)
$c4exit = ($st2.ExitCode -eq 0) -and ($an2.ExitCode -eq 0)
$p4 = $selftestSame -and $anvilSame -and $c4exit
$d4 = ("selftest byte-identical={0} anvil-line-identical={1} exitOk={2}" -f $selftestSame, $anvilSame, $c4exit)

# ---------------------------------------------------------------- 断言 5：生成确定性
Write-P3a 'gen: gen-registry.ps1 -Verify'
$gr = Invoke-PsFile -Path (Join-Path $Root 'scripts\gen-registry.ps1') -ArgList @('-Verify')
Set-CmdOut 'gen-registry' $gr.Output
$grText = ($gr.Output -join "`n")
$diff0count = ([regex]::Matches($grText, 'diff=0')).Count
$p5 = ($gr.ExitCode -eq 0) -and ($diff0count -ge 2)
$d5 = ("gen-registry -Verify exit={0} diff=0 命中 {1} 次(需 >=2)" -f $gr.ExitCode, $diff0count)

# ---------------------------------------------------------------- 断言 7：回归（g1/g3a）
if ($NoRegress) {
    Write-P3a 'regress skipped (-NoRegress)'
    $p7 = $true
    $d7 = 'skipped (-NoRegress)'
} else {
Write-P3a 'regress: verify-g1.ps1 -SkipBuild'
$g1 = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-g1.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-g1' $g1.Output
$g1Text = ($g1.Output -join "`n")
$g1ok = $g1Text.Contains('RESULT: PASS (9/9')

Write-P3a 'regress: verify-g3a.ps1 -SkipBuild'
$g3 = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-g3a.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-g3a' $g3.Output
$g3Text = ($g3.Output -join "`n")
$g3ok = $g3Text.Contains('RESULT: PASS (8/8')

$p7 = $g1ok -and $g3ok
$d7 = ("g1 9/9={0} g3a 8/8={1}" -f $g1ok, $g3ok)
}

# ---------------------------------------------------------------- 汇总断言（按 1..7 顺序）
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build-native'       $p1 $d1 @('build-native')
Add-Check 2 'reg-selftest'       $p2 $d2 @('reg-selftest#1')
Add-Check 3 'anvil-parse'        $p3 $d3 @('anvil#1')
Add-Check 4 'determinism'        $p4 $d4 @('reg-selftest#1','reg-selftest#2','anvil#1','anvil#2')
Add-Check 5 'regen-determinism'  $p5 $d5 @('gen-registry')
Add-Check 6 'build-java-rt'      $p6 $d6 @('build-java-rt')
Add-Check 7 'regression'         $p7 $d7 @('verify-g1','verify-g3a')

# ---------------------------------------------------------------- 输出
Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P3a ("{0}/{1} {2,-18} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P3a ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P3a ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P3a ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P3a '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P3a ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P3a ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

# 失败断言相关的命令输出尾部 40 行
$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P3a ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P3a '| <no output>' }
        foreach ($l in $tail) { Write-P3a ("| " + $l) }
    }
}

exit 1
