# ============================================================
#  G1 自动验收脚本（P0 门禁）
#
#  依据：docs/contracts/bridge-abi-v1.md §6
#  流程：
#    1) bash scripts/ensure-bom.sh                （可选，容错）
#    2) powershell -File scripts/build-java-rt.ps1（若存在）
#    3) powershell -File scripts/build-native.ps1 （必须）
#    4) 运行 build/native/msvc-x64-debug/mcchajian_host.exe 40 --fast
#       超时 60s，捕获 stdout+stderr、退出码、耗时
#    5) 构建成功（或显式跳过），逐条正则断言全部命中，宿主退出码 0 且耗时 < 30s -> PASS/exit 0
#       否则打印 FAIL 明细（未命中项 + 输出尾部 40 行）-> exit 1
#
#  特性：实现尚未就绪时优雅失败——构建失败 / 产物缺失只报 FAIL，不崩溃。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g1.ps1
#    powershell ... -File scripts/verify-g1.ps1 -Ticks 40 -TimeoutSec 60 -MaxElapsedSec 30
#    powershell ... -File scripts/verify-g1.ps1 -SkipBuild   # 只跑已有产物
# ============================================================
[CmdletBinding()]
param(
    [int]$Ticks = 40,
    [int]$TimeoutSec = 60,
    [double]$MaxElapsedSec = 30.0,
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

$ExeRel = 'build\native\msvc-x64-debug\mcchajian_host.exe'
$Exe = Join-Path $Root $ExeRel

$script:BuildLog = New-Object System.Collections.Generic.List[string]

function Write-G1 {
    param([string]$Msg)
    Write-Host ("[G1] " + $Msg)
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
    try {
        $null = Get-Command powershell.exe -CommandType Application -ErrorAction Stop
        $out = & powershell.exe @psArgs 2>&1 | ForEach-Object { [string]$_ }
        return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = @($out) }
    } catch {
        return [pscustomobject]@{ ExitCode = -1; Output = @($_.Exception.Message) }
    }
}

function Write-BuildLogTail {
    if ($script:BuildLog.Count -gt 0) {
        Write-G1 '--- last 20 lines of build output ---'
        foreach ($l in ($script:BuildLog | Select-Object -Last 20)) { Write-G1 ("| " + $l) }
    }
}

function Stop-G1Build {
    param([string]$Stage, $Code)
    Write-G1 ("RESULT: FAIL (build: {0}, exit={1})" -f $Stage, $Code)
    Write-BuildLogTail
    exit 1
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
    Write-G1 'build: ensure-bom.sh (optional)'
    $bash = Get-Command bash -ErrorAction SilentlyContinue
    if ($bash) {
        $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
        Add-BuildLog $bomOut
        Write-G1 ("build: ensure-bom exit={0}" -f $LASTEXITCODE)
    } else {
        Write-G1 'build: bash not found, skip ensure-bom (tolerated)'
    }

    # 1b) build-java-rt（若存在）
    $javaRt = Join-Path $Root 'scripts\build-java-rt.ps1'
    if (Test-Path $javaRt) {
        Write-G1 'build: build-java-rt.ps1'
        $jr = Invoke-PsFile -Path $javaRt
        Add-BuildLog $jr.Output
        Write-G1 ("build: build-java-rt exit={0}" -f $jr.ExitCode)
        if ($null -eq $jr.ExitCode -or $jr.ExitCode -ne 0) {
            Stop-G1Build 'build-java-rt.ps1' $jr.ExitCode
        }
    } else {
        Write-G1 'build: build-java-rt.ps1 not found, skip (pending integration)'
    }

    # 1c) build-native（必须）
    $buildNative = Join-Path $Root 'scripts\build-native.ps1'
    if (Test-Path $buildNative) {
        Write-G1 'build: build-native.ps1'
        $bn = Invoke-PsFile -Path $buildNative
        Add-BuildLog $bn.Output
        Write-G1 ("build: build-native exit={0}" -f $bn.ExitCode)
        if ($null -eq $bn.ExitCode -or $bn.ExitCode -ne 0) {
            Stop-G1Build 'build-native.ps1' $bn.ExitCode
        }
    } else {
        Add-BuildLog @('scripts/build-native.ps1 not found')
        Write-G1 'build: build-native.ps1 NOT FOUND'
        Stop-G1Build 'build-native.ps1 (missing)' -1
    }
} else {
    Write-G1 'build: skipped (-SkipBuild)'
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
    Write-G1 ("env: JAVA_HOME={0} (bin\server on PATH)" -f $javaHome)
} else {
    Write-G1 'env: JAVA_HOME / jvm.dll NOT resolved (0xC0000135 risk)'
}

# ---------------------------------------------------------------- 阶段 2：运行
$run = $null
if (Test-Path $Exe) {
    Write-G1 ("run: {0} {1} --fast (timeout {2}s)" -f $ExeRel, $Ticks, $TimeoutSec)
    $run = Invoke-HostProcess -ExePath $Exe -Arguments ("{0} --fast" -f $Ticks) -TimeoutSec $TimeoutSec
} else {
    Write-G1 ("run: host exe NOT FOUND -> {0}" -f $ExeRel)
}

# ---------------------------------------------------------------- 阶段 3：断言
$checks = @(
    @{ Name = 'bridge abi';        Pattern = '\[host\] bridge abi=1(?=\s|$)' },
    @{ Name = 'jvm created';       Pattern = '\[host\] jvm created' },
    @{ Name = 'plugin loaded';     Pattern = '\[java\] plugin=\S+' },
    @{ Name = 'plugin ticks';      Pattern = ('\bpluginTicks={0}(?=\s|$)' -f $Ticks) },
    @{ Name = 'native read ticks'; Pattern = ('\bnativeReadTicks={0}(?=\s|$)' -f ($Ticks - 1)) },
    @{ Name = 'unsafe ticks';      Pattern = ('\bunsafeTicks={0}(?=\s|$)' -f ($Ticks - 1)) },
    @{ Name = 'host ticks';        Pattern = ('\[host\] ticks={0}(?=\s|$)' -f $Ticks) },
    @{ Name = 'commands drained';  Pattern = '\bcommands_drained=2(?=\s|$)' },
    @{ Name = 'G1-OK';             Pattern = 'G1-OK' }
)

$combined = ''
if ($run) { $combined = ([string]$run.StdOut) + "`n" + ([string]$run.StdErr) }

$results = @()
$idx = 0
foreach ($c in $checks) {
    $idx++
    $hit = $false
    try { $hit = [regex]::IsMatch($combined, $c.Pattern) } catch { $hit = $false }
    $results += [pscustomobject]@{ No = $idx; Total = $checks.Count; Name = $c.Name; Pattern = $c.Pattern; Pass = $hit }
}

Write-Host ''
$idx = 0
foreach ($r in $results) {
    $idx++
    $status = 'FAIL'
    if ($r.Pass) { $status = 'PASS' }
    Write-G1 ("{0}/{1} {2,-20} {3}" -f $r.No, $r.Total, $r.Name, $status)
}

# 门禁：退出码 + 耗时
$exitOk = $false
$timeOk = $false
$exitStr = 'FAIL (no-run)'
$timeStr = 'FAIL (no-run)'
if ($run) {
    $exitOk = ($run.ExitCode -eq 0)
    $timeOk = (-not $run.TimedOut) -and ($run.Elapsed -lt $MaxElapsedSec)
    if ($exitOk) { $exitStr = 'PASS' } else { $exitStr = ("FAIL (exit={0})" -f $run.ExitCode) }
    if ($run.TimedOut) {
        $timeStr = ("FAIL (timeout>{0}s)" -f $TimeoutSec)
    } elseif ($timeOk) {
        $timeStr = ("PASS ({0:N1}s < {1}s)" -f $run.Elapsed, $MaxElapsedSec)
    } else {
        $timeStr = ("FAIL ({0:N1}s >= {1}s)" -f $run.Elapsed, $MaxElapsedSec)
    }
}
Write-G1 ("gate {0,-14} {1}" -f 'exit code', $exitStr)
Write-G1 ("gate {0,-14} {1}" -f 'elapsed', $timeStr)

$passed = @($results | Where-Object { $_.Pass }).Count
$allOk = ($passed -eq $checks.Count) -and $exitOk -and $timeOk
$elapsedStr = '0.0s'
if ($run) { $elapsedStr = ("{0:N1}s" -f $run.Elapsed) }

Write-Host ''
if ($allOk) {
    Write-G1 ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $checks.Count, $elapsedStr)
    exit 0
}

Write-G1 ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $checks.Count, $elapsedStr)
Write-G1 '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) {
    Write-G1 ("missing artifact: {0}" -f $ExeRel)
}

foreach ($r in $results) {
    if (-not $r.Pass) {
        Write-G1 ("MISS  {0}  (regex: {1})" -f $r.Name, $r.Pattern)
    }
}
if (-not $exitOk -and $run) { Write-G1 ("GATE  exit code: {0}  [{1}]" -f $exitStr, (Get-ExitHint -Code $run.ExitCode)) }
if (-not $timeOk) { Write-G1 ("GATE  elapsed  : {0}" -f $timeStr) }

Write-BuildLogTail

# 运行输出尾部 40 行
if ($run) {
    Write-G1 '--- last 40 lines of host output ---'
    $allLines = @()
    if ($run.StdOut) { $allLines += ([string]$run.StdOut -split "`r?`n") }
    if ($run.StdErr) { $allLines += ([string]$run.StdErr -split "`r?`n") }
    $tail = @($allLines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
    if ($tail.Count -eq 0) { Write-G1 '| <no output>' }
    foreach ($l in $tail) { Write-G1 ("| " + $l) }
} else {
    Write-G1 '--- no host output (artifact missing) ---'
}

exit 1
