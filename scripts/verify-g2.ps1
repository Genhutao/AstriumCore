# ============================================================
#  G2 自动验收脚本（P1 门禁）
#
#  依据：task-6 / P1-VERIFY
#  四类断言（任一失败 -> 退出码 1）：
#    1) 可编译    ：ApiGen 生成 858+ 接口壳 -> javac -cp <deps-cp> @sources，
#                   退出码 0 且 stderr 中 "error:" 计数为 0
#    2) 可重复    ：生成到 gen-a / gen-b 两次，逐文件 SHA-256 比对，差异数必须为 0
#    3) 签名一致  ：从 jar 等距抽取 50 个接口方法（排除 synthetic/bridge/<init>），
#                   用 javap -p -s 取 name+descriptor 作基准，在生成源码中按
#                   name( 定位并核对参数个数/类型，逐条 PASS/FAIL
#    4) 规模统计  ：类数/接口数/方法数/字段数/生成文件数/生成代码总行数
#
#  报告：tools/codegen/reports/g2-report.md（统计表 / 失败项 / 未生成类清单）
#  特性：生成器尚未修好时（例如生成源码仍 19 error）优雅 FAIL 并打印诊断，
#        绝不崩溃；本脚本不修改 tools/codegen/src/**。
#
#  用法（一条命令复现）：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g2.ps1
#  可选参数：
#    -Jar <相对/绝对路径>   -DepsCp <相对/绝对路径>
#    -SampleCount 50        -MinInterfaces 800
#    -WorkDir <目录>        -KeepWork
# ============================================================
[CmdletBinding()]
param(
    [string]$Jar          = 'reference/api/paper-api-1.21.11-R0.1-20260511.115010-91.jar',
    [string]$DepsCp       = 'tools/codegen/deps-cp.txt',
    [string]$GenSrc       = 'tools/codegen/src/mcchajian/codegen/ApiGen.java',
    [string]$Report       = 'tools/codegen/reports/g2-report.md',
    [int]$SampleCount     = 50,
    [int]$MinInterfaces   = 800,
    [string]$WorkDir      = '',
    [switch]$KeepWork,
    [switch]$NoRegress
)

$ErrorActionPreference = 'Continue'
$ProgressPreference    = 'SilentlyContinue'

$Root = Split-Path -Parent $PSScriptRoot

# ---- 构建就绪检查（并发构建期间等待宿主/DLL 可读；仅前置等待，不改变任何断言）----
. (Join-Path $PSScriptRoot 'build-lib.ps1')
$null = Wait-BuildArtifactsReady -Root $Root -Tag ([System.IO.Path]::GetFileNameWithoutExtension($PSCommandPath)) `
    -RelPaths @('build/native/msvc-x64-debug/mcchajian_host.exe', 'build/native/msvc-x64-debug/mcchajian_bridge.dll') -TimeoutSec 60
Set-Location $Root

$ACC_PUBLIC     = 0x0001
$ACC_INTERFACE  = 0x0200
$ACC_SYNTHETIC  = 0x1000
$ACC_ANNOTATION = 0x2000
$ADD_EXPORTS    = 'java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED'

function Write-G2 { param([string]$Msg) Write-Host ('[G2] ' + $Msg) }
function Resolve-Abs { param([string]$p) if ([System.IO.Path]::IsPathRooted($p)) { return [System.IO.Path]::GetFullPath($p) } return [System.IO.Path]::GetFullPath((Join-Path $Root $p)) }

# ---------------------------------------------------------------- 原生进程执行
# 用 ProcessStartInfo 直接派发，避免 PowerShell 管道/编码问题；异步读取防死锁。
function Invoke-Native {
    param([string]$FileName, [string[]]$Arguments, [string]$WorkingDirectory = '', [int]$TimeoutMs = 600000)
    if (-not (Test-Path -LiteralPath $FileName)) {
        return [pscustomobject]@{ Started = $false; ExitCode = -1; StdOut = ''; StdErr = ('executable not found: ' + $FileName); TimedOut = $false; Elapsed = 0.0 }
    }
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FileName
    $quoted = foreach ($a in $Arguments) { if ($a -match '[\s"]') { '"' + ($a -replace '"', '\"') + '"' } else { $a } }
    $psi.Arguments = ($quoted -join ' ')
    if ($WorkingDirectory) { $psi.WorkingDirectory = $WorkingDirectory }
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    try { $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8 } catch {}
    try { $psi.StandardErrorEncoding  = [System.Text.Encoding]::UTF8 } catch {}
    $p = New-Object System.Diagnostics.Process
    $p.StartInfo = $psi
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try { $null = $p.Start() }
    catch { $sw.Stop(); return [pscustomobject]@{ Started = $false; ExitCode = -1; StdOut = ''; StdErr = ($_.Exception.Message); TimedOut = $false; Elapsed = $sw.Elapsed.TotalSeconds } }
    $outTask = $p.StandardOutput.ReadToEndAsync()
    $errTask = $p.StandardError.ReadToEndAsync()
    $finished = $p.WaitForExit($TimeoutMs)
    if (-not $finished) {
        try { $p.Kill() } catch {}
        $sw.Stop()
        return [pscustomobject]@{ Started = $true; ExitCode = -1; StdOut = ''; StdErr = '<timeout>'; TimedOut = $true; Elapsed = $sw.Elapsed.TotalSeconds }
    }
    $p.WaitForExit()
    $sw.Stop()
    $o = ''; $e = ''
    try { $o = $outTask.Result } catch {}
    try { $e = $errTask.Result } catch {}
    return [pscustomobject]@{ Started = $true; ExitCode = $p.ExitCode; StdOut = $o; StdErr = $e; TimedOut = $false; Elapsed = $sw.Elapsed.TotalSeconds }
}

# ---------------------------------------------------------------- 工具定位
function Resolve-JdkBin {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) { return (Join-Path $env:JAVA_HOME 'bin') }
    $jc = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($jc) { return (Split-Path -Parent $jc.Source) }
    return $null
}

# ---------------------------------------------------------------- descriptor / 泛型工具
function Get-DescParamTypes {
    param([string]$desc)
    $out = New-Object System.Collections.Generic.List[string]
    $i = 1
    $len = $desc.Length
    while ($i -lt $len -and $desc[$i] -ne ')') {
        $dims = 0
        while ($i -lt $len -and $desc[$i] -eq '[') { $dims++; $i++ }
        $ch = $desc[$i]
        if ($ch -eq 'L') {
            $j = $desc.IndexOf(';', $i)
            $base = $desc.Substring($i + 1, $j - $i - 1) -replace '/', '.' -replace '\$', '.'
            $i = $j + 1
        } else {
            $name = switch ($ch) {
                'B' { 'byte' } 'C' { 'char' } 'D' { 'double' } 'F' { 'float' }
                'I' { 'int' } 'J' { 'long' } 'S' { 'short' } 'Z' { 'boolean' }
                'V' { 'void' } default { 'java.lang.Object' }
            }
            $base = $name; $i++
        }
        $out.Add($base + ('[]' * $dims))
    }
    return $out.ToArray()
}

function Get-CanonType {
    param([string]$t)
    $t = $t.Trim()
    $dims = 0
    while ($t.EndsWith('[]')) { $dims++; $t = $t.Substring(0, $t.Length - 2).Trim() }
    $sb = New-Object System.Text.StringBuilder
    $depth = 0
    foreach ($ch in $t.ToCharArray()) {
        if ($ch -eq '<') { $depth++ }
        elseif ($ch -eq '>') { $depth-- }
        elseif ($depth -eq 0) { [void]$sb.Append($ch) }
    }
    $base = $sb.ToString().Trim()
    if ($base -match '^[A-Z][A-Za-z0-9_]*$') { return @('__TV__', $dims) }
    return @(($base -replace '\$', '.'), $dims)
}

function Test-ParamMatch {
    param([object]$genCanon, [string]$descType)
    $gt = [string]$genCanon[0]; $gd = [int]$genCanon[1]
    $dt = $descType; $dd = 0
    while ($dt.EndsWith('[]')) { $dd++; $dt = $dt.Substring(0, $dt.Length - 2) }
    $dt = $dt -replace '\$', '.'
    if ($gt -eq '__TV__') { return ($gd -eq $dd) }
    return (($gt -eq $dt) -and ($gd -eq $dd))
}

# 解析生成源码：返回 List<@(name, [string[]] paramTypes)>；文件不存在返回 $null
function Get-GenMethods {
    param([string]$path)
    if (-not (Test-Path -LiteralPath $path)) { return $null }
    $list = New-Object System.Collections.Generic.List[object]
    foreach ($line in [System.IO.File]::ReadAllLines($path)) {
        $p = $line.IndexOf('(')
        if ($p -lt 0) { continue }
        $q = $p - 1
        while ($q -ge 0 -and ([char]::IsLetterOrDigit($line[$q]) -or $line[$q] -eq '_' -or $line[$q] -eq '$')) { $q-- }
        $name = $line.Substring($q + 1, $p - ($q + 1))
        if ([string]::IsNullOrEmpty($name)) { continue }
        $depth = 0; $j = $p; $len = $line.Length
        while ($j -lt $len) {
            $c = $line[$j]
            if ($c -eq '(') { $depth++ }
            elseif ($c -eq ')') { $depth--; if ($depth -eq 0) { break } }
            $j++
        }
        if ($j -ge $len) { continue }
        $ps = $line.Substring($p + 1, $j - $p - 1)
        $args = New-Object System.Collections.Generic.List[string]
        $d2 = 0; $cur = New-Object System.Text.StringBuilder
        foreach ($ch in $ps.ToCharArray()) {
            if ($ch -eq '<') { $d2++ } elseif ($ch -eq '>') { $d2-- }
            if ($ch -eq ',' -and $d2 -eq 0) { $args.Add($cur.ToString()); [void]$cur.Clear() }
            else { [void]$cur.Append($ch) }
        }
        if ($cur.Length -gt 0) { $args.Add($cur.ToString()) }
        $types = New-Object System.Collections.Generic.List[string]
        foreach ($a in $args) {
            $a = $a.Trim()
            if ([string]::IsNullOrEmpty($a)) { continue }
            $sp = $a.LastIndexOf(' ')
            if ($sp -gt 0) { $types.Add($a.Substring(0, $sp).Trim()) } else { $types.Add($a) }
        }
        $list.Add([pscustomobject]@{ Name = $name; Types = $types.ToArray() })
    }
    return $list
}

# ================================================================ 主流程
$results = [ordered]@{ compile = $false; repeat = $false; signature = $false; scale = $false }
$details = [ordered]@{}
$fatal   = $null

$jdkBin = Resolve-JdkBin
$work = if ($WorkDir) { Resolve-Abs $WorkDir } else { Join-Path $env:TEMP ('mcchajian-g2-' + (Get-Date -Format 'yyyyMMdd-HHmmss')) }
$genOut    = Join-Path $work 'apigen-out'
$genA      = Join-Path $work 'gen-a'
$genB      = Join-Path $work 'gen-b'
$indexA    = Join-Path $work 'index-a.json'
$indexB    = Join-Path $work 'index-b.json'
$classesDir = Join-Path $work 'classes'
$sourcesFile = Join-Path $work 'sources-a.txt'

$stat = [ordered]@{ classes = 0; interfaces = 0; methods = 0; fields = 0; genFiles = 0; genLines = 0 }
$javacErr = ''
$diffList = @()
$sigResults = @()
$genStderr = ''
$javaVersion = 'unknown'
$depsCount = 0

try {
    Write-G2 ('work dir = ' + $work)
    New-Item -ItemType Directory -Force -Path $work, $genOut, $classesDir | Out-Null

    $jarAbs = Resolve-Abs $Jar
    $depsAbs = Resolve-Abs $DepsCp
    $srcAbs = Resolve-Abs $GenSrc
    $reportAbs = Resolve-Abs $Report

    if (-not (Test-Path -LiteralPath $jarAbs)) { throw ('输入 jar 不存在: ' + $jarAbs) }
    if (-not (Test-Path -LiteralPath $depsAbs)) { throw ('依赖 classpath 不存在: ' + $depsAbs) }
    if (-not (Test-Path -LiteralPath $srcAbs)) { throw ('生成器源码不存在: ' + $srcAbs) }
    if (-not $jdkBin) { throw '未找到 JDK（JAVA_HOME/bin/javac.exe 或 PATH 中的 javac）' }

    $javac = Join-Path $jdkBin 'javac.exe'
    $java  = Join-Path $jdkBin 'java.exe'
    $javap = Join-Path $jdkBin 'javap.exe'

    $verRes = Invoke-Native $java @('-version')
    if ($verRes.StdErr) { $javaVersion = ($verRes.StdErr -split "`r?`n")[0] }
    elseif ($verRes.StdOut) { $javaVersion = ($verRes.StdOut -split "`r?`n")[0] }
    Write-G2 ('jdk = ' + $javaVersion)

    # 依赖 classpath：去掉引号与换行，保留 ';'
    $cpRaw = [string](Get-Content -LiteralPath $depsAbs -Raw)
    $cp = (($cpRaw -replace '"', '') -replace "`r", '' -replace "`n", '').Trim()
    $depsCount = @($cp -split ';' | Where-Object { $_ -ne '' }).Count
    Write-G2 ('deps = ' + $depsCount + ' jars')

    # ---------------- 编译生成器（不改 src，输出到临时目录）
    Write-G2 'step: 编译 ApiGen'
    $c1 = Invoke-Native $javac @('--add-exports', $ADD_EXPORTS, '-d', $genOut, $srcAbs)
    if ($c1.ExitCode -ne 0) {
        throw ('ApiGen 编译失败 (exit=' + $c1.ExitCode + "):`n" + $c1.StdErr)
    }

    # ---------------- 生成两次
    Write-G2 'step: 生成 gen-a'
    $g1 = Invoke-Native $java @('--add-exports', $ADD_EXPORTS, '-cp', $genOut, 'mcchajian.codegen.ApiGen', $jarAbs, $genA, '--index', $indexA)
    $genStderr = $g1.StdErr
    if ($g1.ExitCode -ne 0) { Write-G2 ('gen-a exit=' + $g1.ExitCode) }

    Write-G2 'step: 生成 gen-b'
    $g2 = Invoke-Native $java @('--add-exports', $ADD_EXPORTS, '-cp', $genOut, 'mcchajian.codegen.ApiGen', $jarAbs, $genB, '--index', $indexB)
    if ($g2.ExitCode -ne 0) { Write-G2 ('gen-b exit=' + $g2.ExitCode) }
    if ($g1.StdErr) { foreach ($ln in ($g1.StdErr -split "`r?`n")) { if ($ln.Trim()) { Write-G2 ('  ' + $ln) } } }

    # ---------------- 断言 2：可重复
    Write-G2 'step: 可重复性 SHA-256 比对'
    $filesA = @(Get-ChildItem -LiteralPath $genA -Recurse -File -Filter '*.java' -ErrorAction SilentlyContinue)
    $filesB = @(Get-ChildItem -LiteralPath $genB -Recurse -File -Filter '*.java' -ErrorAction SilentlyContinue)
    $mapA = @{}; $mapB = @{}
    foreach ($f in $filesA) { $rel = $f.FullName.Substring($genA.Length).TrimStart([char[]]@('\', '/')); $mapA[$rel] = (Get-FileHash -LiteralPath $f.FullName -Algorithm SHA256).Hash }
    foreach ($f in $filesB) { $rel = $f.FullName.Substring($genB.Length).TrimStart([char[]]@('\', '/')); $mapB[$rel] = (Get-FileHash -LiteralPath $f.FullName -Algorithm SHA256).Hash }
    $allRel = @($mapA.Keys + $mapB.Keys | Sort-Object -Unique)
    foreach ($rel in $allRel) {
        $ha = $mapA[$rel]; $hb = $mapB[$rel]
        if ($null -eq $ha -or $null -eq $hb -or $ha -ne $hb) { $diffList += $rel }
    }
    $diffCount = $diffList.Count
    $repeatOk = ($filesA.Count -gt 0) -and ($filesA.Count -eq $filesB.Count) -and ($diffCount -eq 0)
    $results.repeat = $repeatOk
    $details['repeat'] = "gen-a=$($filesA.Count) 文件, gen-b=$($filesB.Count) 文件, 差异=$diffCount"
    Write-G2 ("  files a=$($filesA.Count) b=$($filesB.Count) diff=$diffCount")
    $stat.genFiles = $filesA.Count

    # ---------------- 生成代码总行数
    $lines = 0
    foreach ($f in $filesA) { $lines += [System.IO.File]::ReadAllLines($f.FullName).Length }
    $stat.genLines = $lines

    # ---------------- 解析索引（规模统计 / 签名抽样范围）
    $idx = $null
    if (Test-Path -LiteralPath $indexA) {
        try { $idx = Get-Content -LiteralPath $indexA -Raw | ConvertFrom-Json } catch { $idx = $null }
    }

    $frame = New-Object System.Collections.Generic.List[object]   # @(className, name, desc)
    if ($idx -and $idx.classes) {
        foreach ($c in $idx.classes) {
            $stat.classes++
            $acc = [int]$c.access
            if (($acc -band $ACC_INTERFACE) -ne 0) { $stat.interfaces++ }
            $mArr = @($c.methods); if ($c.methods) { $stat.methods += $mArr.Count }
            $fArr = @($c.fields);  if ($c.fields)  { $stat.fields  += $fArr.Count }
            if (($acc -band $ACC_INTERFACE) -eq 0) { continue }
            if (($acc -band $ACC_PUBLIC) -eq 0) { continue }
            if (($acc -band $ACC_ANNOTATION) -ne 0) { continue }
            if (($acc -band $ACC_SYNTHETIC) -ne 0) { continue }
            $cn = [string]$c.name
            if ($cn.Contains('$')) { continue }
            foreach ($m in @($c.methods)) { $frame.Add(@($cn, [string]$m.name, [string]$m.desc)) }
        }
    }

    # ---------------- 断言 4：规模统计
    $scaleOk = ($stat.classes -gt 0) -and ($stat.interfaces -gt 0) -and ($stat.methods -gt 0) -and ($stat.fields -gt 0) -and ($stat.genFiles -gt 0) -and ($stat.genFiles -ge $MinInterfaces)
    $results.scale = $scaleOk
    $details['scale'] = "classes=$($stat.classes) interfaces=$($stat.interfaces) methods=$($stat.methods) fields=$($stat.fields) files=$($stat.genFiles) lines=$($stat.genLines)"
    Write-G2 ("  classes=$($stat.classes) interfaces=$($stat.interfaces) methods=$($stat.methods) fields=$($stat.fields) files=$($stat.genFiles) lines=$($stat.genLines)")

    # ---------------- 断言 1：可编译
    Write-G2 'step: 编译生成源码'
    if ($filesA.Count -gt 0) {
        $sb = New-Object System.Text.StringBuilder
        foreach ($f in $filesA) { [void]$sb.AppendLine($f.FullName) }
        [System.IO.File]::WriteAllText($sourcesFile, $sb.ToString(), (New-Object System.Text.UTF8Encoding($false)))
        $jc = Invoke-Native $javac @('-J-Duser.language=en', '-J-Duser.country=US', '-nowarn', '-encoding', 'UTF-8', '-Xmaxerrs', '1000', '-cp', $cp, '-d', $classesDir, ('@' + $sourcesFile))
        $javacErr = [string]$jc.StdErr
        $errCount = ([regex]::Matches($javacErr, '(?m)^[^\r\n]*\berror:')).Count
        $compileOk = ($jc.ExitCode -eq 0) -and ($errCount -eq 0) -and ($filesA.Count -ge $MinInterfaces)
        $results.compile = $compileOk
        $details['compile'] = "javac exit=$($jc.ExitCode), error=$errCount, 源文件=$($filesA.Count)"
        Write-G2 ("  javac exit=$($jc.ExitCode) error=$errCount")
    } else {
        $details['compile'] = '无生成源码，无法编译'
        Write-G2 '  无生成源码，无法编译'
    }

    # ---------------- 断言 3：签名一致（等距抽样 50）
    Write-G2 'step: 签名一致性抽样'
    if ($frame.Count -gt 0) {
        $M = $frame.Count
        $samples = New-Object System.Collections.Generic.List[object]
        if ($M -le $SampleCount) {
            foreach ($x in $frame) { $samples.Add($x) }
        } else {
            $step = $M / [double]$SampleCount
            $seen = New-Object System.Collections.Generic.HashSet[int]
            for ($i = 0; $i -lt $SampleCount; $i++) {
                $k = [int][math]::Floor($i * $step)
                if ($k -ge $M) { $k = $M - 1 }
                while ($seen.Contains($k) -and ($k + 1) -lt $M) { $k++ }
                [void]$seen.Add($k)
                $samples.Add($frame[$k])
            }
        }

        # javap 基准（批量：一次调用所有被抽中的类）
        $uniq = @($samples | ForEach-Object { $_[0] } | Sort-Object -Unique)
        $jres = Invoke-Native $javap (@('-p', '-s', '-cp', $jarAbs) + $uniq)
        $jmap = @{}
        $curClass = $null
        $jlines = $jres.StdOut -split "`r?`n"
        for ($li = 0; $li -lt $jlines.Count; $li++) {
            $ln = $jlines[$li]
            $hm = [regex]::Match($ln, '^\s*(?:public |protected |private |abstract |final |static |sealed |non-sealed |strictfp )*(?:class|interface|enum|record|@interface)\s+([\w.$]+)')
            if ($hm.Success) { $curClass = $hm.Groups[1].Value; if (-not $jmap.ContainsKey($curClass)) { $jmap[$curClass] = @{} }; continue }
            if ($null -eq $curClass) { continue }
            if ($ln.IndexOf('(') -lt 0) { continue }
            if (-not $ln.TrimEnd().EndsWith(';')) { continue }
            if (($li + 1) -ge $jlines.Count) { continue }
            $dm = [regex]::Match($jlines[$li + 1], '^\s*descriptor:\s*(\S+)')
            if (-not $dm.Success) { continue }
            $p = $ln.IndexOf('('); $q = $p - 1
            while ($q -ge 0 -and ([char]::IsLetterOrDigit($ln[$q]) -or $ln[$q] -eq '_' -or $ln[$q] -eq '$')) { $q-- }
            $mn = $ln.Substring($q + 1, $p - ($q + 1))
            if ($mn -eq '<init>' -or $mn -eq '<clinit>' -or [string]::IsNullOrEmpty($mn)) { continue }
            $d = $dm.Groups[1].Value
            if (-not $jmap[$curClass].ContainsKey($mn)) { $jmap[$curClass][$mn] = New-Object System.Collections.Generic.List[string] }
            [void]$jmap[$curClass][$mn].Add($d)
        }

        $genCache = @{}
        $passN = 0
        foreach ($s in $samples) {
            $cn = [string]$s[0]; $mn = [string]$s[1]; $desc = [string]$s[2]
            $ok = $false; $reason = ''
            $gtOk = $false
            if ($jmap.ContainsKey($cn) -and $jmap[$cn].ContainsKey($mn)) {
                $gtOk = ($jmap[$cn][$mn] -contains $desc)
            }
            if (-not $gtOk) {
                $reason = 'javap 基准中未找到该 name+descriptor（index 与 jar 不一致）'
            } else {
                if (-not $genCache.ContainsKey($cn)) {
                    $gp = Join-Path $genA (($cn -replace '\.', '/') + '.java')
                    $genCache[$cn] = Get-GenMethods $gp
                }
                $gm = $genCache[$cn]
                if ($null -eq $gm) {
                    $reason = '生成源码文件缺失'
                } else {
                    $exp = @(Get-DescParamTypes $desc)
                    $cands = @($gm | Where-Object { $_.Name -eq $mn })
                    $hit = $false
                    foreach ($cand in $cands) {
                        $pt = @($cand.Types)
                        if ($pt.Count -ne $exp.Count) { continue }
                        $all = $true
                        for ($pi = 0; $pi -lt $exp.Count; $pi++) {
                            if (-not (Test-ParamMatch (Get-CanonType $pt[$pi]) $exp[$pi])) { $all = $false; break }
                        }
                        if ($all) { $hit = $true; break }
                    }
                    if ($hit) { $ok = $true }
                    else {
                        $candStr = ($cands | ForEach-Object { '(' + (@($_.Types) -join ', ') + ')' }) -join ' | '
                        $reason = ('生成源码无匹配声明; 期望参数=[' + ($exp -join ', ') + ']; 候选=' + $candStr)
                    }
                }
            }
            if ($ok) { $passN++ }
            $sigResults += [pscustomobject]@{ Class = $cn; Method = $mn; Desc = $desc; Pass = $ok; Reason = $reason }
        }
        $sigOk = ($passN -eq $samples.Count) -and ($samples.Count -gt 0)
        $results.signature = $sigOk
        $details['signature'] = "$passN/$($samples.Count) PASS（抽样范围 $M 个接口方法）"
        Write-G2 ("  signature $passN/$($samples.Count) PASS (frame=$M)")
    } else {
        $details['signature'] = '索引不可用或抽样范围为 0，无法抽样'
        Write-G2 '  索引不可用，签名一致断言 FAIL'
    }

    # ---------------- 未生成类清单
    $notGen = [ordered]@{ annotation = New-Object System.Collections.Generic.List[string]; inner = New-Object System.Collections.Generic.List[string]; nonpublic = New-Object System.Collections.Generic.List[string]; synthetic = New-Object System.Collections.Generic.List[string]; missing = New-Object System.Collections.Generic.List[string] }
    if ($idx -and $idx.classes) {
        $genSet = New-Object System.Collections.Generic.HashSet[string]
        foreach ($rel in $mapA.Keys) { [void]$genSet.Add(($rel -replace '\\', '/' -replace '\.java$', '' -replace '/', '.')) }
        $emittable = New-Object System.Collections.Generic.List[string]
        foreach ($c in $idx.classes) {
            $acc = [int]$c.access
            if (($acc -band $ACC_INTERFACE) -eq 0) { continue }
            $cn = [string]$c.name
            if (($acc -band $ACC_ANNOTATION) -ne 0) { $notGen.annotation.Add($cn) }
            elseif ($cn.Contains('$')) { $notGen.inner.Add($cn) }
            elseif (($acc -band $ACC_PUBLIC) -eq 0) { $notGen.nonpublic.Add($cn) }
            elseif (($acc -band $ACC_SYNTHETIC) -ne 0) { $notGen.synthetic.Add($cn) }
            else { $emittable.Add($cn) }
        }
        foreach ($e in $emittable) { if (-not $genSet.Contains($e)) { $notGen.missing.Add($e) } }
    }

} catch {
    $fatal = $_.Exception.Message
    Write-G2 ('FATAL: ' + $fatal)
}

# ================================================================ 汇总输出
Write-Host ''
$names = @{ compile = '可编译 (compilable)'; repeat = '可重复 (reproducible)'; signature = '签名一致 (signatures)'; scale = '规模统计 (scale)' }
$order = @('compile', 'repeat', 'signature', 'scale')
$allOk = $true
$i = 0
foreach ($k in $order) {
    $i++
    $st = 'FAIL'; if ($results[$k]) { $st = 'PASS' } else { $allOk = $false }
    $d = ''; if ($details.Contains($k)) { $d = $details[$k] }
    Write-Host ('[G2] ' + $i + '/4 ' + $names[$k].PadRight(26) + $st + '  ' + $d)
}

# 诊断信息（失败时）
$anyFail = -not ($results.compile -and $results.repeat -and $results.signature -and $results.scale)
if ($anyFail) {
    Write-Host ''
    Write-Host '[G2] --- diagnostics ---'
    if ($fatal) { Write-Host ('[G2] fatal: ' + $fatal) }
    if ($genStderr) {
        Write-Host '[G2] generator stderr (tail):'
        foreach ($ln in (($genStderr -split "`r?`n") | Where-Object { $_.Trim() } | Select-Object -Last 8)) { Write-Host ('[G2] | ' + $ln) }
    }
    if (-not $results.compile -and $javacErr) {
        Write-Host '[G2] javac errors (first 20 lines):'
        foreach ($ln in (($javacErr -split "`r?`n") | Select-Object -First 20)) { Write-Host ('[G2] | ' + $ln) }
    }
    if (-not $results.repeat) {
        Write-Host ('[G2] diff files (' + $diffList.Count + '):')
        foreach ($d in ($diffList | Select-Object -First 50)) { Write-Host ('[G2] | ' + $d) }
    }
    if (-not $results.signature -and $sigResults.Count -gt 0) {
        $fails = @($sigResults | Where-Object { -not $_.Pass })
        Write-Host ('[G2] signature FAIL ' + $fails.Count + ':')
        foreach ($fr in ($fails | Select-Object -First 20)) { Write-Host ('[G2] | ' + $fr.Class + '.' + $fr.Method + ' ' + $fr.Desc + ' :: ' + $fr.Reason) }
    }
}

# ================================================================ 生成报告
try {
    if (-not (Test-Path -LiteralPath (Split-Path -Parent $reportAbs))) { New-Item -ItemType Directory -Force -Path (Split-Path -Parent $reportAbs) | Out-Null }
    $sb = New-Object System.Text.StringBuilder
    $ts = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
    $pc = { param($b) if ($b) { 'PASS' } else { 'FAIL' } }
    [void]$sb.AppendLine('# G2 自动验收报告')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('- 生成时间：' + $ts)
    [void]$sb.AppendLine('- 仓库根：`' + $Root + '`')
    [void]$sb.AppendLine('- 输入 jar：`' + $Jar + '`')
    [void]$sb.AppendLine('- 依赖 classpath：`' + $DepsCp + '`（' + $depsCount + ' 个 jar）')
    [void]$sb.AppendLine('- JDK：' + $javaVersion)
    [void]$sb.AppendLine('- 工作目录：`' + $work + '`')
    [void]$sb.AppendLine('- 复现：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g2.ps1`')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('## 汇总')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('| # | 断言 | 结果 | 说明 |')
    [void]$sb.AppendLine('|---|---|---|---|')
    [void]$sb.AppendLine('| 1 | 可编译 | ' + (& $pc $results.compile) + ' | ' + $details['compile'] + ' |')
    [void]$sb.AppendLine('| 2 | 可重复 | ' + (& $pc $results.repeat) + ' | ' + $details['repeat'] + ' |')
    [void]$sb.AppendLine('| 3 | 签名一致 | ' + (& $pc $results.signature) + ' | ' + $details['signature'] + ' |')
    [void]$sb.AppendLine('| 4 | 规模统计 | ' + (& $pc $results.scale) + ' | ' + $details['scale'] + ' |')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('**总结果：' + $(if ($allOk) { 'PASS' } else { 'FAIL' }) + '**')
    if ($fatal) { [void]$sb.AppendLine(''); [void]$sb.AppendLine('> 致命错误：' + $fatal) }
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('## 规模统计')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('| 指标 | 数值 |')
    [void]$sb.AppendLine('|---|---|')
    [void]$sb.AppendLine('| 总类数 | ' + $stat.classes + ' |')
    [void]$sb.AppendLine('| 接口数 | ' + $stat.interfaces + ' |')
    [void]$sb.AppendLine('| 方法数 | ' + $stat.methods + ' |')
    [void]$sb.AppendLine('| 字段数 | ' + $stat.fields + ' |')
    [void]$sb.AppendLine('| 生成文件数 | ' + $stat.genFiles + ' |')
    [void]$sb.AppendLine('| 生成代码总行数 | ' + $stat.genLines + ' |')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('## 断言 3：签名一致抽样明细')
    [void]$sb.AppendLine('')
    if ($sigResults.Count -gt 0) {
        [void]$sb.AppendLine('| # | 接口 | 方法 | descriptor | 结果 |')
        [void]$sb.AppendLine('|---|---|---|---|---|')
        $n = 0
        foreach ($r in $sigResults) {
            $n++
            $st2 = 'PASS'; if (-not $r.Pass) { $st2 = 'FAIL' }
            [void]$sb.AppendLine('| ' + $n + ' | ' + $r.Class + ' | ' + $r.Method + ' | `' + $r.Desc + '` | ' + $st2 + ' |')
        }
    } else { [void]$sb.AppendLine('（无抽样结果）') }
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('## 失败项')
    [void]$sb.AppendLine('')
    if (-not $anyFail) {
        [void]$sb.AppendLine('无（四类断言全部 PASS）。')
    } else {
        if (-not $results.compile) {
            [void]$sb.AppendLine('### 1) 可编译 FAIL')
            [void]$sb.AppendLine(''); [void]$sb.AppendLine('`javac` 退出码非 0 或 stderr 含 `error:`。错误前 20 行：'); [void]$sb.AppendLine('')
            [void]$sb.AppendLine('```')
            foreach ($ln in (($javacErr -split "`r?`n") | Select-Object -First 20)) { [void]$sb.AppendLine($ln) }
            [void]$sb.AppendLine('```')
        }
        if (-not $results.repeat) {
            [void]$sb.AppendLine('### 2) 可重复 FAIL')
            [void]$sb.AppendLine(''); [void]$sb.AppendLine('差异文件（最多 100）：'); [void]$sb.AppendLine('')
            foreach ($d in ($diffList | Select-Object -First 100)) { [void]$sb.AppendLine('- `' + $d + '`') }
        }
        if (-not $results.signature) {
            [void]$sb.AppendLine('### 3) 签名一致 FAIL')
            [void]$sb.AppendLine('')
            foreach ($fr in @($sigResults | Where-Object { -not $_.Pass })) { [void]$sb.AppendLine('- `' + $fr.Class + '.' + $fr.Method + ' ' + $fr.Desc + '` :: ' + $fr.Reason) }
        }
        if (-not $results.scale) { [void]$sb.AppendLine('### 4) 规模统计 FAIL'); [void]$sb.AppendLine(''); [void]$sb.AppendLine($details['scale']) }
    }
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('## 未能生成的类清单')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('生成器仅输出「public、非注解、非内部（非 `$`）、非 synthetic」的顶层接口。以下为未单独生成的原因分类：')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('| 类别 | 数量 | 原因 | 示例 |')
    [void]$sb.AppendLine('|---|---|---|---|')
    $ex = { param($lst, $n) $arr = @($lst); if ($arr.Count -eq 0) { return '—' }; ($arr | Select-Object -First $n) -join ', ' }
    [void]$sb.AppendLine('| 注解类型 | ' + $notGen.annotation.Count + ' | 注解类型（本阶段不生成） | ' + (& $ex $notGen.annotation 8) + ' |')
    [void]$sb.AppendLine('| 内部/嵌套接口 | ' + $notGen.inner.Count + ' | 内联进外层接口，不单独成文件 | ' + (& $ex $notGen.inner 8) + ' |')
    [void]$sb.AppendLine('| 非 public 接口 | ' + $notGen.nonpublic.Count + ' | 非 public，跳过 | ' + (& $ex $notGen.nonpublic 8) + ' |')
    [void]$sb.AppendLine('| synthetic 接口 | ' + $notGen.synthetic.Count + ' | synthetic，跳过 | ' + (& $ex $notGen.synthetic 8) + ' |')
    [void]$sb.AppendLine('| 应生成但缺失 | ' + $notGen.missing.Count + ' | 生成器签名解析失败/跳过 | ' + (& $ex $notGen.missing 8) + ' |')
    [void]$sb.AppendLine('')
    if ($notGen.annotation.Count -gt 0) {
        [void]$sb.AppendLine('注解类型全量：')
        [void]$sb.AppendLine('')
        foreach ($a in $notGen.annotation) { [void]$sb.AppendLine('- `' + $a + '`') }
        [void]$sb.AppendLine('')
    }
    [System.IO.File]::WriteAllText($reportAbs, $sb.ToString(), (New-Object System.Text.UTF8Encoding($false)))
    Write-Host ''
    Write-G2 ('report = ' + $reportAbs)
} catch {
    Write-G2 ('报告写入失败: ' + $_.Exception.Message)
}

Write-Host ''
if ($allOk) { Write-Host 'RESULT: PASS'; exit 0 }
Write-Host 'RESULT: FAIL'
exit 1
