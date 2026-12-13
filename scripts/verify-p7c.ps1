#Requires -Version 5.1
# ============================================================
#  P7c 自动验收脚本（store 视图接真实存档）
#
#  依据：tools/verify/p7c-spec.md
#  被测产物：build/native/msvc-x64-debug/mcchajian_host.exe
#  只读 fixture：fixtures/world-20261209/region（脚本对 fixtures/** 只读，绝不写入）
#
#  两套运行（stdout+stderr 合并后按文本断言）：
#    B) 不挂载： mcchajian_host.exe 40 --fast
#         [storeview] attached=0
#         [world] scan total=262144 diffs=0
#    A) 挂载：   mcchajian_host.exe --store-attach "fixtures\world-20261209\region" --store-area 4 5 --fast
#         [store-attach] chunks=16 bytes=3072 base=0x...
#         [store-attach] world chunks=16 blocks=262144
#         [storeview] attached=1 chunks=16 bytes=3072 abi=2
#         [storeview] sample (0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR
#         [storeview] crosscheck diffs=0
#         [world] scan skipped (store attached)
#         [hold] store-gettype ns_per_op=<x> ops=1000000
#
#  流程：
#    1) bash scripts/ensure-bom.sh                        （容错）
#    2) build-native + build-java-rt                      （断言 1，可 -SkipBuild）
#    3) 宿主 40 --fast ×1（不挂载）                        （断言 2）
#    4) 宿主 --store-attach ... --fast ×1（挂载）          （断言 3/4/5/6/7）
#    5) verify-g1/g3a/p5b/p6c/p6d -SkipBuild -NoRegress    （断言 8 回归）
#
#  断言（8 条）：
#    1 build        build-native 与 build-java-rt 均 exit=0
#                   （-SkipBuild 时判 exe 与 java/rt/build/classes 下的 .class 存在）
#    2 nonattach    不挂载：`[storeview] attached=0` 且 `[world] scan total=262144 diffs=0`
#                   （逐字 + 字段解析），exit=0
#    3 attach       `[store-attach] chunks=16 bytes=3072`（允许 base=... 尾随）
#                   与 `[storeview] attached=1 chunks=16 bytes=3072 abi=2`（逐字），exit=0
#    4 sample       挂载 sample 三值精确：(0,-64,0)=BEDROCK、(5,-63,0)=DIRT、(0,63,0)=AIR
#    5 crosscheck   `[storeview] crosscheck diffs=0` 且 `[world] scan skipped (store attached)`，
#                   且挂载运行中不出现 `[world] scan total=`
#    6 faststore    `[hold] store-gettype ns_per_op=<x>` 存在且 x <= 50
#    7 bytes        由输出解析 bytes，断言 == 16*24*8（== 3072，v2 指针表）；两行 bytes 一致
#    8 regression   g1 9/9、g3a 8/8、p5b 8/8、p6c 7/7、p6d 7/7（均 -SkipBuild -NoRegress）
#
#  输出：[P7c] n/8 <名称> PASS/FAIL，末行 RESULT: PASS (8/8, Xs) 或 RESULT: FAIL (...)
#        exit 0 / 1。失败时打印相关命令输出尾部 40 行。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p7c.ps1
#    powershell ... -File scripts/verify-p7c.ps1 -SkipBuild
#    powershell ... -File scripts/verify-p7c.ps1 -SkipBuild -TimeoutSec 300 -MaxTotalSec 400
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
$AttachArgs = '--store-attach "fixtures\world-20261209\region" --store-area 4 5 --fast'
$DefaultArgs = '40 --fast'

# 尺寸口径：chunks=16、每 chunk 24 sections、每 section 4096 blocks、每 block 2 bytes
$ChunksExpected   = 16
$SectionsPerChunk = 24
$BytesPerSlot     = 8                              # v2：每槽一个 u64 段指针
$BytesExpected    = $ChunksExpected * $SectionsPerChunk * $BytesPerSlot   # 3072
$BytesLiteral     = 3072
$BlocksExpected   = 262144

# 逐字冻结行
$DefaultAttachedLine  = '[storeview] attached=0'
$DefaultScanLine      = '[world] scan total=262144 diffs=0'
$AttachViewLine       = '[storeview] attached=1 chunks=16 bytes=3072 abi=2'
$AttachSampleLine     = '[storeview] sample (0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR'
$AttachCrosscheckLine = '[storeview] crosscheck diffs=0'
$AttachScanSkipLine   = '[world] scan skipped (store attached)'
$HoldMaxNs            = 50.0

# 正则（挂载行允许 base=... 尾随）
$StoreAttachRe  = '^\[store-attach\]\s+chunks=(\d+)\s+bytes=(\d+)(?:\s+base=(0x[0-9A-Fa-f]+))?\s*$'
$StoreViewAttRe = '^\[storeview\]\s+attached=(\d+)(?:\s+chunks=(\d+)\s+bytes=(\d+))?(?:\s+abi=(\d+))?\s*$'
$SampleRe       = '^\[storeview\]\s+sample\s+\(0,-64,0\)=(\S+)\s+\(5,-63,0\)=(\S+)\s+\(0,63,0\)=(\S+)\s*$'
$CrosscheckRe   = '^\[storeview\]\s+crosscheck\s+diffs=(\d+)\s*$'
$ScanTotalRe    = '^\[world\]\s+scan\s+total=(\d+)\s+diffs=(\d+)\s*$'
$StoreHoldRe    = '^\[hold\]\s+store-gettype\s+ns_per_op=(\d+(?:\.\d+)?)\b'

# 每条命令的输出（供失败时贴尾部）
$script:CmdOut = @{}

function Write-P7c {
    param([string]$Msg)
    Write-Host ("[P7c] " + $Msg)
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

# 解析 [store-attach] 行（chunks/bytes），失败返回 $null
function Get-StoreAttach {
    param([string]$Line)
    if ([string]::IsNullOrWhiteSpace($Line)) { return $null }
    $m = [regex]::Match($Line.TrimEnd(), $StoreAttachRe)
    if (-not $m.Success) { return $null }
    return [pscustomobject]@{
        chunks = [int]$m.Groups[1].Value
        bytes  = [long]$m.Groups[2].Value
        base   = [string]$m.Groups[3].Value
    }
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
    if ($m.Groups[3].Success) { $bytes = [long]$m.Groups[3].Value }
    return [pscustomobject]@{
        attached = [int]$m.Groups[1].Value
        chunks   = $chunks
        bytes    = $bytes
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

# ---------------------------------------------------------------- 可选：ensure-bom
$bash = Get-Command bash -ErrorAction SilentlyContinue
if ($bash) {
    $bomOut = & bash 'scripts/ensure-bom.sh' 2>&1 | ForEach-Object { [string]$_ }
    Set-CmdOut 'ensure-bom' $bomOut
    Write-P7c ("bom: ensure-bom.sh exit={0}" -f $LASTEXITCODE)
} else {
    Write-P7c 'bom: bash not found, skip ensure-bom (tolerated)'
}

# ---------------------------------------------------------------- 断言 1：build-native + build-java-rt
$p1 = $false; $d1 = ''
if (-not $SkipBuild) {
    Write-P7c 'build: build-native.ps1'
    $bn = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-native.ps1')
    Set-CmdOut 'build-native' $bn.Output
    Write-P7c ("build: build-native exit={0}" -f $bn.ExitCode)

    Write-P7c 'build: build-java-rt.ps1'
    $bj = Invoke-PsFile -Path (Join-Path $Root 'scripts/build-java-rt.ps1')
    Set-CmdOut 'build-java-rt' $bj.Output
    Write-P7c ("build: build-java-rt exit={0}" -f $bj.ExitCode)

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

# ---------------------------------------------------------------- 断言 2：不挂载 40 --fast
Write-P7c 'run: 40 --fast  (non-attach)'
$rB = Invoke-HostRun -Arguments $DefaultArgs -OutKey 'run-default'

$bAttached = Get-FirstLine $rB.Combined '^\[storeview\]\s+attached='
$bView     = Get-StoreView $bAttached
$bScan     = Get-FirstLine $rB.Combined '^\[world\]\s+scan\s+total='
$bScanM    = [regex]::Match(([string]$bScan).TrimEnd(), $ScanTotalRe)

$c2exit = (-not $rB.TimedOut) -and ($rB.ExitCode -eq 0)
$ex2a = Test-ExactLines -Text $rB.Combined -Expected @($DefaultAttachedLine)
$ex2b = Test-ExactLines -Text $rB.Combined -Expected @($DefaultScanLine)
$c2view = ($null -ne $bView) -and ($bView.attached -eq 0)
$c2scan = $bScanM.Success -and ([int]$bScanM.Groups[1].Value -eq $BlocksExpected) -and `
          ([int]$bScanM.Groups[2].Value -eq 0)
$p2 = $c2exit -and $ex2a.Ok -and $ex2b.Ok -and $c2view -and $c2scan
$d2 = ("exitOk={0}(exit {1}) attachedLine='{2}' fields={3}; scanLine='{4}' total={5} diffs={6} fields={7}" -f `
    $c2exit, $rB.ExitCode, $bAttached, $c2view, $bScan, `
    $(if ($bScanM.Success) { $bScanM.Groups[1].Value } else { 'n/a' }), `
    $(if ($bScanM.Success) { $bScanM.Groups[2].Value } else { 'n/a' }), $c2scan)
$d2missing = @($ex2a.Missing) + @($ex2b.Missing)
if ($d2missing.Count -gt 0) { $d2 = $d2 + '; missing: ' + ($d2missing -join ' | ') }

# ---------------------------------------------------------------- 断言 3/4/5/6/7：挂载 --store-attach
Write-P7c 'run: --store-attach "fixtures\world-20261209\region" --store-area 4 5 --fast  (attach)'
$rA = Invoke-HostRun -Arguments $AttachArgs -OutKey 'run-attach'

$saLine   = Get-FirstLine $rA.Combined '^\[store-attach\]\s+chunks='
$sa       = Get-StoreAttach $saLine
$svLine   = Get-FirstLine $rA.Combined '^\[storeview\]\s+attached='
$sv       = Get-StoreView $svLine
$smpLine  = Get-FirstLine $rA.Combined '^\[storeview\]\s+sample\s'
$smpM     = [regex]::Match(([string]$smpLine).TrimEnd(), $SampleRe)
$xcLine   = Get-FirstLine $rA.Combined '^\[storeview\]\s+crosscheck\s+diffs='
$xcM      = [regex]::Match(([string]$xcLine).TrimEnd(), $CrosscheckRe)
$skipLine = Get-FirstLine $rA.Combined '^\[world\]\s+scan\s+skipped'
$badScan  = Get-FirstLine $rA.Combined '^\[world\]\s+scan\s+total='
$shLine   = Get-FirstLine $rA.Combined '^\[hold\]\s+store-gettype\s+ns_per_op='
$shNs     = Get-StoreHoldNs $shLine

# 断言 3：两行尺寸行（store-attach 允许 base= 尾随；storeview 逐字）
$c3exit = (-not $rA.TimedOut) -and ($rA.ExitCode -eq 0)
$ex3view = Test-ExactLines -Text $rA.Combined -Expected @($AttachViewLine)
$c3attach = ($null -ne $sa) -and ($sa.chunks -eq $ChunksExpected) -and ($sa.bytes -eq $BytesLiteral)
$p3 = $c3exit -and $c3attach -and $ex3view.Ok
$d3 = ("exitOk={0}(exit {1}) store-attach='{2}' chunks={3} bytes={4}; storeview='{5}' exact={6}" -f `
    $c3exit, $rA.ExitCode, $saLine, `
    $(if ($null -ne $sa) { $sa.chunks } else { 'n/a' }), `
    $(if ($null -ne $sa) { $sa.bytes } else { 'n/a' }), $svLine, $ex3view.Ok)
if (-not $ex3view.Ok) { $d3 = $d3 + '; missing: ' + (@($ex3view.Missing) -join ' | ') }

# 断言 4：sample 三值精确（逐字 + 三值解析）
$ex4 = Test-ExactLines -Text $rA.Combined -Expected @($AttachSampleLine)
$c4tri = $smpM.Success -and ($smpM.Groups[1].Value -ceq 'BEDROCK') -and `
         ($smpM.Groups[2].Value -ceq 'DIRT') -and ($smpM.Groups[3].Value -ceq 'AIR')
$p4 = $ex4.Ok -and $c4tri
$d4 = ("sample='{0}' exact={1} tri={2}" -f $smpLine, $ex4.Ok, $c4tri)
if (-not $ex4.Ok) { $d4 = $d4 + '; missing: ' + (@($ex4.Missing) -join ' | ') }

# 断言 5：crosscheck diffs=0 且 scan 已跳过（且挂载运行不出现 scan total=）
$ex5 = Test-ExactLines -Text $rA.Combined -Expected @($AttachCrosscheckLine, $AttachScanSkipLine)
$c5xc = $xcM.Success -and ([int]$xcM.Groups[1].Value -eq 0)
$c5skip = ($skipLine -ne '') -and ($badScan -eq '')
$p5 = $ex5.Ok -and $c5xc -and $c5skip
$d5 = ("crosscheck='{0}' diffs0={1}; scanSkipped='{2}' present={3}; scanTotalLines in attach='{4}' absent={5}" -f `
    $xcLine, $c5xc, $skipLine, ($skipLine -ne ''), $badScan, ($badScan -eq ''))
if (-not $ex5.Ok) { $d5 = $d5 + '; missing: ' + (@($ex5.Missing) -join ' | ') }

# 断言 6：[hold] store-gettype ns_per_op <= 50
$c6present = ($shLine -ne '') -and ($null -ne $shNs)
$c6fast = $false
if ($null -ne $shNs) { $c6fast = ($shNs -le $HoldMaxNs) }
$p6 = $c6present -and $c6fast
$d6 = ("line='{0}' present={1} ns={2} <= {3}: {4}" -f `
    $shLine, $c6present, $(if ($null -ne $shNs) { $shNs } else { 'n/a' }), $HoldMaxNs, $c6fast)

# 断言 7：字节自洽 bytes == 16*24*8（v2 段指针表）
$bAttachOk = ($null -ne $sa) -and ($sa.bytes -eq $BytesExpected)
$bViewOk   = ($null -ne $sv) -and ($sv.attached -eq 1) -and ($sv.chunks -eq $ChunksExpected) -and `
             ($sv.bytes -eq $BytesExpected)
$bConsist  = ($null -ne $sa) -and ($null -ne $sv) -and ($sa.chunks -eq $sv.chunks) -and `
             ($sa.bytes -eq $sv.bytes)
$bFormula  = ($BytesExpected -eq $BytesLiteral)
$p7 = $bAttachOk -and $bViewOk -and $bConsist -and $bFormula
$d7 = ("bytes(store-attach)={0}; bytes(storeview)={1}; expected={2}*{3}*{4}={5} (=={6}:{7}); chunks equal={8}; bytes equal={9}" -f `
    $(if (-not $bAttachOk) { 'n/a' } else { $sa.bytes }), `
    $(if (-not $bViewOk) { 'n/a' } else { $sv.bytes }), `
    $ChunksExpected, $SectionsPerChunk, $BytesPerSlot, $BytesExpected, `
    $BytesLiteral, $bFormula, $bConsist, (($null -ne $sa) -and ($null -ne $sv) -and ($sa.bytes -eq $sv.bytes)))

# ---------------------------------------------------------------- 断言 8：回归 g1/g3a/p5b/p6c/p6d
function Test-Regress {
    param([string]$Name, [string]$Script, [string]$Expect)
    Write-P7c ("regress: {0} -SkipBuild -NoRegress" -f $Script)
    $r = Invoke-PsFile -Path (Join-Path $Root ('scripts/' + $Script)) -ArgList @('-SkipBuild', '-NoRegress')
    Set-CmdOut ('verify-' + $Name) $r.Output
    $text = ($r.Output -join "`n")
    return [pscustomobject]@{ Ok = $text.Contains($Expect); ExitCode = $r.ExitCode }
}

if ($NoRegress) {
    Write-P7c 'regress skipped (-NoRegress)'
    $p8 = $true
    $d8 = 'skipped (-NoRegress)'
} else {
    $g1  = Test-Regress -Name 'g1'  -Script 'verify-g1.ps1'  -Expect 'RESULT: PASS (9/9'
    $g3  = Test-Regress -Name 'g3a' -Script 'verify-g3a.ps1' -Expect 'RESULT: PASS (8/8'
    $p5b = Test-Regress -Name 'p5b' -Script 'verify-p5b.ps1' -Expect 'RESULT: PASS (8/8'
    $p6c = Test-Regress -Name 'p6c' -Script 'verify-p6c.ps1' -Expect 'RESULT: PASS (7/7'
    $p6d = Test-Regress -Name 'p6d' -Script 'verify-p6d.ps1' -Expect 'RESULT: PASS (7/7'
    $p8 = $g1.Ok -and $g3.Ok -and $p5b.Ok -and $p6c.Ok -and $p6d.Ok
    $d8 = ("g1 9/9={0}(exit {1}) g3a 8/8={2}(exit {3}) p5b 8/8={4}(exit {5}) p6c 7/7={6}(exit {7}) p6d 7/7={8}(exit {9})" -f `
        $g1.Ok, $g1.ExitCode, $g3.Ok, $g3.ExitCode, $p5b.Ok, $p5b.ExitCode, `
        $p6c.Ok, $p6c.ExitCode, $p6d.Ok, $p6d.ExitCode)
}

# ---------------------------------------------------------------- 汇总
$checks = New-Object System.Collections.Generic.List[object]
function Add-Check {
    param([int]$Idx, [string]$Name, [bool]$Pass, [string]$Detail, [string[]]$CmdKeys)
    $checks.Add([pscustomobject]@{ Idx = $Idx; Name = $Name; Pass = $Pass; Detail = $Detail; CmdKeys = $CmdKeys })
}

Add-Check 1 'build'       $p1 $d1 @('build-native','build-java-rt')
Add-Check 2 'nonattach'   $p2 $d2 @('run-default')
Add-Check 3 'attach'      $p3 $d3 @('run-attach')
Add-Check 4 'sample'      $p4 $d4 @('run-attach')
Add-Check 5 'crosscheck'  $p5 $d5 @('run-attach')
Add-Check 6 'faststore'   $p6 $d6 @('run-attach')
Add-Check 7 'bytes'       $p7 $d7 @('run-attach')
Add-Check 8 'regression'  $p8 $d8 @('verify-g1','verify-g3a','verify-p5b','verify-p6c','verify-p6d')

Write-Host ''
$total = $checks.Count
foreach ($c in $checks) {
    $status = 'FAIL'
    if ($c.Pass) { $status = 'PASS' }
    Write-P7c ("{0}/{1} {2,-12} {3}" -f $c.Idx, $total, $c.Name, $status)
}

$passed = @($checks | Where-Object { $_.Pass }).Count
$elapsedSec = $script:TotalSw.Elapsed.TotalSeconds
$budgetOk = ($elapsedSec -lt $MaxTotalSec)
$totalStr = ("{0:N1}s" -f $elapsedSec)
$allOk = ($passed -eq $total) -and $budgetOk

Write-Host ''
if ($allOk) {
    Write-P7c ("RESULT: PASS ({0}/{1}, {2})" -f $passed, $total, $totalStr)
    exit 0
}

Write-P7c ("RESULT: FAIL ({0}/{1}, {2})" -f $passed, $total, $totalStr)
if (-not $budgetOk) {
    Write-P7c ("GATE  total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $elapsedSec, $MaxTotalSec)
}
Write-P7c '--- FAIL DETAILS ---'

if (-not (Test-Path $Exe)) { Write-P7c ("missing artifact: {0}" -f $ExeRel) }

foreach ($c in $checks) {
    if (-not $c.Pass) {
        Write-P7c ("MISS  {0}. {1}  ({2})" -f $c.Idx, $c.Name, $c.Detail)
    }
}

$shown = @{}
foreach ($c in $checks) {
    if ($c.Pass) { continue }
    foreach ($key in $c.CmdKeys) {
        if ($shown.ContainsKey($key)) { continue }
        $shown[$key] = $true
        Write-P7c ("--- last 40 lines: {0} ---" -f $key)
        $lines = @()
        if ($script:CmdOut.ContainsKey($key)) { $lines = @($script:CmdOut[$key]) }
        $tail = @($lines | Where-Object { $_ -ne '' } | Select-Object -Last 40)
        if ($tail.Count -eq 0) { Write-P7c '| <no output>' }
        foreach ($l in $tail) { Write-P7c ("| " + $l) }
    }
}

exit 1