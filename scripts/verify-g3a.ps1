# ============================================================
#  G3a 自动验收脚本（P2 骨架门禁：世界布局 v1 / A+B 原语 / tick 提交）
#
#  依据：docs/contracts/world-layout-v1.md §4
#  流程：
#    1) bash scripts/ensure-bom.sh                （可选，容错）
#    2) powershell -File scripts/build-java-rt.ps1（必须）
#    3) powershell -File scripts/build-native.ps1 （必须）
#    4) 运行 build/native/msvc-x64-debug/mcchajian_host.exe 40 --fast
#       超时 60s，捕获 stdout+stderr、退出码、耗时
#    5) 8 条断言；全部命中 且 退出码 0 且 总耗时（含构建）< 60s -> PASS/exit 0
#       否则打印 FAIL 明细（未命中项 + 宿主输出尾部 40 行）-> exit 1
#
#  特性：实现尚未就绪时优雅失败——构建失败 / 产物缺失只报 FAIL，不崩溃。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g3a.ps1
#    powershell ... -File scripts/verify-g3a.ps1 -Ticks 40 -TimeoutSec 60 -MaxTotalSec 60
#    powershell ... -File scripts/verify-g3a.ps1 -SkipBuild   # 只跑已有产物
# ============================================================
[CmdletBinding()]
param(
    [int]$Ticks = 40,
    [int]$TimeoutSec = 60,
    [double]$MaxTotalSec = 60.0,
    [switch]$SkipBuild,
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

# 总耗时计时（含构建）——断言 8 的“总耗时 < 60s”以此为口径
$script:TotalSw = [System.Diagnostics.Stopwatch]::StartNew()

$ExeRel = 'build\native\msvc-x64-debug\mcchajian_host.exe'
$Exe = Join-Path $Root $ExeRel

$script:BuildLog = New-Object System.Collections.Generic.List[string]

function Write-G3a {
    param([string]$Msg)
    Write-Host ("[G3a] " + $Msg)
}

# 将常见 Windows 进程退出码映射为可读提示，便于排查
function Get-ExitHint {
    param([int]$Code)
    switch ($Code) {
        -1073741515 { return '0xC0000135 STATUS_DLL_NOT_FOUND（缺少 DLL：jvm.dll / mcchajian_bridge.dll）' }
        -1073741701 { return '0xC000007B STATUS_INVALID_IMAGE_FORMAT（位数/架构不匹配）' }
        -1073741819 { return '0xC0000005 ACCESS_VIOLATION（进程崩溃）' }
        -1073740791 { return '0xC0000409 STACK_BUFFER_OVERRUN（fast-fail）' }
        default     { return ('exit=' + $Code) }
    }
}

function Add-BuildLog {
    param([string[]]$Lines)
    foreach ($l in $Lines) { if ($null -ne $l) { $script:BuildLog.Add([string]$l) } }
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

# 解析 JAVA_HOME（jvm.dll 所在 JDK）。优先用现成环境，其次 dot-source scripts/env.ps1。
function Resolve-JavaHome {
    $jh = $env:JAVA_HOME
    if ($jh -and (Test-Path (Join-Path $jh 'bin\server\jvm.dll'))) { return $jh }
    $envScript = Join-Path $Root 'scripts\env.ps1'
    if (Test-Path $envScript) {
        try { . $envScript -Quiet } catch {}
        $jh = $env:JAVA_HOME
        if ($jh -and (Test-Path (Join-Path $jh 'bin\server\jvm.dll'))) { return $jh }
    }
    return $null
}

# ---------------------------------------------------------------- 阶段 1：构建
if (-not $SkipBuild) {
    # 1a) ensure-bom（可选，容错）
    Write-G3a 'build: ensure-bom.sh (optional)'
    $bash = Get-Command bash -ErrorAction SilentlyContinue
    if ($bash) {
        $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
        Add-BuildLog $bomOut
        Write-G3a ("build: ensure-bom exit={0}" -f $LASTEXITCODE)
    } else {
        Write-G3a 'build: bash not found, skip ensure-bom (tolerated)'
    }

    # 1b) build-java-rt（必须）
    $javaRt = Join-Path $Root 'scripts\build-java-rt.ps1'
    if (Test-Path $javaRt) {
        Write-G3a 'build: build-java-rt.ps1'
        $jr = Invoke-PsFile -Path $javaRt
        Add-BuildLog $jr.Output
        Write-G3a ("build: build-java-rt exit={0}" -f $jr.ExitCode)
    } else {
        Add-BuildLog @('scripts/build-java-rt.ps1 not found')
        Write-G3a 'build: build-java-rt.ps1 NOT FOUND'
    }

    # 1c) build-native（必须）
    $buildNative = Join-Path $Root 'scripts\build-native.ps1'
    if (Test-Path $buildNative) {
        Write-G3a 'build: build-native.ps1'
        $bn = Invoke-PsFile -Path $buildNative
        Add-BuildLog $bn.Output
        $script:BuildNativeExit = $bn.ExitCode
        Write-G3a ("build: build-native exit={0}" -f $bn.ExitCode)
    } else {
        $script:BuildNativeExit = -1
        Add-BuildLog @('scripts/build-native.ps1 not found')
        Write-G3a 'build: build-native.ps1 NOT FOUND'
    }
} else {
    Write-G3a 'build: skipped (-SkipBuild)'
}

# ---------------------------------------------------------------- 环境：jvm.dll
# 宿主/桥在加载期需要 jvm.dll，而它位于 <JDK>\bin\server，通常不在 PATH 上。
# 这里解析 JAVA_HOME 并把 bin\server、bin 前置到 PATH，避免误报 0xC0000135。
$javaHome = Resolve-JavaHome
if ($javaHome) {
    $env:JAVA_HOME = $javaHome
    $jvmSrv = Join-Path $javaHome 'bin\server'
    $jvmBin = Join-Path $javaHome 'bin'
    $parts = @($env:Path -split ';' | Where-Object { $_ -ne '' })
    if ($parts -notcontains $jvmSrv) { $env:Path = ($jvmSrv + ';' + $jvmBin + ';' + $env:Path) }
    Write-G3a ("env: JAVA_HOME={0} (bin\server on PATH)" -f $javaHome)
} else {
    Write-G3a 'env: JAVA_HOME / jvm.dll NOT resolved (0xC0000135 risk)'
}

# ---------------------------------------------------------------- 阶段 2：运行
$run = $null
if (Test-Path $Exe) {
    Write-G3a ("run: {0} {1} --fast (timeout {2}s)" -f $ExeRel, $Ticks, $TimeoutSec)
    $run = Invoke-HostProcess -ExePath $Exe -Arguments ("{0} --fast" -f $Ticks) -TimeoutSec $TimeoutSec
} else {
    Write-G3a ("run: host exe NOT FOUND -> {0}" -f $ExeRel)
}

$combined = ''
if ($run) { $combined = ([string]$run.StdOut) + "`n" + ([string]$run.StdErr) }

# ---------------------------------------------------------------- 阶段 3：断言
# 每条断言返回 @{ Name; Pass; Detail }。#4 需数值阈值，#8 为复合门禁。
$checks = New-Object System.Collections.Generic.List[object]

function Add-Check {
    param([string]$Name, [bool]$Pass, [string]$Detail)
    $checks.Add([pscustomobject]@{ Name = $Name; Pass = $Pass; Detail = $Detail })
}

# 1) 世界块存在（宿主侧）：[host] world abi=1 size=64
$re1 = '\[host\] world abi=1 size=64'
Add-Check 'host-world-header' ([regex]::IsMatch($combined, $re1)) ("regex: " + $re1)

# 2) 世界头 magic/abi：[world] magic=ok abi=1 size=64
$re2 = '\[world\] magic=ok abi=1 size=64'
Add-Check 'world-magic' ([regex]::IsMatch($combined, $re2)) ("regex: " + $re2)

# 3) A 类全量扫描：scan total=262144 diffs=0
$re3 = 'scan total=262144 diffs=0'
Add-Check 'scan-all' ([regex]::IsMatch($combined, $re3)) ("regex: " + $re3)

# 4) A 类吞吐：bench ops=1000000 ns_per_op=<x.xx> 且 x <= 50
$re4 = 'bench ops=1000000 ns_per_op=([0-9]+(?:\.[0-9]+)?)'
$m4 = [regex]::Match($combined, $re4)
$nsVal = $null
$pass4 = $false
$detail4 = "regex: " + $re4 + " 且 x <= 50"
if ($m4.Success) {
    $nsVal = [double]$m4.Groups[1].Value
    $pass4 = ($nsVal -le 50.0)
    $detail4 = ("ns_per_op={0:N2} (需 <= 50)" -f $nsVal)
}
Add-Check 'bench-throughput' $pass4 $detail4

# 5) 覆盖层写 + 读己之写：overlay writes=10000 readback=10000 ok=1
$re5 = 'overlay writes=10000 readback=10000 ok=1'
Add-Check 'overlay-readback' ([regex]::IsMatch($combined, $re5)) ("regex: " + $re5)

# 6) 背压：backpressure reject=(true|-1)
$re6 = 'backpressure reject=(true|-1)'
Add-Check 'backpressure' ([regex]::IsMatch($combined, $re6)) ("regex: " + $re6)

# 7) 越界安全：oob read=0 write=false
$re7 = 'oob read=0 write=false'
Add-Check 'oob-safety' ([regex]::IsMatch($combined, $re7)) ("regex: " + $re7)

# 8) tick 边界提交 + 收尾标记 + 退出码 0 + 总耗时 < 60s（复合门禁）
$re8 = 'tickcommit .*raw=12345 .*ok=1'
$h8tc  = [regex]::IsMatch($combined, $re8)
$h8wp  = $combined.Contains('WORLD-PROBE-OK')
$h8g1  = $combined.Contains('G1-OK')
$h8exit = ($null -ne $run) -and (-not $run.TimedOut) -and ($run.ExitCode -eq 0)
$totalSec = $script:TotalSw.Elapsed.TotalSeconds
$h8time = ($totalSec -lt $MaxTotalSec)
$pass8 = $h8tc -and $h8wp -and $h8g1 -and $h8exit -and $h8time
$detail8 = ("tickcommit={0} WORLD-PROBE-OK={1} G1-OK={2} exitOk={3} total={4:N1}s<{5}s" -f `
    $h8tc, $h8wp, $h8g1, $h8exit, $totalSec, $MaxTotalSec)
Add-Check 'tickcommit-gate' $pass8 $detail8

# ---------------------------------------------------------------- 阶段 4：输出
Write-Host ''
$total = $checks.Count
$idx = 0
foreach ($c in $checks) {
    $idx++
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-G3a ("{0}/{1} {2,-18} {3}" -f $idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$allOk = ($passed -eq $total)
$totalStr = ("{0:N1}s" -f $script:TotalSw.Elapsed.TotalSeconds)

Write-Host ''
if ($allOk) {
    Write-G3a ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-G3a ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
Write-G3a '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) {
    Write-G3a ("missing artifact: {0}" -f $ExeRel)
}

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-G3a ("MISS  {0}  ({1})" -f $c.Name, $c.Detail)
    }
}

# 退出码 / 超时提示
if ($null -ne $run) {
    if ($run.TimedOut) {
        Write-G3a ("GATE  timeout > {0}s (host killed)" -f $TimeoutSec)
    } elseif ($run.ExitCode -ne 0) {
        Write-G3a ("GATE  exit code: {0}  [{1}]" -f $run.ExitCode, (Get-ExitHint -Code $run.ExitCode))
    }
} else {
    Write-G3a 'GATE  no host run (artifact missing or skipped)'
}
if ($totalSec -ge $MaxTotalSec) {
    Write-G3a ("GATE  total elapsed: {0:N1}s >= {1}s" -f $totalSec, $MaxTotalSec)
}

# 构建失败时附构建日志尾部
if ($script:BuildLog.Count -gt 0) {
    Write-G3a '--- last 20 lines of build output ---'
    foreach ($l in ($script:BuildLog | Select-Object -Last 20)) { Write-G3a ("| " + $l) }
}

# 运行输出尾部 40 行
if ($run) {
    Write-G3a '--- last 40 lines of host output ---'
    $allLines = @()
    if ($run.StdOut) { $allLines += ([string]$run.StdOut -split "`r?`n") }
    if ($run.StdErr) { $allLines += ([string]$run.StdErr -split "`r?`n") }
    $tail = @($allLines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
    if ($tail.Count -eq 0) { Write-G3a '| <no output>' }
    foreach ($l in $tail) { Write-G3a ("| " + $l) }
} else {
    Write-G3a '--- no host output (artifact missing) ---'
}

exit 1
