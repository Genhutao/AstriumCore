#Requires -Version 5.1
# ============================================================
#  verify-p11.ps1 —— P11 门禁：Anvil 写回（持久化）往返
#
#  判据（契约 docs/contracts/anvil-write-v1.md §4）：
#    1 build        build-native 成功（-SkipBuild 判产物）
#    2 roundtrip    「不改写回」→ 重读 hash == 0x1194D730C7995FD2 且 strhash == 0x993B81BCC9028257
#    3 storehash    写出的 region 重新 store-load 后 storehash == 0x054AFADE1715A722
#    4 fixture      目标含 world-20261209（含大小写变体）一律拒绝；原件 sha256 不变
#    5 mutate       改 1 格写回后，重读 storehash == 内存 storehash（0xE8C3DFB4E3901D24）
#    6 determinism  两次「不改写回」的 hash/strhash 一致
#    7 regression   g1/g3a/p3c/p4a（-SkipBuild -NoRegress）
#
#  用法：
#    powershell -File scripts/verify-p11.ps1 [-SkipBuild] [-NoRegress]
# ============================================================
param(
    [switch]$SkipBuild,
    [switch]$NoRegress,
    [int]$TimeoutSec = 300,
    [int]$MaxTotalSec = 500
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot

# ---- 构建就绪检查（并发构建期间等待宿主/DLL 可读；仅前置等待，不改变任何断言）----
. (Join-Path $PSScriptRoot 'build-lib.ps1')
$null = Wait-BuildArtifactsReady -Root $Root -Tag ([System.IO.Path]::GetFileNameWithoutExtension($PSCommandPath)) `
    -RelPaths @('build/native/msvc-x64-debug/mcchajian_host.exe', 'build/native/msvc-x64-debug/mcchajian_bridge.dll') -TimeoutSec 60
$Scripts = Join-Path $Root 'scripts'
$HostExe = Join-Path $Root 'build\native\msvc-x64-debug\mcchajian_host.exe'
$FixtureRel = 'fixtures\world-20261209'
$FixtureRegion = Join-Path $Root 'fixtures\world-20261209\region'

$HashBase  = '0x1194D730C7995FD2'
$StrBase   = '0x993B81BCC9028257'
$StoreBase = '0x054AFADE1715A722'
$StoreMut  = '0xE8C3DFB4E3901D24'

$script:checks = New-Object System.Collections.Generic.List[object]
$script:allOk = $true
$sw = [System.Diagnostics.Stopwatch]::StartNew()

function Write-P11([string]$m) { Write-Host ("[P11] " + $m) }
function Add-Check([int]$n, [string]$name, [bool]$ok, [string]$detail) {
    $script:checks.Add([pscustomobject]@{ N = $n; Name = $name; Ok = $ok; Detail = $detail })
    if (-not $ok) { $script:allOk = $false }
    $tag = if ($ok) { 'PASS' } else { 'FAIL' }
    Write-P11 ("{0}/7 {1,-12} {2}  {3}" -f $n, $name, $tag, $detail)
}

function Invoke-Host {
    param([string]$Arguments)
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $HostExe
    $psi.Arguments = $Arguments
    $psi.WorkingDirectory = $Root
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    $so = $p.StandardOutput.ReadToEndAsync()
    $se = $p.StandardError.ReadToEndAsync()
    if (-not $p.WaitForExit($TimeoutSec * 1000)) { try { $p.Kill() } catch {} }
    $p.WaitForExit()
    return [pscustomobject]@{
        ExitCode = $p.ExitCode
        Combined = ($so.Result + "`n" + $se.Result)
    }
}

function New-TempDir([string]$tag) {
    $d = Join-Path $Root ("build\_p11_" + $tag)
    if (Test-Path $d) { Remove-Item -Recurse -Force $d }
    New-Item -ItemType Directory -Force -Path $d | Out-Null
    return $d
}

function Get-FixtureSha {
    $files = @(Get-ChildItem -Path $FixtureRegion -Filter *.mca -File -ErrorAction SilentlyContinue | Sort-Object Name)
    if ($files.Count -eq 0) { return '' }
    $parts = foreach ($f in $files) { $f.Name + ':' + (Get-FileHash -Algorithm SHA256 -Path $f.FullName).Hash }
    return ($parts -join '|')
}

# ---- 1 build ----
try {
    if ($SkipBuild) {
        $ok = (Test-Path $HostExe)
        Add-Check 1 'build' $ok ("(-SkipBuild) host exists=" + $ok)
    } else {
        & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Scripts 'build-native.ps1') | Out-Null
        Add-Check 1 'build' ($LASTEXITCODE -eq 0) ("build-native exit=" + $LASTEXITCODE)
    }
} catch {
    Add-Check 1 'build' $false $_.Exception.Message
}

$fixtureShaBefore = Get-FixtureSha

# ---- 2 roundtrip：不改写回 → 重读 hash ----
$d1 = New-TempDir 'rt'
$r1 = Invoke-Host ('--store-load "{0}" --store-area 4 --region-write "{1}"' -f $FixtureRegion, $d1)
$h1 = Invoke-Host ('--load-world "{0}" --world-hash --world-strhash' -f $d1)
$mHash = [regex]::Match($h1.Combined, '(?m)^\[hash\]\s+fnv=(0x[0-9A-Fa-f]+)')
$mStr  = [regex]::Match($h1.Combined, '(?m)^\[strhash\]\s+fnv=(0x[0-9A-Fa-f]+)')
$gotHash = if ($mHash.Success) { $mHash.Groups[1].Value.ToUpperInvariant() } else { '' }
$gotStr  = if ($mStr.Success)  { $mStr.Groups[1].Value.ToUpperInvariant() }  else { '' }
$ok2 = ($r1.ExitCode -eq 0) -and ($gotHash -eq $HashBase) -and ($gotStr -eq $StrBase)
Add-Check 2 'roundtrip' $ok2 ("writeExit={0} hash={1}(expect {2}) strhash={3}(expect {4})" -f $r1.ExitCode, $gotHash, $HashBase, $gotStr, $StrBase)

# ---- 3 storehash：写出的 region 重新 store-load ----
$s1 = Invoke-Host ('--store-load "{0}" --store-area 4 --store-hash' -f $d1)
$mStore = [regex]::Match($s1.Combined, '(?m)^\[storehash\]\s+fnv=(0x[0-9A-Fa-f]+)')
$gotStore = if ($mStore.Success) { $mStore.Groups[1].Value.ToUpperInvariant() } else { '' }
Add-Check 3 'storehash' ($gotStore -eq $StoreBase) ("storehash={0}(expect {1})" -f $gotStore, $StoreBase)

# ---- 4 fixture 保护：大小写变体必须被拒 + 原件 sha 不变 ----
$r4a = Invoke-Host ('--store-load "{0}" --store-area 4 --region-write "{1}"' -f $FixtureRegion, $FixtureRegion)
$r4b = Invoke-Host ('--store-load "{0}" --store-area 4 --region-write "{1}"' -f $FixtureRegion, (Join-Path $Root 'fixtures\WORLD-20261209\region'))
$rejected = ($r4a.ExitCode -eq 17) -and ($r4b.ExitCode -eq 17)
$fixtureShaAfter = Get-FixtureSha
$shaSame = ($fixtureShaBefore -ne '') -and ($fixtureShaBefore -eq $fixtureShaAfter)
Add-Check 4 'fixture' ($rejected -and $shaSame) ("exactExit={0} upperExit={1} shaUnchanged={2}" -f $r4a.ExitCode, $r4b.ExitCode, $shaSame)

# ---- 5 mutate：改 1 格写回，重读 storehash 应等于内存 storehash ----
$d5 = New-TempDir 'mut'
$r5 = Invoke-Host ('--store-load "{0}" --store-area 4 --store-set 5 -59 5 10 --region-write "{1}"' -f $FixtureRegion, $d5)
$s5 = Invoke-Host ('--store-load "{0}" --store-area 4 --store-hash' -f $d5)
$m5 = [regex]::Match($s5.Combined, '(?m)^\[storehash\]\s+fnv=(0x[0-9A-Fa-f]+)')
$got5 = if ($m5.Success) { $m5.Groups[1].Value.ToUpperInvariant() } else { '' }
Add-Check 5 'mutate' ($r5.ExitCode -eq 0) -and ($got5 -eq $StoreMut) ("storehash={0}(expect {1}, 改后应不同于基线)" -f $got5, $StoreMut)

# ---- 6 determinism：两次不改写回 hash 一致 ----
$d6 = New-TempDir 'det'
$null = Invoke-Host ('--store-load "{0}" --store-area 4 --region-write "{1}"' -f $FixtureRegion, $d6)
$h6 = Invoke-Host ('--load-world "{0}" --world-hash --world-strhash' -f $d6)
$m6a = [regex]::Match($h6.Combined, '(?m)^\[hash\]\s+fnv=(0x[0-9A-Fa-f]+)')
$m6b = [regex]::Match($h6.Combined, '(?m)^\[strhash\]\s+fnv=(0x[0-9A-Fa-f]+)')
$d6ok = $m6a.Success -and $m6b.Success -and
        ($m6a.Groups[1].Value.ToUpperInvariant() -eq $HashBase) -and
        ($m6b.Groups[1].Value.ToUpperInvariant() -eq $StrBase)
Add-Check 6 'determinism' $d6ok ("2nd run hash/strhash identical=" + $d6ok)

# ---- 7 regression ----
if ($NoRegress) {
    Add-Check 7 'regression' $true '(skipped: -NoRegress)'
} else {
    $gates = @(
        @{ S = 'verify-g1.ps1';  E = 'RESULT: PASS (9/9' },
        @{ S = 'verify-g3a.ps1'; E = 'RESULT: PASS (8/8' },
        @{ S = 'verify-p3c.ps1'; E = 'RESULT: PASS (7/7' },
        @{ S = 'verify-p4a.ps1'; E = 'RESULT: PASS (9/9' }
    )
    $regOk = $true; $det = @()
    foreach ($g in $gates) {
        $out = & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Scripts $g.S) -SkipBuild -NoRegress 2>&1 | Out-String
        $hit = $out.Contains($g.E)
        if (-not $hit) { $regOk = $false }
        $det += ($g.S + '=' + $(if ($hit) { 'PASS' } else { 'FAIL' }))
    }
    Add-Check 7 'regression' $regOk ($det -join ' ')
}

# ---- 清理 ----
foreach ($d in @($d1, $d5, $d6)) {
    if ($d -and (Test-Path $d)) { Remove-Item -Recurse -Force $d -ErrorAction SilentlyContinue }
}

$sw.Stop()
$passed = @($script:checks | Where-Object { $_.Ok }).Count
$total = $script:checks.Count
if ($sw.Elapsed.TotalSeconds -ge $MaxTotalSec) {
    Write-P11 ("GATE total elapsed {0:N1}s >= MaxTotalSec {1}s" -f $sw.Elapsed.TotalSeconds, $MaxTotalSec)
    $script:allOk = $false
}
if (-not $script:allOk) {
    Write-P11 '--- FAIL DETAILS ---'
    foreach ($c in $script:checks) { if (-not $c.Ok) { Write-P11 ("MISS  {0}. {1}  ({2})" -f $c.N, $c.Name, $c.Detail) } }
}
Write-P11 ("RESULT: {0} ({1}/{2}, {3:N1}s)" -f $(if ($script:allOk) { 'PASS' } else { 'FAIL' }), $passed, $total, $sw.Elapsed.TotalSeconds)
if ($script:allOk) { exit 0 } else { exit 1 }
