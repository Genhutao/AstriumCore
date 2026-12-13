#Requires -Version 5.1
# ============================================================
#  P8a 自动验收脚本（store 镜像侧写入 + 读己之写）
#
#  依据：tools/verify/p8a-spec.md
#  契约：docs/contracts/store-write-v1.md §3
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本对 fixtures/** 只读，绝不写入）
#
#  两套运行（stdout+stderr 合并后按文本断言；挂载 ×2、不挂载 ×2 用于确定性）：
#    B) 不挂载： mcchajian_host.exe 40 --fast
#         [storeview] attached=0
#         [world] scan total=262144 diffs=0
#         （不得出现 [storeview] write —— 写探针只在挂载分支）
#    A) 挂载：   mcchajian_host.exe --store-attach "fixtures\world-20261209\region" --store-area 4 --probe 5 --fast
#         [store-attach] chunks=16 bytes=3072 base=0x...
#         [storeview] attached=1 chunks=16 bytes=3072 abi=2
#         [storeview] sample (0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR
#         [storeview] crosscheck diffs=0            <- 必须先于 write
#         [storeview] write coord=(5,-59,5) prev=0 state=10 ok=1 readback=10
#         [hold] store-gettype ns_per_op=<x<=50> ops=1000000
#         [world] scan skipped (store attached)
#
#  流程：
#    1) bash scripts/ensure-bom.sh                      （容错）
#    2) build-native + build-java-rt                    （断言 1，可 -SkipBuild）
#    3) 挂载 ×1                                         （断言 2/3/4/7）
#    4) 不挂载 ×1                                       （断言 5）
#    5) 挂载 ×1 + 不挂载 ×1                             （断言 6 确定性）
#    6) verify-g1/g3a/p5b/p6c/p6d/p7c -SkipBuild -NoRegress（断言 8 回归）
#
#  断言（8 条）：
#    1 build        build-native 与 build-java-rt 均 exit=0
#                   （-SkipBuild 时判 exe 与 java/rt/build/classes 下的 .class 存在）
#    2 attach       挂载：`[storeview] attached=1 chunks=16 bytes=3072 abi=2`、sample 三值、
#                   `[storeview] crosscheck diffs=0`、`[world] scan skipped (store attached)`
#                   四条逐字 + 字段解析，exit=0
#    3 write        挂载：`[storeview] write coord=(5,-59,5) prev=<p> state=<s> ok=1 readback=<r>`
#                   且 **prev != state**（空心断言检测：排除"本来就是这个值"）、state == readback
#    4 faststore    `[hold] store-gettype ns_per_op=<x>` 存在且 x <= 50
#    5 nonattach    不挂载：`[storeview] attached=0`、`[world] scan total=262144 diffs=0` 逐字，
#                   且全输出**不出现 `[storeview] write`**
#    6 determinism  两次挂载、两次不挂载：目标行归一化（去 base=/ns_per_op 抖动）后逐字一致
#    7 order        挂载输出中 `[storeview] crosscheck` 行号 **小于** `[storeview] write` 行号
#    8 regression   g1 9/9、g3a 8/8、p5b 8/8、p6c 7/7、p6d 7/7、p7c 8/8（均 -SkipBuild -NoRegress）
#
#  输出：[P8a] n/8 <名称> PASS/FAIL，末行 RESULT: PASS (8/8, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8a.ps1
#    powershell ... -File scripts/verify-p8a.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p8a.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 400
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

$ExeRel         = 'build/native/msvc-x64-debug/mcchajian_host.exe'
$Exe            = Join-Path $Root $ExeRel
$JavaClassesRel = 'java/rt/build/classes'
$JavaClasses    = Join-Path $Root $JavaClassesRel

# ---------------------------------------------------------------- 冻结基线
# 挂载命令（工作目录 = 仓库根；fixture 只读）
$AttachArgs  = '--store-attach "fixtures\world-20261209\region" --store-area 4 --probe 5 --fast'
$DefaultArgs = '40 --fast'

# 写入坐标（契约 store-write-v1 §3 写死；超平坦地表 y=-60 为草，y=-59 起为空气）
$WriteX = 5
$WriteY = -59
$WriteZ = 5

# 尺寸口径：chunks=16、每 chunk 24 sections、每 section 4096 blocks、每 block 2 bytes
$ChunksExpected   = 16
$BytesLiteral     = 3072
$BlocksExpected   = 262144

# 逐字冻结行
$DefaultAttachedLine  = '[storeview] attached=0'
$DefaultScanLine      = '[world] scan total=262144 diffs=0'
$AttachViewLine       = '[storeview] attached=1 chunks=16 bytes=3072 abi=2'
$AttachSampleLine     = '[storeview] sample (0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR'
$AttachCrosscheckLine = '[storeview] crosscheck diffs=0'
$AttachScanSkipLine   = '[world] scan skipped (store attached)'
$WriteLinePrefix      = '[storeview] write coord=(5,-59,5) '
$HoldMaxNs            = 50.0

# 正则
$StoreAttachRe  = '^\[store-attach\]\s+chunks=(\d+)\s+bytes=(\d+)(?:\s+base=(0x[0-9A-Fa-f]+))?\s*$'
$StoreViewAttRe = '^\[storeview\]\s+attached=(\d+)(?:\s+chunks=(\d+)\s+bytes=(\d+))?(?:\s+abi=(\d+))?\s*$'
$SampleRe       = '^\[storeview\]\s+sample\s+\(0,-64,0\)=(\S+)\s+\(5,-63,0\)=(\S+)\s+\(0,63,0\)=(\S+)\s*$'
$CrosscheckRe   = '^\[storeview\]\s+crosscheck\s+diffs=(\d+)\s*$'
$WriteRe        = '^\[storeview\]\s+write\s+coord=\((-?\d+),(-?\d+),(-?\d+)\)\s+prev=(-?\d+)\s+state=(-?\d+)\s+ok=(\d+)\s+readback=(-?\d+)\s*$'
$ScanTotalRe    = '^\[world\]\s+scan\s+total=(\d+)\s+diffs=(\d+)\s*$'
$StoreHoldRe    = '^\[hold\]\s+store-gettype\s+ns_per_op=(\d+(?:\.\d+)?)\b'

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P8a {
    param([string]$Msg)
    Write-Host ("[P8a] " + $Msg)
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

# 返回第一条匹配 $Pattern 的行的 0 基行号，找不到返回 -1
function Get-LineIndex {
    param([string]$Text, [string]$Pattern)
    $i = 0
    foreach ($ln in ($Text -split "`r?`n")) {
        if (([string]$ln).TrimEnd() -match $Pattern) { return $i }
        $i = $i + 1
    }
    return -1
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

# 解析 [storeview] attached 行（attached/chunks/bytes），失败返回 $null
function Get-StoreView {
    param([string]$Line)
    if ([string]::IsNullOrWhiteSpace($Line)) { return $null }
    $m = [regex]::Match($Line.TrimEnd(), $StoreViewAttRe)
    if (-not $m.Success) { return $null }
    $chunks = -1
    $bytes  = -1
    if ($m.Groups[2].Success) { $chunks = [int]$m.Groups[2].Value }
    if ($m.Groups[3].Success) { $bytes  = [long]$m.Groups[3].Value }
    return [pscustomobject]@{
        attached = [int]$m.Groups[1].Value
        chunks   = $chunks
        bytes    = $bytes
    }
}

# 解析 [storeview] write 行（coord/prev/state/ok/readback），失败返回 $null
function Get-StoreWrite {
    param([string]$Line)
    if ([string]::IsNullOrWhiteSpace($Line)) { return $null }
    $m = [regex]::Match($Line.TrimEnd(), $WriteRe)
    if (-not $m.Success) { return $null }
    return [pscustomobject]@{
        x        = [int]$m.Groups[1].Value
        y        = [int]$m.Groups[2].Value
        z        = [int]$m.Groups[3].Value
        prev     = [int]$m.Groups[4].Value
        state    = [int]$m.Groups[5].Value
        ok       = [int]$m.Groups[6].Value
        readback = [int]$m.Groups[7].Value
    }
}

# 从 [hold] store-gettype 行解析 ns_per_op，失败返回 $null
function Get-StoreHoldNs {
    param([string]$Line)
    if ($Line -match $StoreHoldRe) {
        $raw = $Matches[1]
        $v = 0.0
        if ([double]::TryParse($raw, [System.Globalization.NumberStyles]::Float,
                [System.Globalization.CultureInfo]::InvariantCulture, [ref]$v)) {
            return $v
        }
    }
    return $null
}

# ---------------------------------------------------------------- 归一化（断言 6）
# 只取"目标行"（契约判据行），并抹掉抖动项：
#   base=0x...（地址抖动）→ 去掉；ns_per_op=<数值>（性能抖动）→ ns_per_op=<n>
# 其余运行时行（[host] ticks= / [java] pluginTicks= ...）不参与确定性比较。
function Get-SigLines {
    param([string]$Text)
    $out = New-Object System.Collections.Generic.List[string]
    foreach ($ln in ($Text -split "`r?`n")) {
        $s = ([string]$ln).Trim()
        if ($s -eq '') { continue }
        if ($s -match '^\[store-attach\]\s+chunks=(\d+)\s+bytes=(\d+)(?:\s+base=0x[0-9A-Fa-f]+)?\s*$') {
            $out.Add(('[store-attach] chunks={0} bytes={1}' -f $Matches[1], $Matches[2]))
            continue
        }
        if ($s -match '^\[storeview\]\s') { $out.Add($s); continue }
        if ($s -match '^\[world\]\s+scan\s') { $out.Add($s); continue }
        if ($s -match '^\[hold\]\s+store-gettype\s') {
            $out.Add([regex]::Replace($s, 'ns_per_op=\d+(?:\.\d+)?', 'ns_per_op=<n>'))
            continue
        }
    }
    return $out
}

function Compare-Sig {
    param([object]$A, [object]$B)
    $la = @($A)
    $lb = @($B)
    $n = [Math]::Min($la.Count, $lb.Count)
    for ($i = 0; $i -lt $n; $i++) {
        if (-not [string]::Equals([string]$la[$i], [string]$lb[$i], [System.StringComparison]::Ordinal)) {
            return [pscustomobject]@{
                Ok = $false
                Detail = ("first diff at line {0}: run1='{1}' run2='{2}'" -f $i, $la[$i], $lb[$i])
            }
        }
    }
    if ($la.Count -ne $lb.Count) {
        return [pscustomobject]@{
            Ok = $false
            Detail = ("line count differs: run1={0} run2={1}" -f $la.Count, $lb.Count)
        }
    }
    return [pscustomobject]@{ Ok = $true; Detail = ("{0} lines equal" -f $la.Count) }
}

# ---------------------------------------------------------------- 可选：ensure-bom
if (-not $SkipBuild) {
    if (Get-Command bash -ErrorAction SilentlyContinue) {
        $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
        Set-CmdOut 'ensure-bom' $bomOut
        Write-P8a ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
    } else {
        Write-P8a 'bom: bash not found, skip ensure-bom (tolerated)'
    }
}

# ---------------------------------------------------------------- 断言 1：build-native + build-java-rt
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P8a 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P8a ("build: build-native exit={0}" -f $bn.ExitCode)

    Write-P8a 'build: build-java-rt.ps1'
    $bj = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $bj.Output
    Write-P8a ("build: build-java-rt exit={0}" -f $bj.ExitCode)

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

# ---------------------------------------------------------------- 运行 A1：挂载（断言 2/3/4/7）
Write-P8a 'run: --store-attach "fixtures\world-20261209\region" --store-area 4 --probe 5 --fast  (attach #1)'
$rA1 = Invoke-HostRun -Arguments $AttachArgs -OutKey 'run-attach-1'

$svLineA1  = Get-FirstLine $rA1.Combined '^\[storeview\]\s+attached='
$svA1      = Get-StoreView $svLineA1
$smpLineA1 = Get-FirstLine $rA1.Combined '^\[storeview\]\s+sample\s'
$smpMA1    = [regex]::Match(([string]$smpLineA1).TrimEnd(), $SampleRe)
$xcLineA1  = Get-FirstLine $rA1.Combined '^\[storeview\]\s+crosscheck\s+diffs='
$xcMA1     = [regex]::Match(([string]$xcLineA1).TrimEnd(), $CrosscheckRe)
$wrLineA1  = Get-FirstLine $rA1.Combined '^\[storeview\]\s+write\s+coord='
$wrA1      = Get-StoreWrite $wrLineA1
$shLineA1  = Get-FirstLine $rA1.Combined '^\[hold\]\s+store-gettype\s+ns_per_op='
$shNsA1    = Get-StoreHoldNs $shLineA1

# ---------------------------------------------------------------- 运行 B1：不挂载（断言 5）
Write-P8a 'run: 40 --fast  (non-attach #1)'
$rB1 = Invoke-HostRun -Arguments $DefaultArgs -OutKey 'run-default-1'

$attachWithoutProbe = $AttachArgs.Replace(' --probe ', ' --no-probe ')
$rNoProbe = Invoke-HostRun -Arguments $attachWithoutProbe -OutKey 'run-attach-no-probe'

$bAttached1 = Get-FirstLine $rB1.Combined '^\[storeview\]\s+attached='
$bView1     = Get-StoreView $bAttached1
$bScan1     = Get-FirstLine $rB1.Combined '^\[world\]\s+scan\s+total='
$bScanM1    = [regex]::Match(([string]$bScan1).TrimEnd(), $ScanTotalRe)

# ---------------------------------------------------------------- 运行 A2/B2：确定性（断言 6）
Write-P8a 'run: --store-attach ... --fast  (attach #2)'
$rA2 = Invoke-HostRun -Arguments $AttachArgs -OutKey 'run-attach-2'

Write-P8a 'run: 40 --fast  (non-attach #2)'
$rB2 = Invoke-HostRun -Arguments $DefaultArgs -OutKey 'run-default-2'

# ---------------------------------------------------------------- 断言 2：挂载 四条逐字 + 字段
$c2exit = (-not $rA1.TimedOut) -and ($rA1.ExitCode -eq 0)
$ex2 = Test-ExactLines -Text $rA1.Combined -Expected @($AttachViewLine, $AttachSampleLine, $AttachCrosscheckLine, $AttachScanSkipLine)
$c2view = ($null -ne $svA1) -and ($svA1.attached -eq 1) -and ($svA1.chunks -eq $ChunksExpected) -and ($svA1.bytes -eq $BytesLiteral)
$c2sample = $smpMA1.Success -and ($smpMA1.Groups[1].Value -ceq 'BEDROCK') -and `
            ($smpMA1.Groups[2].Value -ceq 'DIRT') -and ($smpMA1.Groups[3].Value -ceq 'AIR')
$c2xc = $xcMA1.Success -and ([int]$xcMA1.Groups[1].Value -eq 0)
$c2skip = (Get-FirstLine $rA1.Combined '^\[world\]\s+scan\s+skipped') -ne ''
$c2noScan = (Get-FirstLine $rA1.Combined '^\[world\]\s+scan\s+total=') -eq ''
$p2 = $c2exit -and $ex2.Ok -and $c2view -and $c2sample -and $c2xc -and $c2skip -and $c2noScan
$d2 = ("exitOk={0}(exit {1}) attachedLine='{2}' attachedFields={3}; sample='{4}' tri={5}; crosscheck='{6}' diffs0={7}; skipLine present={8}; scanTotal absent={9}" -f `
    $c2exit, $rA1.ExitCode, $svLineA1, $c2view, $smpLineA1, $c2sample, $xcLineA1, $c2xc, $c2skip, $c2noScan)
if (-not $ex2.Ok) { $d2 = $d2 + '; missing: ' + (@($ex2.Missing) -join ' | ') }

# ---------------------------------------------------------------- 断言 3：写行（核心：prev != state）
$c3present = ($null -ne $wrA1)
$c3prefix  = $false
if ($c3present) { $c3prefix = $wrLineA1.TrimEnd().StartsWith($WriteLinePrefix) }
$c3coord   = ($null -ne $wrA1) -and ($wrA1.x -eq $WriteX) -and ($wrA1.y -eq $WriteY) -and ($wrA1.z -eq $WriteZ)
$c3ok      = ($null -ne $wrA1) -and ($wrA1.ok -eq 1)
# 空心断言检测：写入前值必须不同于写入值，否则"本来就是这个方块"
$c3prev    = ($null -ne $wrA1) -and ($wrA1.prev -ne $wrA1.state)
$c3rb      = ($null -ne $wrA1) -and ($wrA1.state -eq $wrA1.readback)
$p3 = $c3present -and $c3prefix -and $c3coord -and $c3ok -and $c3prev -and $c3rb
$d3 = ("line='{0}' present={1} coord={2} ok={3} prev={4} state={5} readback={6} prev!=state:{7} state==readback:{8}" -f `
    $wrLineA1, $c3present, $c3coord, $c3ok, `
    $(if ($null -ne $wrA1) { $wrA1.prev } else { 'n/a' }), `
    $(if ($null -ne $wrA1) { $wrA1.state } else { 'n/a' }), `
    $(if ($null -ne $wrA1) { $wrA1.readback } else { 'n/a' }), $c3prev, $c3rb)
if ($c3present -and (-not $c3prev)) {
    $d3 = $d3 + '; VACUOUS: write coord already had state <n> (pick a cell whose prev != state)'
}

# ---------------------------------------------------------------- 断言 4：ns_per_op <= 50
$c4present = ($shLineA1 -ne '') -and ($null -ne $shNsA1)
$c4fast = $false
if ($null -ne $shNsA1) { $c4fast = ($shNsA1 -le $HoldMaxNs) }
$p4 = $c4present -and $c4fast
$d4 = ("line='{0}' present={1} ns={2} <= {3}: {4}" -f `
    $shLineA1, $c4present, $(if ($null -ne $shNsA1) { $shNsA1 } else { 'n/a' }), $HoldMaxNs, $c4fast)

# ---------------------------------------------------------------- 断言 5：不挂载（且无写行）
$c5exit = (-not $rB1.TimedOut) -and ($rB1.ExitCode -eq 0)
$ex5 = Test-ExactLines -Text $rB1.Combined -Expected @($DefaultAttachedLine, $DefaultScanLine)
$c5view = ($null -ne $bView1) -and ($bView1.attached -eq 0)
$c5scan = $bScanM1.Success -and ([int]$bScanM1.Groups[1].Value -eq $BlocksExpected) -and `
          ([int]$bScanM1.Groups[2].Value -eq 0)
# 分支隔离：不挂载时写探针不得进入
$c5nowrite = -not $rB1.Combined.Contains('[storeview] write')
$disabledAttach = (-not $rNoProbe.TimedOut) -and ($rNoProbe.ExitCode -eq 0) -and `
    $rNoProbe.Combined.Contains('[storeview] attached=1') -and `
    (-not $rNoProbe.Combined.Contains('[storeview] write'))
$p5 = $c5exit -and $ex5.Ok -and $c5view -and $c5scan -and $c5nowrite -and $disabledAttach
$d5 = ("exitOk={0}(exit {1}) attachedLine='{2}' attached0={3}; scanLine='{4}' total={5} diffs={6} fields={7}; no write line={8}" -f `
    $c5exit, $rB1.ExitCode, $bAttached1, $c5view, $bScan1, `
    $(if ($bScanM1.Success) { $bScanM1.Groups[1].Value } else { 'n/a' }), `
    $(if ($bScanM1.Success) { $bScanM1.Groups[2].Value } else { 'n/a' }), $c5scan, $c5nowrite)
$d5 += "; attached with --no-probe suppresses write=$disabledAttach"
if (-not $ex5.Ok) { $d5 = $d5 + '; missing: ' + (@($ex5.Missing) -join ' | ') }

# ---------------------------------------------------------------- 断言 6：确定性（挂载 ×2 / 不挂载 ×2）
$sigA1 = @(Get-SigLines $rA1.Combined)
$sigA2 = @(Get-SigLines $rA2.Combined)
$sigB1 = @(Get-SigLines $rB1.Combined)
$sigB2 = @(Get-SigLines $rB2.Combined)

$cmpA = Compare-Sig $sigA1 $sigA2
$cmpB = Compare-Sig $sigB1 $sigB2
# 签名非空（防"两边都空 ⇒ 相等"的假通过）：挂载至少 6 行、不挂载至少 2 行
$c6thickA = ($sigA1.Count -ge 6) -and ($sigA2.Count -ge 6)
$c6thickB = ($sigB1.Count -ge 2) -and ($sigB2.Count -ge 2)
# 挂载签名里必须真的含写行与 crosscheck 行（否则"确定性"没覆盖新契约）
$c6coverA = ($null -ne (Get-StoreWrite (Get-FirstLine (($sigA1 -join "`n")) '^\[storeview\]\s+write\s+coord='))) -and `
            ((Get-FirstLine (($sigA1 -join "`n")) '^\[storeview\]\s+crosscheck\s+diffs=') -ne '')
$p6 = $cmpA.Ok -and $cmpB.Ok -and $c6thickA -and $c6thickB -and $c6coverA
$d6 = ("attach runs: {0} vs {1} lines equal={2}; nonattach runs: {3} vs {4} lines equal={5}; cover(write+crosscheck in attach sig)={6}" -f `
    $sigA1.Count, $sigA2.Count, $cmpA.Ok, $sigB1.Count, $sigB2.Count, $cmpB.Ok, $c6coverA)
if (-not $cmpA.Ok) { $d6 = $d6 + '; attach ' + $cmpA.Detail }
if (-not $cmpB.Ok) { $d6 = $d6 + '; nonattach ' + $cmpB.Detail }

# ---------------------------------------------------------------- 断言 7：顺序 crosscheck 先于 write
$idxXc  = Get-LineIndex $rA1.Combined '^\[storeview\]\s+crosscheck\s+diffs='
$idxWr  = Get-LineIndex $rA1.Combined '^\[storeview\]\s+write\s+coord='
$idxXc2 = Get-LineIndex $rA2.Combined '^\[storeview\]\s+crosscheck\s+diffs='
$idxWr2 = Get-LineIndex $rA2.Combined '^\[storeview\]\s+write\s+coord='
$c7run1 = ($idxXc -ge 0) -and ($idxWr -ge 0) -and ($idxXc -lt $idxWr)
$c7run2 = ($idxXc2 -ge 0) -and ($idxWr2 -ge 0) -and ($idxXc2 -lt $idxWr2)
$p7 = $c7run1 -and $c7run2
$d7 = ("run1: crosscheck@line {0} < write@line {1}: {2}; run2: crosscheck@line {3} < write@line {4}: {5}" -f `
    $idxXc, $idxWr, $c7run1, $idxXc2, $idxWr2, $c7run2)

# ---------------------------------------------------------------- 断言 8：回归 g1/g3a/p5b/p6c/p6d/p7c
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P8a ("regress: {0} -SkipBuild -NoRegress" -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild', '-NoRegress')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return [pscustomobject]@{ Ok = $text.Contains($Expect); ExitCode = $r.ExitCode }
}

if ($NoRegress) {
    Write-P8a 'regress skipped (-NoRegress)'
    $p8 = $true
    $d8 = 'skipped (-NoRegress)'
} else {
    $g1  = Test-Regress -Name 'g1'  -Script 'verify-g1.ps1'  -Expect 'RESULT: PASS (9/9'
    $g3  = Test-Regress -Name 'g3a' -Script 'verify-g3a.ps1' -Expect 'RESULT: PASS (8/8'
    $p5b = Test-Regress -Name 'p5b' -Script 'verify-p5b.ps1' -Expect 'RESULT: PASS (8/8'
    $p6c = Test-Regress -Name 'p6c' -Script 'verify-p6c.ps1' -Expect 'RESULT: PASS (7/7'
    $p6d = Test-Regress -Name 'p6d' -Script 'verify-p6d.ps1' -Expect 'RESULT: PASS (7/7'
    $p7c = Test-Regress -Name 'p7c' -Script 'verify-p7c.ps1' -Expect 'RESULT: PASS (8/8'
    $p8 = $g1.Ok -and $g3.Ok -and $p5b.Ok -and $p6c.Ok -and $p6d.Ok -and $p7c.Ok
    $d8 = ("g1 9/9={0}(exit {1}) g3a 8/8={2}(exit {3}) p5b 8/8={4}(exit {5}) p6c 7/7={6}(exit {7}) p6d 7/7={8}(exit {9}) p7c 8/8={10}(exit {11})" -f `
        $g1.Ok, $g1.ExitCode, $g3.Ok, $g3.ExitCode, $p5b.Ok, $p5b.ExitCode, `
        $p6c.Ok, $p6c.ExitCode, $p6d.Ok, $p6d.ExitCode, $p7c.Ok, $p7c.ExitCode)
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'       $p1 $d1 @('build-native','build-java-rt')
Add-Check 2 'attach'      $p2 $d2 @('run-attach-1')
Add-Check 3 'write'       $p3 $d3 @('run-attach-1')
Add-Check 4 'faststore'   $p4 $d4 @('run-attach-1')
Add-Check 5 'nonattach'   $p5 $d5 @('run-default-1')
Add-Check 6 'determinism' $p6 $d6 @('run-attach-2','run-default-2')
Add-Check 7 'order'       $p7 $d7 @('run-attach-1','run-attach-2')
Add-Check 8 'regression'  $p8 $d8 @('verify-g1','verify-g3a','verify-p5b','verify-p6c','verify-p6d','verify-p7c')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P8a ("{0}/{1} {2,-12} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P8a ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P8a ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P8a ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P8a '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P8a ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P8a ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P8a ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P8a '| <no output>' }
        foreach ($l in $tail) { Write-P8a ("| " + $l) }
    }
}

exit 1