#Requires -Version 5.1
# ============================================================
#  P3c 自动验收脚本（差分哈希门禁：C++ vs Paper）
#
#  依据：tools/verify/p3c-spec.md
#  不可变基线：fixtures/world-20261209/（只读，脚本不得写入）
#      paper_whash    = 0x993B81BCC9028257  （Paper 插件 WorldHashProbe）
#      cpp_state_hash = 0x1194D730C7995FD2  （C++ --world-hash）
#      cpp_str_hash   = 0x993B81BCC9028257  （C++ --world-strhash）
#      chunks=16  blocks=262144
#
#  流程：
#    1) bash scripts/ensure-bom.sh                     （容错）
#    2) 快照 fixture region/*.mca 文件名+大小清单      （断言 6 用）
#    3) powershell -File scripts/build-native.ps1      （断言 1，可 -SkipBuild）
#    4) 宿主 --load-world <fixture>                    （断言 2）
#    5) 宿主 --load-world <fixture> --world-hash --world-strhash（断言 3/4/5）
#    6) 宿主 --load-world <fixture> --world-strhash 再跑一次（断言 6 确定性）
#    7) 复核 fixture 清单未变                           （断言 6 未被改动）
#    8) verify-g1/g3a/p3a/p3b -SkipBuild                （断言 7 回归）
#
#  断言（7 条）：
#    1 build-native  build-native exit=0（-SkipBuild 判 exe 存在）
#    2 load-world    chunks=16 blocks=262144 fallbacks=0
#    3 world-state-hash  --world-hash == baseline cpp_state_hash
#    4 world-str-hash    --world-strhash == baseline cpp_str_hash
#    5 diff-core     cpp_str_hash == paper_whash（字符串比较，核心）
#    6 determinism   strhash 两次一致 + fixture region 清单未变
#    7 regression    g1 9/9、g3a 8/8、p3a 7/7、p3b 8/8
#
#  输出：[P3c] n/7 <名称> PASS/FAIL，末行 RESULT: PASS (7/7, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3c.ps1
#    powershell ... -File scripts/verify-p3c.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p3c.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
#    powershell ... -File scripts/verify-p3c.ps1 -SkipBuild -RunPaper   # 可选端到端 Paper 比对
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [int]$TimeoutSec = 300,
    [double]$MaxTotalSec = 300.0,
    [switch]$RunPaper,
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

$ExeRel          = 'build\native\msvc-x64-debug\mcchajian_host.exe'
$Exe             = Join-Path $Root $ExeRel
$FixtureRel      = 'fixtures\world-20261209'
$Fixture         = Join-Path $Root $FixtureRel
$FixtureRegionRel= 'fixtures\world-20261209\region'
$FixtureRegion   = Join-Path $Root $FixtureRegionRel
$BaselinePath    = Join-Path $Fixture 'baseline.txt'

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P3c {
    param([string]$Msg)
    Write-Host ("[P3c] " + $Msg)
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

# 读取 baseline.txt 为 hashtable（key=value，忽略空行与 # 注释）
function Read-Baseline {
    param([string]$Path)
    $map = @{}
    if (-not (Test-Path $Path)) { return $map }
    foreach ($line in (Get-Content -Path $Path -Encoding UTF8)) {
        $t = ([string]$line).Trim()
        if ($t -eq '' -or $t.StartsWith('#')) { continue }
        $i = $t.IndexOf('=')
        if ($i -lt 1) { continue }
        $k = $t.Substring(0, $i).Trim()
        $v = $t.Substring($i + 1).Trim()
        $map[$k] = $v
    }
    return $map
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

# 可选端到端 Paper 探针：备份/还原 _testserver/world，起服跑 WorldHashProbe 比对 [whash]
# 返回对象：Attempted / Ok($null|bool) / Skipped / Detail
function Invoke-PaperProbe {
    param([string]$ExpectedHash)
    $res = [pscustomobject]@{ Attempted = $false; Ok = $null; Skipped = $false; Detail = '' }
    $serverDir = Join-Path $Root '_testserver'
    $paperJar  = Join-Path $serverDir 'paper.jar'
    $probeJar  = Join-Path $serverDir 'plugins\WorldHashProbe.jar'
    $missing = @()
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) { $missing += 'java' }
    if (-not (Test-Path $paperJar)) { $missing += 'paper.jar' }
    if (-not (Test-Path $probeJar)) { $missing += 'plugins\WorldHashProbe.jar' }
    if ($missing.Count -gt 0) {
        $res.Skipped = $true
        $res.Detail = 'skipped (missing: ' + ($missing -join ', ') + ')'
        return $res
    }
    $res.Attempted = $true
    $world = Join-Path $serverDir 'world'
    $stamp = Get-Date -Format 'yyyyMMdd_HHmmss'
    $bak   = Join-Path $serverDir ('world_p3c_bak_' + $stamp)
    $hadWorld = Test-Path $world
    $proc = $null
    $outTask = $null; $errTask = $null; $finished = $false
    try {
        # 1) 备份现有 world
        if ($hadWorld) { Copy-Item -LiteralPath $world -Destination $bak -Recurse -Force }
        # 2) 把 fixture region 覆盖进 world/region（保留 level.dat 等）
        $dstRegion = Join-Path $world 'region'
        if (-not (Test-Path $dstRegion)) { $null = New-Item -ItemType Directory -Force -Path $dstRegion }
        Get-ChildItem -Path $dstRegion -Filter '*.mca' -File -ErrorAction SilentlyContinue | Remove-Item -Force
        Copy-Item -Path (Join-Path $FixtureRegion '*.mca') -Destination $dstRegion -Force
        # 3) 起服（探针自身 Bukkit.shutdown() 停服）
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = 'java'
        $psi.Arguments = '-Xms1G -Xmx2G -XX:+UseG1GC -jar paper.jar nogui'
        $psi.WorkingDirectory = $serverDir
        $psi.UseShellExecute = $false
        $psi.CreateNoWindow = $true
        $psi.RedirectStandardInput = $true
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
        $proc = New-Object System.Diagnostics.Process
        $proc.StartInfo = $psi
        $null = $proc.Start()
        $outTask = $proc.StandardOutput.ReadToEndAsync()
        $errTask = $proc.StandardError.ReadToEndAsync()
        $finished = $proc.WaitForExit($TimeoutSec * 1000)
        if (-not $finished) {
            try { $proc.Kill() } catch {}
            try { $null = $proc.WaitForExit(3000) } catch {}
        }
        $out = ''; $err = ''
        try { $out = $outTask.Result } catch {}
        try { $err = $errTask.Result } catch {}
        $combined = ([string]$out) + "`n" + ([string]$err)
        Set-CmdOut 'paper-probe' (@($combined -split "`r?`n"))
        $m = [regex]::Match($combined, '\[whash\]\s*blocks=(\d+)\s+fnv=(0x[0-9A-Fa-f]{16})')
        if (-not $m.Success) {
            $res.Ok = $false
            $res.Detail = 'no [whash] line captured (timedOut=' + (-not $finished) + ')'
            return $res
        }
        $liveFnv = $m.Groups[2].Value
        $liveBlocks = $m.Groups[1].Value
        $equal = ((Get-NormHash $liveFnv) -ceq (Get-NormHash $ExpectedHash))
        $res.Ok = $equal
        $res.Detail = ("live fnv={0} blocks={1} expected={2} equal={3}" -f $liveFnv, $liveBlocks, $ExpectedHash, $equal)
        return $res
    } catch {
        $res.Ok = $false
        $res.Detail = 'error: ' + $_.Exception.Message
        return $res
    } finally {
        # 4) 无条件还原 _testserver/world，绝不破坏现有世界
        try {
            if (Test-Path $world) { Remove-Item -LiteralPath $world -Recurse -Force -ErrorAction SilentlyContinue }
            if ($hadWorld -and (Test-Path $bak)) { Move-Item -LiteralPath $bak -Destination $world -Force -ErrorAction SilentlyContinue }
        } catch {}
    }
}

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P3c ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P3c 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 基线 + fixture 快照
$baseline = Read-Baseline -Path $BaselinePath
$basePaper  = Get-NormHash ([string]$baseline['paper_whash'])
$baseState  = Get-NormHash ([string]$baseline['cpp_state_hash'])
$baseStr    = Get-NormHash ([string]$baseline['cpp_str_hash'])
$baseChunks = [string]$baseline['chunks']
$baseBlocks = [string]$baseline['blocks']

Write-P3c ("baseline: paper_whash={0} cpp_state_hash={1} cpp_str_hash={2} chunks={3} blocks={4}" -f `
    $basePaper, $baseState, $baseStr, $baseChunks, $baseBlocks)

# 运行前抓 fixture 清单（断言 6 用来证明世界未被改写）
$fixtureSnapBefore = Get-RegionSnapshot -Dir $FixtureRegion
$fixtureFilesBefore = @()
if (Test-Path $FixtureRegion) {
    $fixtureFilesBefore = @(Get-ChildItem -Path $FixtureRegion -Filter '*.mca' -File -ErrorAction SilentlyContinue)
}
Write-P3c ("fixture snapshot: {0} 个 .mca, sigLen={1}" -f $fixtureFilesBefore.Count, $fixtureSnapBefore.Length)

# ---------------------------------------------------------------- 断言 1：build-native
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P3c 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts\build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P3c ("build: build-native exit={0}" -f $bn.ExitCode)
    $p1 = ($bn.ExitCode -eq 0)
    $d1 = ("build-native exit={0}" -f $bn.ExitCode)
} else {
    $hasExe = Test-Path $Exe
    $p1 = $hasExe
    $d1 = ("skipped(-SkipBuild); artifact {0} present={1}" -f $ExeRel, $hasExe)
}

# ---------------------------------------------------------------- 断言 2：--load-world <fixture>
Write-P3c ("run: --load-world {0}" -f $FixtureRegionRel)
$ld1 = Invoke-HostRun -Arguments ('--load-world "{0}"' -f $FixtureRegion) -OutKey 'load-world#1'
$mLoad = [regex]::Match($ld1.Combined, 'chunks=(\d+)\s+blocks=(\d+)\s+fallbacks=(\d+)')
$chunksVal = -1; $blocksVal = -1; $fallbackVal = -1
if ($mLoad.Success) {
    $chunksVal   = [int]$mLoad.Groups[1].Value
    $blocksVal   = [int]$mLoad.Groups[2].Value
    $fallbackVal = [int]$mLoad.Groups[3].Value
}
$c2chunks   = ($mLoad.Success) -and ($chunksVal -eq 16)
$c2blocks   = ($mLoad.Success) -and ($blocksVal -eq 262144)
$c2fallback = ($mLoad.Success) -and ($fallbackVal -eq 0)
$c2exit     = (-not $ld1.TimedOut) -and ($ld1.ExitCode -eq 0)
$p2 = $c2chunks -and $c2blocks -and $c2fallback -and $c2exit
$d2 = ("chunks={0}(=16:{1}) blocks={2}(=262144:{3}) fallbacks={4}(=0:{5}) exitOk={6}" -f `
    $chunksVal, $c2chunks, $blocksVal, $c2blocks, $fallbackVal, $c2fallback, $c2exit)

# ---------------------------------------------------------------- 断言 3/4：--world-hash + --world-strhash
Write-P3c ("run: --load-world {0} --world-hash --world-strhash" -f $FixtureRegionRel)
$h1 = Invoke-HostRun -Arguments ('--load-world "{0}" --world-hash --world-strhash' -f $FixtureRegion) -OutKey 'hash-run#1'
$mState = [regex]::Match($h1.Combined, '\[hash\]\s*fnv=(0x[0-9A-Fa-f]{16})')
$mStr1  = [regex]::Match($h1.Combined, '\[strhash\]\s*fnv=(0x[0-9A-Fa-f]{16})')
$stateHashGot = ''
$strHash1 = ''
if ($mState.Success) { $stateHashGot = $mState.Groups[1].Value }
if ($mStr1.Success)  { $strHash1 = $mStr1.Groups[1].Value }

$c3fmt  = ($mState.Success)
$c3exit = (-not $h1.TimedOut) -and ($h1.ExitCode -eq 0)
$c3eq   = ($baseState -ne '') -and ((Get-NormHash $stateHashGot) -ceq $baseState)
$p3 = $c3fmt -and $c3eq -and $c3exit
$d3 = ("got='{0}' base='{1}' equal={2} exitOk={3}" -f $stateHashGot, $baseState, $c3eq, $c3exit)

$c4fmt  = ($mStr1.Success)
$c4eq   = ($baseStr -ne '') -and ((Get-NormHash $strHash1) -ceq $baseStr)
$p4 = $c4fmt -and $c4eq -and $c3exit
$d4 = ("got='{0}' base='{1}' equal={2}" -f $strHash1, $baseStr, $c4eq)

# ---------------------------------------------------------------- 断言 5：差分核心（cpp_str_hash == paper_whash）
$normCppStr   = Get-NormHash $strHash1
$normPaper    = $basePaper
$c5baseline   = ($normCppStr -ne '') -and ($normPaper -ne '') -and ($normCppStr -ceq $normPaper)

# 可选：真跑一次 Paper（默认关闭）
$paperInfo = $null
$paperNote = 'paper-live: not requested (-RunPaper off)'
if ($RunPaper) {
    Write-P3c 'run: -RunPaper live Paper probe'
    $paperInfo = Invoke-PaperProbe -ExpectedHash $basePaper
    if ($null -ne $paperInfo) {
        if ($paperInfo.Attempted) {
            $paperNote = 'paper-live: ' + $paperInfo.Detail
        } else {
            $paperNote = 'paper-live: ' + $paperInfo.Detail
        }
    }
    Write-P3c ("paper-probe: {0}" -f $paperNote)
}
$c5paper = $true
if ($RunPaper -and $null -ne $paperInfo -and $paperInfo.Attempted) {
    $c5paper = ($paperInfo.Ok -eq $true)
}
$p5 = $c5baseline -and $c5paper
$d5 = ("cpp_str_hash='{0}' paper_whash='{1}' equal={2}; {3}" -f `
    $normCppStr, $normPaper, $c5baseline, $paperNote)

# ---------------------------------------------------------------- 断言 6：确定性 + fixture 未改动
Write-P3c ("run: determinism (--world-strhash x2) + fixture snapshot compare ({0})" -f $FixtureRegionRel)
$h2 = Invoke-HostRun -Arguments ('--load-world "{0}" --world-strhash' -f $FixtureRegion) -OutKey 'strhash-run#2'
$mStr2 = [regex]::Match($h2.Combined, '\[strhash\]\s*fnv=(0x[0-9A-Fa-f]{16})')
$strHash2 = ''
if ($mStr2.Success) { $strHash2 = $mStr2.Groups[1].Value }
$strSame = ($strHash1 -ne '') -and ((Get-NormHash $strHash1) -ceq (Get-NormHash $strHash2))

# 运行后复核 fixture 清单
$fixtureSnapAfter = Get-RegionSnapshot -Dir $FixtureRegion
$fixtureFilesAfter = @()
if (Test-Path $FixtureRegion) {
    $fixtureFilesAfter = @(Get-ChildItem -Path $FixtureRegion -Filter '*.mca' -File -ErrorAction SilentlyContinue)
}
$fixtureUnchanged = [string]::Equals([string]$fixtureSnapBefore, [string]$fixtureSnapAfter, [System.StringComparison]::Ordinal)
$c6exit = (-not $h2.TimedOut) -and ($h2.ExitCode -eq 0)
$p6 = $strSame -and $fixtureUnchanged -and $c6exit
$d6 = ("strhash#1='{0}' strhash#2='{1}' same={2}; fixture files {3}->{4} unchanged={5}; exitOk={6}" -f `
    $strHash1, $strHash2, $strSame, $fixtureFilesBefore.Count, $fixtureFilesAfter.Count, $fixtureUnchanged, $c6exit)
if (-not $fixtureUnchanged) {
    Set-CmdOut 'fixture-diff' @(
        '--- fixture region snapshot BEFORE ---',
        $fixtureSnapBefore,
        '--- fixture region snapshot AFTER ---',
        $fixtureSnapAfter
    )
}

# ---------------------------------------------------------------- 断言 7：回归（g1/g3a/p3a/p3b）
if ($NoRegress) {
    Write-P3c 'regress skipped (-NoRegress)'
    $p7 = $true
    $d7 = 'skipped (-NoRegress)'
} else {
Write-P3c 'regress: verify-g1.ps1 -SkipBuild'
$g1 = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-g1.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-g1' $g1.Output
$g1Text = ($g1.Output -join "`n")
$g1ok = $g1Text.Contains('RESULT: PASS (9/9')

Write-P3c 'regress: verify-g3a.ps1 -SkipBuild'
$g3 = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-g3a.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-g3a' $g3.Output
$g3Text = ($g3.Output -join "`n")
$g3ok = $g3Text.Contains('RESULT: PASS (8/8')

Write-P3c 'regress: verify-p3a.ps1 -SkipBuild'
$p3a = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-p3a.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-p3a' $p3a.Output
$p3aText = ($p3a.Output -join "`n")
$p3aok = $p3aText.Contains('RESULT: PASS (7/7')

Write-P3c 'regress: verify-p3b.ps1 -SkipBuild'
$p3b = Invoke-PsFile -Path (Join-Path $Root 'scripts\verify-p3b.ps1') -ArgList @('-SkipBuild')
Set-CmdOut 'verify-p3b' $p3b.Output
$p3bText = ($p3b.Output -join "`n")
$p3bok = $p3bText.Contains('RESULT: PASS (8/8')

$p7 = $g1ok -and $g3ok -and $p3aok -and $p3bok
$d7 = ("g1 9/9={0} g3a 8/8={1} p3a 7/7={2} p3b 8/8={3}" -f $g1ok, $g3ok, $p3aok, $p3bok)
}

# ---------------------------------------------------------------- 汇总断言（按 1..7 顺序）
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build-native'      $p1 $d1 @('build-native')
Add-Check 2 'load-world'        $p2 $d2 @('load-world#1')
Add-Check 3 'world-state-hash'  $p3 $d3 @('hash-run#1')
Add-Check 4 'world-str-hash'    $p4 $d4 @('hash-run#1')
Add-Check 5 'diff-core'         $p5 $d5 @('hash-run#1','paper-probe')
Add-Check 6 'determinism'       $p6 $d6 @('hash-run#1','strhash-run#2','fixture-diff')
Add-Check 7 'regression'        $p7 $d7 @('verify-g1','verify-g3a','verify-p3a','verify-p3b')

# ---------------------------------------------------------------- 输出
Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P3c ("{0}/{1} {2,-16} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P3c ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P3c ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P3c ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P3c '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P3c ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P3c ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

# 失败断言相关的命令输出尾部 40 行
$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P3c ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P3c '| <no output>' }
        foreach ($l in $tail) { Write-P3c ("| " + $l) }
    }
}

exit 1
