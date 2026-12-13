#Requires -Version 5.1
# ============================================================================
#  ci-local.ps1 —— 本地 CI 总入口（一条命令跑完整门禁，等价于 CI 的 Windows 作业）
#
#  两种档位（-Tier）：
#    fast : bom -> env -> native -> g1 -> g3a         （日常短回路，目标 < 30s）
#    full : 全部 25 步（默认，行为与旧版一致）
#     1) bom    : bash scripts/ensure-bom.sh   —— 所有 .ps1 补齐/复核 UTF-8 BOM
#     2) env    : scripts/check-cpp-env.ps1    —— C++/JDK 工具链自检（缺工具链即 FAIL）
#     3) native : scripts/build-native.ps1     —— CMake + MSVC/Ninja 构建 C++ 宿主与桥
#     4) g1     : scripts/verify-g1.ps1        —— G1 门禁（嵌入 JVM + 桥 + 插件 tick）
#     5) api    : scripts/gen-api.ps1          —— P1 API 壳生成 + javac 要求 0 error
#     6) g2     : scripts/verify-g2.ps1        —— G2 门禁（可编译/可重复/签名一致/规模）
#     7) g3a    : scripts/verify-g3a.ps1       —— G3a 门禁（A/B 原语 + tick 提交）
#     8) p3a    : scripts/verify-p3a.ps1       —— P3a 门禁（注册表 + Anvil）
#     9) p3b    : scripts/verify-p3b.ps1       —— P3b 门禁（区块池 + 属性状态）
#    10) p3c    : scripts/verify-p3c.ps1       —— P3c 门禁（与 Paper 差分哈希）
#    11) p4a    : scripts/verify-p4a.ps1       —— P4a 门禁（区块池 + 附加数据）
#    12) p4b    : scripts/verify-p4b.ps1       —— P4b 门禁（事件桥 + 方块实体）
#    13) p5a    : scripts/verify-p5a.ps1       —— P5a 门禁（事件双向闭环）
#    14) p5b    : scripts/verify-p5b.ps1       —— P5b 门禁（Bukkit 事件映射）
#    15) p6a    : scripts/verify-p6a.ps1       —— P6a 门禁（真实句柄 + PlayerJoin）
#    16) p6b    : scripts/verify-p6b.ps1       —— P6b 门禁（BlockPlace + Location）
#    17) p6c    : scripts/verify-p6c.ps1       —— P6c 门禁（实体伤害/死亡）
#    18) p6d    : scripts/verify-p6d.ps1       —— P6d 门禁（句柄统一 McWorld/McPlayer）
#    19) p7c    : scripts/verify-p7c.ps1       —— P7c 门禁（store 视图接真实存档）
#    20) p8a    : scripts/verify-p8a.ps1       —— P8a 门禁（store 镜像写入）
#    21) p8b    : scripts/verify-p8b.ps1       —— P8b-1 门禁（C++ store 写入）
#    22) p8b2   : scripts/verify-p8b2.ps1      —— P8b-2 门禁（store 事件与打包）
#    23) p8b3   : scripts/verify-p8b3.ps1      —— P8b-3 门禁（双解码真实坐标）
#    24) p11    : scripts/verify-p11.ps1       —— P11 门禁（Anvil 写回往返）
#    25) gap    : scripts/verify-gap.ps1       —— P3-06 缺口不回归门禁（UOE/静默假值/空实现/债务标记）
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\\ci-local.ps1
#    powershell ... -File scripts\\ci-local.ps1 -Tier fast               # 快速档（< 30s）
#    powershell ... -File scripts\\ci-local.ps1 -Tier full -Jobs 4       # 并行 lane（full）
#    powershell ... -File scripts\\ci-local.ps1 -Only bom,env,native     # 只跑指定步骤（串行）
#    powershell ... -File scripts\\ci-local.ps1 -SkipJava                # 跳过 g1/api/g2
#    powershell ... -File scripts\\ci-local.ps1 -TimeoutSec 1800         # 单步超时（秒）
#    powershell ... -File scripts\\ci-local.ps1 -RunTests                # native 步追加 ctest
#
#  并行 lane（-Tier full -Jobs N）—— 实验性，当前版本回退串行：
#    [!] 当前版本 -Jobs>=2 只打印一行 `[ci] jobs>=2 属实验性，本轮回退串行` 并**直接串行执行**，
#        不做真并行。原因：既有 verify-* 会嵌套回归（p4a/p4b/p5a 内部再跑前序门禁），且
#        p3a/p3b/p3c 会调 gen-registry -Verify 写同一批生成文件 —— 并行会互相冲突；p4a 的
#        ns_per_op<=10 微基准对并发也很敏感。要真正并行，需先给所有 verifier 统一加 -NoRegress，
#        见 docs/CI说明.md §1.5。
#
#  行为：
#    - 每步记录开始/结束时间/退出码/耗时，完整日志落盘 build/ci-logs/NN-<step>.log
#    - 串行：任一步失败立即停止（后续步骤标记 SKIP），打印该步日志尾部 30 行 + 排查提示
#    - 末行固定为：
#        CI RESULT: PASS (n/n, 总耗时, jobs=N)
#        CI RESULT: FAIL (第 k 步)
#
#  退出码：0 = PASS；1 = 某步 FAIL；2 = 参数错误（-Only 名字非法 / 选不到任何步骤）
#
#  注意：
#    - 本文件必须 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析，缺 BOM 会中文语法错）。
#    - 本脚本只“调用”既有脚本，不修改 native/**、java/**、tools/codegen/src/** 与既有脚本。
#    - -SkipJava 只跳过“需要 JDK 运行时”的步骤（g1/api/g2）；native 构建仍需要 JDK 的
#      JNI 头（native/CMakeLists.txt 里 find_package(JNI REQUIRED)），因此仍需 JDK 21。
# ============================================================================
[CmdletBinding()]
param(
    # fast = 日常短回路（bom/env/native/g1/g3a）；full = 全部 13 步（默认，与旧版一致）
    [ValidateSet('fast', 'full')]
    [string]$Tier = 'full',
    # 并行 lane 数量（>=2 时对 full 档启用 lane 并行；默认 1 = 串行、行为与旧版一致）
    [int]$Jobs = 1,
    # 逗号分隔的步骤名，取值：bom,env,native,g1,api,g2,g3a,p3a,p3b,p3c,p4a,p4b,p5a,p5b,p6a,p6b,p6c,p6d,p7c,p8a,p8b,p8b2,p8b3,p11,gap（留空或 all = 全部）
    [string]$Only = '',
    # 跳过依赖 Java 运行时的步骤（g1/api/g2）
    [switch]$SkipJava,
    # 单步墙钟超时（秒），0 = 不限
    [int]$TimeoutSec = 900,
    # native 步追加 ctest（等价 build-native.ps1 -RunTests）
    [switch]$RunTests,
    # 内部使用：只跑给定逗号分隔步骤（并行 lane 子进程用），不要手工传
    [string]$InternalLane = ''
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch {}

$Root    = Split-Path -Parent $PSScriptRoot
$Scripts = $PSScriptRoot
Set-Location $Root

$LogDir = Join-Path $Root 'build\ci-logs'
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

# ================================================================ 小工具
function Write-Ci {
    param([string]$Msg, [string]$Color = 'Gray')
    Write-Host $Msg -ForegroundColor $Color
}

function Format-Elapsed {
    param([double]$Sec)
    if ($Sec -ge 3600) { return ('{0}h{1:00}m' -f [int][math]::Floor($Sec / 3600), [int](([math]::Floor($Sec) % 3600) / 60)) }
    if ($Sec -ge 60)   { return ('{0}m{1:00}s' -f [int][math]::Floor($Sec / 60), [int]($Sec % 60)) }
    return ('{0:N1}s' -f $Sec)
}

function Save-TextFile {
    param([string]$Path, [string[]]$Lines)
    $enc = New-Object System.Text.UTF8Encoding($true)
    try { [System.IO.File]::WriteAllLines($Path, [string[]]$Lines, $enc) } catch { }
}

# 当前 PowerShell 宿主可执行文件（powershell.exe 或 pwsh.exe）——子步骤用它执行 .ps1，
# 保证不会因为 PATH 上的另一个 PowerShell 版本而改变行为。
$script:PSHost = $null
function Get-PSHost {
    if ($script:PSHost) { return $script:PSHost }
    $p = $null
    try { $p = (Get-Process -Id $PID).Path } catch { }
    if (-not $p) {
        $cmd = Get-Command powershell.exe -ErrorAction SilentlyContinue
        if ($cmd) { $p = $cmd.Source }
    }
    $script:PSHost = $p
    return $p
}

# MSVC 工具链探测（惰性、只用于失败时的排查提示；不改变子脚本行为）
$script:MsvcProbe = $null
function Get-MsvcProbe {
    if ($null -ne $script:MsvcProbe) { return $script:MsvcProbe }
    $r = [pscustomobject]@{ Ready = $false; Error = '' }
    try {
        . (Join-Path $Scripts 'env-cpp.ps1') -Quiet
        $cl = Get-Command cl.exe -ErrorAction SilentlyContinue
        if ($cl -and (Test-Path $env:MCCHAJIAN_CMAKE)) { $r.Ready = $true }
        elseif (-not $cl) { $r.Error = 'vcvarsall 已加载，但 PATH 上仍没有 cl.exe' }
    } catch {
        $r.Error = $_.Exception.Message
    }
    $script:MsvcProbe = $r
    return $r
}

function Get-JavacPath {
    if ($env:JAVA_HOME) {
        $c = Join-Path $env:JAVA_HOME 'bin\javac.exe'
        if (Test-Path $c) { return $c }
        $c2 = Join-Path $env:JAVA_HOME 'bin\javac'
        if (Test-Path $c2) { return $c2 }
    }
    $cmd = Get-Command javac -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

function Get-JvmLibPath {
    if (-not $env:JAVA_HOME) { return $null }
    $dll = Join-Path $env:JAVA_HOME 'bin\server\jvm.dll'
    if (Test-Path $dll) { return $dll }
    $so = Join-Path $env:JAVA_HOME 'lib\server\libjvm.so'
    if (Test-Path $so) { return $so }
    return $null
}

# ---------------------------------------------------------------- 子进程执行
# 把子进程的原始字节按“严格 UTF-8 优先，失败退回 GBK”解码。
# 理由：同一流水里既有 UTF-8 输出（pwsh 7 / bash / javac），也有 Windows
# PowerShell 5.1 写到管道的 ANSI(GBK) 输出；统一按一种编码解必然有一半乱码。
function Convert-OutputBytes {
    param([byte[]]$Bytes)
    if ($null -eq $Bytes -or $Bytes.Length -eq 0) { return '' }
    $strict = New-Object System.Text.UTF8Encoding($false, $true)
    try { return $strict.GetString($Bytes) } catch { }
    try { return [System.Text.Encoding]::GetEncoding(936).GetString($Bytes) } catch { }
    return [System.Text.Encoding]::Default.GetString($Bytes)
}

# 用 ProcessStartInfo 直接派发：异步读 stdout/stderr 防管道死锁，支持单步超时强杀。
function Invoke-ChildProcess {
    param(
        [string]$FileName,
        [string[]]$Arguments = @(),
        [int]$TimeoutSec = 0
    )

    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FileName
    $psi.Arguments = ($Arguments -join ' ')
    $psi.WorkingDirectory = $Root
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    # 输出按原始字节抓取，事后用 Convert-OutputBytes 智能解码：
    # Windows PowerShell 5.1 子进程写管道是 ANSI 代码页（中文系统 GBK/936），
    # pwsh 7 / bash / javac 等是 UTF-8，混在同一流水里只能按字节判定。

    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $null = $proc.Start()
    } catch {
        $sw.Stop()
        return [pscustomobject]@{
            Started = $false; ExitCode = -1; TimedOut = $false
            Elapsed = $sw.Elapsed.TotalSeconds; StdOut = ''
            StdErr = ('failed to start "' + $FileName + '": ' + $_.Exception.Message)
        }
    }

    $outMs = New-Object System.IO.MemoryStream
    $errMs = New-Object System.IO.MemoryStream
    $outTask = $proc.StandardOutput.BaseStream.CopyToAsync($outMs)
    $errTask = $proc.StandardError.BaseStream.CopyToAsync($errMs)

    $finished = $true
    if ($TimeoutSec -gt 0) {
        $finished = $proc.WaitForExit($TimeoutSec * 1000)
    } else {
        $proc.WaitForExit()
    }

    $timedOut = $false
    if (-not $finished) {
        $timedOut = $true
        try { $proc.Kill() } catch { }
        try { $null = $proc.WaitForExit(5000) } catch { }
    }
    $sw.Stop()

    $o = ''; $e = ''
    try { $null = $outTask.Wait(5000) } catch { }
    try { $null = $errTask.Wait(5000) } catch { }
    try { $o = Convert-OutputBytes -Bytes $outMs.ToArray() } catch { }
    try { $e = Convert-OutputBytes -Bytes $errMs.ToArray() } catch { }
    $code = -1
    if (-not $timedOut) { try { $code = $proc.ExitCode } catch { } }

    return [pscustomobject]@{
        Started = $true; ExitCode = $code; TimedOut = $timedOut
        Elapsed = $sw.Elapsed.TotalSeconds; StdOut = $o; StdErr = $e
    }
}

# 把一步的调用参数解析出来；解析不到（缺 exe）返回 $null，由调用方按“缺工具链”处理。
# -SkipBuild 只对支持该开关的 verify-* 步骤生效（并行 lane 统一传，避免并发写 build/）。
function Resolve-StepInvocation {
    param([string]$Name, [switch]$SkipBuild)

    $ps = Get-PSHost
    $skip = @()
    if ($SkipBuild) { $skip = @('-SkipBuild') }
    # CI 已逐项跑过每个门禁，给所有 verify-* 追加 -NoRegress 关闭其内部嵌套回归（消除 O(n²) 冗余，见 docs/CI说明.md）
    $nr = @('-NoRegress')
    $base = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File')

    switch ($Name) {
        'bom' {
            $bash = Get-Command bash -ErrorAction SilentlyContinue
            if (-not $bash) { return $null }
            return [pscustomobject]@{ FileName = $bash.Source; Args = @('scripts/ensure-bom.sh') }
        }
        'env' {
            return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'check-cpp-env.ps1'))) }
        }
        'native' {
            $a = $base + @((Join-Path $Scripts 'build-native.ps1'))
            if ($RunTests) { $a += '-RunTests' }
            return [pscustomobject]@{ FileName = $ps; Args = $a }
        }
        'g1'  { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-g1.ps1'))  + $skip + $nr) } }
        'api' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'gen-api.ps1'))) } }
        'g2'  { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-g2.ps1')) + $nr) } }
        'g3a' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-g3a.ps1')) + $skip + $nr) } }
        'p3a' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p3a.ps1')) + $skip + $nr) } }
        'p3b' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p3b.ps1')) + $skip + $nr) } }
        'p3c' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p3c.ps1')) + $skip + $nr) } }
        'p4a' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p4a.ps1')) + $skip + $nr) } }
        'p4b' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p4b.ps1')) + $skip + $nr) } }
        'p5a' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p5a.ps1')) + $skip + $nr) } }
        'p5b' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p5b.ps1')) + $skip + $nr) } }
        'p6a' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p6a.ps1')) + $skip + $nr) } }
        'p6b' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p6b.ps1')) + $skip + $nr) } }
        'p6c' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p6c.ps1')) + $skip + $nr) } }
        'p6d' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p6d.ps1')) + $skip + $nr) } }
        'p7c' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p7c.ps1')) + $skip + $nr) } }
        'p8a' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p8a.ps1')) + $skip + $nr) } }
        'p8b' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p8b.ps1')) + $skip + $nr) } }
        'p8b2' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p8b2.ps1')) + $skip + $nr) } }
        'p8b3' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p8b3.ps1')) + $skip + $nr) } }
        'p11' { return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-p11.ps1')) + $skip + $nr) } }
        'gap' {
            # P3-06：纯静态审计，不依赖构建产物；不传 -SkipBuild / -NoRegress（脚本没有这两个开关）。
            return [pscustomobject]@{ FileName = $ps; Args = ($base + @((Join-Path $Scripts 'verify-gap.ps1'))) }
        }
    }
    return $null
}

# 失败时的针对性排查提示（缺工具链要说人话）
function Get-TroubleshootHints {
    param([string]$Name)

    $h = New-Object System.Collections.Generic.List[string]
    switch ($Name) {
        'bom' {
            $h.Add('未找到 bash，请安装 Git for Windows（自带 bash.exe）或 MSYS2，并把 bash 加入 PATH。')
            $h.Add('手动补齐 BOM 的等价命令：在仓库根执行 `bash scripts/ensure-bom.sh`。')
        }
        'env' {
            $msvc = Get-MsvcProbe
            if (-not $msvc.Ready) {
                $h.Add('未找到 cl.exe，请先 `. scripts\env-cpp.ps1` 或安装 VS Build Tools（MSVC v143 + Windows SDK）。')
                if ($msvc.Error) { $h.Add('env-cpp.ps1 探测失败原因：' + $msvc.Error) }
            }
            if (-not $env:MCCHAJIAN_CMAKE -or -not (Test-Path $env:MCCHAJIAN_CMAKE)) {
                $h.Add('未找到 VS 自带 CMake：确认 Build Tools 勾选了 CMake 组件（env-cpp.ps1 会把它前置到 PATH）。')
            }
            $jvm = Get-JvmLibPath
            if (-not $jvm) { $h.Add('未找到 jvm.dll / libjvm.so：JAVA_HOME 需指向 JDK 21（本机 F:\JDK21\jdk-21.0.3+9），不是 JRE。') }
        }
        'native' {
            $msvc = Get-MsvcProbe
            if (-not $msvc.Ready) {
                $h.Add('未找到 cl.exe，请先 `. scripts\env-cpp.ps1` 或安装 VS Build Tools（MSVC v143 + Windows SDK）。')
                if ($msvc.Error) { $h.Add('env-cpp.ps1 探测失败原因：' + $msvc.Error) }
            }
            $h.Add('先单独跑 `.\scripts\check-cpp-env.ps1` 看是哪一项没通过，再跑本步。')
            $h.Add('PATH 上的 `cmake` 可能是 Python 的坏 shim：本仓库统一用 env-cpp.ps1 里的 $env:MCCHAJIAN_CMAKE。')
        }
        'g1' {
            $jvm = Get-JvmLibPath
            if (-not $jvm) {
                $h.Add('未找到 jvm.dll：JAVA_HOME 必须是 JDK（不是 JRE），且 <JDK>\bin\server 要在 PATH 上。当前 JAVA_HOME=' + $env:JAVA_HOME)
            }
            $h.Add('宿主退出码 0xC0000135 = 缺 DLL（jvm.dll / mcchajian_bridge.dll）；0xC000007B = 位数不匹配。')
            $h.Add('G1 需要 java/rt 与 java/demo 的编译产物：并行模式下由“构建门禁”的 build-java-rt 提供。')
        }
        'api' {
            if (-not (Get-JavacPath)) { $h.Add('未找到 javac，请设置 JAVA_HOME 指向 JDK 21（本机 F:\JDK21\jdk-21.0.3+9）。') }
            if (-not (Test-Path (Join-Path $Root 'tools\codegen\deps-cp.txt'))) {
                $h.Add('缺少 tools/codegen/deps-cp.txt：用 Maven 解析依赖（见 docs/CI说明.md「依赖 classpath」）。')
            }
            $jarDir = Join-Path $Root 'reference\api'
            $jar = @()
            if (Test-Path $jarDir) { $jar = @(Get-ChildItem -Path $jarDir -Filter *.jar -File -ErrorAction SilentlyContinue) }
            if ($jar.Count -eq 0) { $h.Add('缺少 reference/api/*.jar：gen-api 的输入 paper-api jar 不在仓库里。') }
            $h.Add('tools/codegen/src/** 可能正在被并行修改；若报错指向生成器源码，先确认真实错误再重试。')
        }
        'g2' {
            if (-not (Get-JavacPath)) { $h.Add('未找到 javac，请设置 JAVA_HOME 指向 JDK 21（本机 F:\JDK21\jdk-21.0.3+9）。') }
            if (-not (Test-Path (Join-Path $Root 'tools\codegen\deps-cp.txt'))) {
                $h.Add('缺少 tools/codegen/deps-cp.txt：javac 的 -cp 来自该文件（Windows 用 ; 分隔）。')
            }
            $h.Add('G2 报告在 tools/codegen/reports/g2-report.md，先看「失败项」再定位。')
            $h.Add('tools/codegen/src/** 可能正在被并行修改；若四类断言里只有「可编译」失败，多半是生成器仍在改。')
        }
        'p11' {
            $h.Add('写回失败先看 docs/contracts/anvil-write-v1.md。')
            $h.Add('roundtrip hash 不等 → block_states 打包/解包不一致；exit=17 是 fixture 守卫。')
        }
        'p8b3' {
            $h.Add('双解码失败先看 tools/verify/p8b3-spec.md。')
            $h.Add('非挂载 sample 非空 → type=2/3 分支混淆。')
        }
        'gap' {
            $h.Add('缺口门禁失败先看 build/gap-audit/gap-report.md 与 build/gap-audit/verify-gap-summary.txt。')
            $h.Add('未登记静默假值 > 0 是硬红线：改真实实现 / 改诚实 UOE；确属契约默认值才登记 tools/gap-audit/allowlist.json（逐条写理由）。')
            $h.Add('UOE 增加本身只 INFO（可能是假值→诚实 UOE 的好增加）：确认后用 verify-gap.ps1 -UpdateBaseline -Reason "…" 固化基线。')
            $h.Add('裸 UOE / 新增 TODO / 空实现是 WARN：补「缺什么」说明或清债。')
        }
        'p8b2' {
            $h.Add('store 事件失败先看 tools/verify/p8b2-spec.md。')
            $h.Add('reserved 全 0 → mc_bridge_push_event 丢了 reserved 透传。')
        }
        'p8b' {
            $h.Add('C++ store 写入失败先看 tools/verify/p8b-spec.md。')
            $h.Add('哈希未变 → mc_store_set 可能仍走 stub。')
        }
        'p8a' {
            $h.Add('store 写入失败先看 tools/verify/p8a-spec.md。')
            $h.Add('prev==state → 写入坐标选到了本来就是这个方块的格（空心断言）。')
        }
        'p7c' {
            $h.Add('store 视图失败先看 tools/verify/p7c-spec.md。')
            $h.Add('crosscheck diffs>0 → 段内索引或 chunk_index 顺序错，或 attach 分支未装 fixture。')
        }
        'p6d' {
            $h.Add('句柄统一失败先看 tools/verify/p6d-spec.md。')
            $h.Add('计数变化 → 有人新增了事件（P6d 不允许）。')
        }
        'p6c' {
            $h.Add('实体伤害失败先看 tools/verify/p6c-spec.md。')
            $h.Add('[entity] 缺失 → EntityProbe 未在 tick 7 执行。')
        }
        'p6b' {
            $h.Add('Place/Location 失败先看 tools/verify/p6b-spec.md。')
            $h.Add('place-revert ok=0 → setType 未走事件，或取消后又写了。')
        }
        'p6a' {
            $h.Add('真实句柄/Join 失败先看 tools/verify/p6a-spec.md。')
            $h.Add('exceptions>0 → SimplePluginManager 丢了事件类型过滤。')
        }
        'p5b' {
            $h.Add('Bukkit 事件失败先看 tools/verify/p5b-spec.md。')
            $h.Add('[bukkit] 缺失 → Bootstrap 未接 SimplePluginManager；dispatched=0 → 事件类不可实例化。')
        }
        'p5a' {
            $h.Add('事件闭环失败先看 tools/verify/p5a-spec.md。')
            $h.Add('prev 不是 20802 → 前值被硬编码（world_init 模式 x+z*64+y*4096）。')
        }
        'p4b' {
            $h.Add('事件/方块实体失败先看 tools/verify/p4b-spec.md。')
            $h.Add('[events] 缺失 → EventRing 未初始化或 header 偏移不符；tick≠40 → EV_TICK 双写。')
        }
        'p4a' {
            $h.Add('区块池/附加数据失败先看 tools/verify/p4a-spec.md。')
            $h.Add('bench 超阈值（ns_per_op>10）多半是 CPU 竞争 / 机器负载：重跑一次确认；-Jobs 并行时本脚本会给该 lane 更高优先级。')
        }
        'p3c' {
            $h.Add('差分哈希失败先看 tools/verify/p3c-spec.md：样例字符串 → 属性顺序 → 命名空间 → 区块范围 → 索引顺序 → 0x00 分隔。')
            $h.Add('fixtures/world-20261209 必须只读；被服务器改写会直接判 FAIL。')
        }
        'p3b' {
            $h.Add('区块池/属性状态失败先看 tools/verify-p3b-spec.md 的排查表。')
            $h.Add('holes/dup 非 0 → 属性位权或声明顺序；fallbacks>0 → bool 值序或名字前缀。')
        }
        'p3a' {
            $h.Add('注册表/Anvil 失败先看 tools/verify/p3a-spec.md 的排查表。')
            $h.Add('anvil 的 unresolved>0 多半是 minecraft: 前缀或注册表缺项；bedrock_ok=0 多半是位宽/perLong/Y 序。')
        }
        'g3a' {
            if (-not (Get-JavacPath)) { $h.Add('未找到 javac，请设置 JAVA_HOME 指向 JDK 21。') }
            $h.Add('宿主输出里没有 [world] 行：可能是 -Dmcchajian.probe=0 或世界块未建（world_offset=0）。')
            $h.Add('ns_per_op 超阈值：多半是 UnsafeAccess 退化或 JIT 未预热。')
            $h.Add('报告见 tools/verify/g3a-spec.md。')
        }
    }
    return , $h
}

function Get-TailLines {
    param([string]$Text, [int]$Count = 30)
    if ([string]::IsNullOrEmpty($Text)) { return @('<无输出>') }
    $lines = @($Text -split "`r?`n" | Where-Object { $_ -ne '' -and $_.Trim() -ne '' })
    if ($lines.Count -eq 0) { return @('<无输出>') }
    if ($lines.Count -le $Count) { return $lines }
    return @($lines | Select-Object -Last $Count)
}

# ================================================================ 步骤表
$AllSteps = @(
    [pscustomobject]@{ Name = 'bom';    Desc = 'ensure-bom.sh（.ps1 UTF-8 BOM 校验/补齐）';      Java = $false },
    [pscustomobject]@{ Name = 'env';    Desc = 'check-cpp-env.ps1（C++/JDK 工具链自检）';        Java = $false },
    [pscustomobject]@{ Name = 'native'; Desc = 'build-native.ps1（CMake + MSVC/Ninja 构建）';    Java = $false },
    [pscustomobject]@{ Name = 'g1';     Desc = 'verify-g1.ps1（G1：嵌入 JVM + 桥 + 插件）';     Java = $true  },
    [pscustomobject]@{ Name = 'api';    Desc = 'gen-api.ps1（P1 API 壳生成 + javac）';           Java = $true  },
    [pscustomobject]@{ Name = 'g2';     Desc = 'verify-g2.ps1（G2：编译/重复/签名/规模）';       Java = $true  },
    [pscustomobject]@{ Name = 'g3a';    Desc = 'verify-g3a.ps1（G3a：A/B 原语 + tick 提交）';    Java = $true  },
    [pscustomobject]@{ Name = 'p3a';    Desc = 'verify-p3a.ps1（P3a：注册表 + Anvil）';           Java = $true  },
    [pscustomobject]@{ Name = 'p3b';    Desc = 'verify-p3b.ps1（P3b：区块池 + 属性状态）';        Java = $true  },
    [pscustomobject]@{ Name = 'p3c';    Desc = 'verify-p3c.ps1（P3c：与 Paper 差分哈希）';         Java = $true  },
    [pscustomobject]@{ Name = 'p4a';    Desc = 'verify-p4a.ps1（P4a：区块池 + 附加数据）';        Java = $true  },
    [pscustomobject]@{ Name = 'p4b';    Desc = 'verify-p4b.ps1（P4b：事件桥 + 方块实体）';        Java = $true  },
    [pscustomobject]@{ Name = 'p5a';    Desc = 'verify-p5a.ps1（P5a：事件双向闭环）';             Java = $true  },
    [pscustomobject]@{ Name = 'p5b';    Desc = 'verify-p5b.ps1（P5b：Bukkit 事件映射）';          Java = $true  },
    [pscustomobject]@{ Name = 'p6a';    Desc = 'verify-p6a.ps1（P6a：真实句柄 + PlayerJoin）';    Java = $true  },
    [pscustomobject]@{ Name = 'p6b';    Desc = 'verify-p6b.ps1（P6b：BlockPlace + Location）';     Java = $true  },
    [pscustomobject]@{ Name = 'p6c';    Desc = 'verify-p6c.ps1（P6c：实体伤害/死亡）';            Java = $true  },
    [pscustomobject]@{ Name = 'p6d';    Desc = 'verify-p6d.ps1（P6d：句柄统一 McWorld/McPlayer）'; Java = $true  },
    [pscustomobject]@{ Name = 'p7c';    Desc = 'verify-p7c.ps1（P7c：store 视图接真实存档）';  Java = $true  },
    [pscustomobject]@{ Name = 'p8a';    Desc = 'verify-p8a.ps1（P8a：store 镜像写入）';         Java = $true  },
    [pscustomobject]@{ Name = 'p8b';    Desc = 'verify-p8b.ps1（P8b-1：C++ store 写入）';       Java = $false },
    [pscustomobject]@{ Name = 'p8b2';   Desc = 'verify-p8b2.ps1（P8b-2：store 事件与打包）';   Java = $false },
    [pscustomobject]@{ Name = 'p8b3';   Desc = 'verify-p8b3.ps1（P8b-3：双解码真实坐标）';     Java = $true  },
    [pscustomobject]@{ Name = 'p11';    Desc = 'verify-p11.ps1（P11：Anvil 写回往返）';        Java = $false },
    [pscustomobject]@{ Name = 'gap';    Desc = 'verify-gap.ps1（P3-06：缺口不回归门禁）';      Java = $false }
)
$ValidNames = @($AllSteps | ForEach-Object { $_.Name })
$StepIndex = @{}
$n = 0
foreach ($s in $AllSteps) { $n++; $StepIndex[$s.Name] = $n }

# ================================================================ 单步执行（落盘 + 判定，不打印）
function Invoke-OneStep {
    param([string]$Name, [switch]$SkipBuild, [string]$LaneTag = 'serial')

    $idx  = $StepIndex[$Name]
    $desc = ($AllSteps | Where-Object { $_.Name -eq $Name }).Desc
    $logFile = Join-Path $LogDir ('{0:00}-{1}.log' -f $idx, $Name)

    $inv = Resolve-StepInvocation -Name $Name -SkipBuild:$SkipBuild
    $stepStart = Get-Date
    if (-not $inv) {
        $r = [pscustomobject]@{
            Started = $false; ExitCode = -1; TimedOut = $false; Elapsed = 0.0
            StdOut = ''; StdErr = ('无法开始该步：缺少可执行文件（' + $Name + '）')
        }
    } else {
        $r = Invoke-ChildProcess -FileName $inv.FileName -Arguments $inv.Args -TimeoutSec $TimeoutSec
    }
    $stepEnd = Get-Date

    # check-cpp-env.ps1 本身不设退出码（它只统计 [FAIL]），这里补一层判定
    if ($r.Started -and (-not $r.TimedOut) -and ($r.ExitCode -eq 0) -and $Name -eq 'env') {
        $failItems = @()
        if ($r.StdOut) { $failItems = @([string]$r.StdOut -split "`r?`n" | Where-Object { $_ -match '\[FAIL\]' }) }
        if ($failItems.Count -gt 0) {
            $r = [pscustomobject]@{
                Started = $r.Started; ExitCode = 9; TimedOut = $r.TimedOut
                Elapsed = $r.Elapsed; StdOut = $r.StdOut
                StdErr = ((($failItems | ForEach-Object { $_.Trim() }) -join "`n") + "`n[ci] check-cpp-env 报告 $($failItems.Count) 项未通过（脚本自身不设退出码，由 ci-local 判定）")
            }
        }
    }

    $ok = ($r.Started -and -not $r.TimedOut -and $r.ExitCode -eq 0)

    # 落盘本步日志
    $logLines = New-Object System.Collections.Generic.List[string]
    $logLines.Add('=== step: ' + $Name + '  (lane=' + $LaneTag + ') ===')
    $logLines.Add('start : ' + $stepStart.ToString('yyyy-MM-dd HH:mm:ss.fff'))
    $logLines.Add('end   : ' + $stepEnd.ToString('yyyy-MM-dd HH:mm:ss.fff'))
    $logLines.Add('cmd   : ' + $(if ($inv) { $inv.FileName + ' ' + ($inv.Args -join ' ') } else { '<none>' }))
    $logLines.Add('exit  : ' + $r.ExitCode)
    $logLines.Add('timed : ' + $r.TimedOut)
    $logLines.Add('elaps : ' + (('{0:N2}' -f $r.Elapsed) + 's'))
    $logLines.Add('')
    $logLines.Add('----- stdout -----')
    if ($r.StdOut) { foreach ($l in ([string]$r.StdOut -split "`r?`n")) { $logLines.Add($l) } }
    $logLines.Add('----- stderr -----')
    if ($r.StdErr) { foreach ($l in ([string]$r.StdErr -split "`r?`n")) { $logLines.Add($l) } }
    Save-TextFile -Path $logFile -Lines $logLines.ToArray()

    $why = 'exit=' + $r.ExitCode
    if ($r.TimedOut) { $why = 'timeout>' + $TimeoutSec + 's' }
    if (-not $r.Started) { $why = 'not-started' }

    return [pscustomobject]@{
        Name = $Name; Lane = $LaneTag; Desc = $desc; Ok = $ok
        ExitCode = $r.ExitCode; TimedOut = $r.TimedOut; Started = $r.Started
        Elapsed = $r.Elapsed; StdOut = $r.StdOut; StdErr = $r.StdErr
        LogFile = $logFile; Why = $why
    }
}

# ================================================================ 并行 lane 子进程入口
# 只在父进程用 -InternalLane 拉起时触发：串行跑给定步骤，落盘每步日志，把结果写 TSV 后退出。
if (-not [string]::IsNullOrWhiteSpace($InternalLane)) {
    $laneSteps = @($InternalLane -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
    $laneId = $env:CI_LANE_ID
    $laneTag = if ($laneId) { 'lane' + $laneId } else { 'lane' }
    $rows = New-Object System.Collections.Generic.List[object]
    foreach ($sn in $laneSteps) {
        if ($ValidNames -notcontains $sn) {
            $rows.Add([pscustomobject]@{ name = $sn; ok = $false; exit = 2; elapsed = 0.0 })
            break
        }
        Write-Ci ('[ci][' + $laneTag + '] 开始 {0:HH:mm:ss}  {1}' -f (Get-Date), $sn) 'DarkCyan'
        $res = Invoke-OneStep -Name $sn -SkipBuild -LaneTag $laneTag
        $rows.Add([pscustomobject]@{ name = $sn; ok = [bool]$res.Ok; exit = [int]$res.ExitCode; elapsed = [double][math]::Round($res.Elapsed, 3) })
        if ($res.Ok) {
            Write-Ci ('[ci][' + $laneTag + '] {0,-6} PASS  耗时 {1}' -f $sn, (Format-Elapsed $res.Elapsed)) 'Green'
        } else {
            Write-Ci ('[ci][' + $laneTag + '] {0,-6} FAIL  {1}  耗时 {2}' -f $sn, $res.Why, (Format-Elapsed $res.Elapsed)) 'Red'
            break
        }
    }
    $allOk = ($rows.Count -eq $laneSteps.Count) -and (@($rows | Where-Object { -not $_.ok }).Count -eq 0)
    if ($env:CI_LANE_RESULT) {
        # 结果用 TSV（name/ok/exit/elapsed），避免 ConvertTo-Json 在 PS5.1 对泛型 List 抛
        # “Argument types do not match”。每行一个已完成步骤。
        $sink = New-Object System.Collections.Generic.List[string]
        foreach ($rw in $rows) {
            $el = ([double]$rw.elapsed).ToString('0.###', [System.Globalization.CultureInfo]::InvariantCulture)
            $line = ('{0}' + "`t" + '{1}' + "`t" + '{2}' + "`t" + '{3}') -f $rw.name, [int]$rw.ok, [int]$rw.exit, $el
            $sink.Add([string]$line)
        }
        try { [System.IO.File]::WriteAllLines($env:CI_LANE_RESULT, $sink.ToArray(), (New-Object System.Text.UTF8Encoding($false))) } catch { }
    }
    if ($allOk) { exit 0 }
    exit 1
}

# ================================================================ 选择步骤 / 运行模式
$useOnly = (-not [string]::IsNullOrWhiteSpace($Only)) -and ($Only.Trim().ToLowerInvariant() -ne 'all')

if ($useOnly) {
    $want = @($Only -split ',' | ForEach-Object { $_.Trim().ToLowerInvariant() } | Where-Object { $_ -ne '' })
    $bad  = @($want | Where-Object { $ValidNames -notcontains $_ })
    if ($bad.Count -gt 0) {
        Write-Ci ('[ci] 参数错误：-Only 里有未知步骤名 ' + ($bad -join ', ')) 'Red'
        Write-Ci ('[ci] 合法取值：' + ($ValidNames -join ', ')) 'Yellow'
        exit 2
    }
    $selected = @()
    foreach ($s in $AllSteps) { if ($want -contains $s.Name) { $selected += $s } }
    $mode = 'serial'
} elseif ($Tier -eq 'fast') {
    $fastNames = @('bom', 'env', 'native', 'g1', 'g3a')
    $selected = @($AllSteps | Where-Object { $fastNames -contains $_.Name })
    $mode = 'serial'
} else {
    $selected = @($AllSteps)
    if ($Jobs -ge 2) {
        Write-Ci '[ci] jobs>=2 属实验性，本轮回退串行' 'Yellow'
    }
    $mode = 'serial'
}

if ($SkipJava) {
    $selected = @($selected | Where-Object { -not $_.Java })
    if ($mode -eq 'parallel') { $mode = 'serial' }
}
if ($selected.Count -eq 0) {
    Write-Ci '[ci] 参数错误：按 -Only/-SkipJava 过滤后没有剩余步骤可跑' 'Red'
    exit 2
}

$Total = $selected.Count
$effectiveJobs = if ($mode -eq 'parallel') { $Jobs } else { 1 }

# ================================================================ 开头信息
$runStamp = Get-Date
$swAll = [System.Diagnostics.Stopwatch]::StartNew()

Write-Ci '============================================================' 'Cyan'
Write-Ci ' 本地 CI（ci-local.ps1）' 'Cyan'
Write-Ci '============================================================' 'Cyan'
Write-Ci ('  root      = {0}' -f $Root)
Write-Ci ('  powershell= {0} ({1})' -f (Get-PSHost), $PSVersionTable.PSVersion)
Write-Ci ('  JAVA_HOME = {0}' -f $env:JAVA_HOME)
Write-Ci ('  tier      = {0}' -f $Tier)
Write-Ci ('  jobs      = {0}  (mode={1})' -f $Jobs, $mode)
Write-Ci ('  步骤      = {0}' -f (($selected | ForEach-Object { $_.Name }) -join ' -> '))
if ($TimeoutSec -gt 0) { Write-Ci ('  单步超时  = {0}s' -f $TimeoutSec) }
Write-Ci ('  日志目录  = {0}' -f $LogDir)
Write-Ci ''

$summary = New-Object System.Collections.Generic.List[string]
$summary.Add('ci-local.ps1  ' + $runStamp.ToString('yyyy-MM-dd HH:mm:ss'))
$summary.Add('root      = ' + $Root)
$summary.Add('tier      = ' + $Tier + '   jobs = ' + $Jobs + '   mode = ' + $mode)
$summary.Add('steps     = ' + (($selected | ForEach-Object { $_.Name }) -join ','))
$summary.Add('')

$passedCount = 0
$failedIndex = 0
$failedName  = ''
$failedOut   = ''
$fallbackSerial = $false

# ---------------------------------------------------------------- 串行执行（默认 / -Only / fast）
function Invoke-StepsSerial {
    param([object[]]$Steps, [string]$LaneTag = 'serial', [hashtable]$PassedMap = $null)
    $i = 0
    foreach ($step in $Steps) {
        $i++
        if ($script:failedIndex -gt 0) {
            Write-Ci ('[ci] [{0}/{1}] {2,-6} (L:{3}) SKIP  （前一步已失败）' -f $i, $Steps.Count, $step.Name, $LaneTag) 'DarkGray'
            $script:summary.Add(('SKIP  {0}' -f $step.Name))
            continue
        }
        Write-Ci ('[ci] [{0}/{1}] {2,-6} (L:{3}) {4}' -f $i, $Steps.Count, $step.Name, $LaneTag, $step.Desc) 'Cyan'
        Write-Ci ('[ci]           开始 {0:HH:mm:ss}' -f (Get-Date))
        $r = Invoke-OneStep -Name $step.Name -LaneTag $LaneTag
        if ($r.Ok) {
            $script:passedCount++
            if ($null -ne $PassedMap) { $PassedMap[$step.Name] = $true }
            Write-Ci ('[ci]           PASS  exit=0  耗时 {0}   （结束 {1:HH:mm:ss}）' -f (Format-Elapsed $r.Elapsed), (Get-Date)) 'Green'
            $script:summary.Add(('PASS  {0,-6} exit=0  {1}' -f $step.Name, (Format-Elapsed $r.Elapsed)))
        } else {
            $script:failedIndex = $i
            $script:failedName  = $step.Name
            $script:failedOut   = ([string]$r.StdErr + "`n" + [string]$r.StdOut)
            Write-Ci ('[ci]           FAIL  {0}  耗时 {1}   （结束 {2:HH:mm:ss}）' -f $r.Why, (Format-Elapsed $r.Elapsed), (Get-Date)) 'Red'
            $script:summary.Add(('FAIL  {0,-6} {1}  {2}' -f $step.Name, $r.Why, (Format-Elapsed $r.Elapsed)))
        }
        Write-Ci ''
    }
}

# ---------------------------------------------------------------- 并行执行（full + Jobs>=2）
function Invoke-FullParallel {
    $passed = @{}   # name -> $true

    # 1) 构建门禁（串行）：bom -> env -> native
    Write-Ci '[ci] ==== 构建门禁（串行：bom -> env -> native）====' 'Cyan'
    foreach ($sn in @('bom', 'env', 'native')) {
        $st = ($AllSteps | Where-Object { $_.Name -eq $sn })
        Write-Ci ('[ci] [gate] {0,-6} {1}' -f $sn, $st.Desc) 'Cyan'
        $r = Invoke-OneStep -Name $sn -LaneTag 'gate'
        if ($r.Ok) {
            $passed[$sn] = $true
            Write-Ci ('[ci] [gate] {0,-6} PASS  耗时 {1}' -f $sn, (Format-Elapsed $r.Elapsed)) 'Green'
            $script:summary.Add(('PASS  {0,-6} gate  {1}' -f $sn, (Format-Elapsed $r.Elapsed)))
        } else {
            Write-Ci ('[ci] [gate] {0,-6} FAIL  {1}' -f $sn, $r.Why) 'Red'
            $script:summary.Add(('FAIL  {0,-6} gate  {1}' -f $sn, $r.Why))
            $txt = [string]$r.StdErr + "`n" + [string]$r.StdOut
            foreach ($l in (Get-TailLines -Text $txt -Count 30)) { Write-Ci ('  | ' + $l) 'DarkYellow' }
            return [pscustomobject]@{ Ok = $false; Passed = 0; FailedName = $sn; FailedOut = $txt; Fallback = $false }
        }
    }

    # build-java-rt：为 g1/g3a（-SkipBuild）准备 java/rt + java/demo class（不单独计步）
    $jr = Join-Path $Scripts 'build-java-rt.ps1'
    if (Test-Path $jr) {
        Write-Ci '[ci] ==== 预构建 Java class（build-java-rt.ps1，供 -SkipBuild 的 lane 使用）====' 'Cyan'
        $prep = Invoke-ChildProcess -FileName (Get-PSHost) -Arguments @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $jr) -TimeoutSec $TimeoutSec
        $prepLog = Join-Path $LogDir '00-build-java-rt.log'
        Save-TextFile -Path $prepLog -Lines @(
            '=== prep: build-java-rt ===',
            'exit  : ' + $prep.ExitCode,
            'timed : ' + $prep.TimedOut,
            'elaps : ' + (('{0:N2}' -f $prep.Elapsed) + 's'),
            '',
            '----- stdout -----',
            [string]$prep.StdOut,
            '----- stderr -----',
            [string]$prep.StdErr
        )
        if (-not ($prep.Started -and -not $prep.TimedOut -and $prep.ExitCode -eq 0)) {
            $txt = [string]$prep.StdErr + "`n" + [string]$prep.StdOut
            Write-Ci ('[ci] 预构建 build-java-rt 失败（exit={0}），见 {1}' -f $prep.ExitCode, $prepLog) 'Red'
            foreach ($l in (Get-TailLines -Text $txt -Count 30)) { Write-Ci ('  | ' + $l) 'DarkYellow' }
            return [pscustomobject]@{ Ok = $false; Passed = $passed.Count; FailedName = 'native'; FailedOut = $txt; Fallback = $false }
        }
        Write-Ci ('[ci] build-java-rt OK  耗时 {0}' -f (Format-Elapsed $prep.Elapsed)) 'Green'
    }

    # 2) lane 定义（lane 内串行；lane 间并行；按预估体量从大到小启动，最小化尾延迟）
    #    Priority：p4a/p4b/p5a 含 ns_per_op<=10 微基准，给 AboveNormal；lane0/lane1 含 javac/JVM，给 BelowNormal。
    $laneDefs = @(
        [pscustomobject]@{ Id = 0; Steps = @('api', 'g2', 'p3a', 'p3b', 'p3c'); Weight = 80;  Priority = 'BelowNormal' },
        [pscustomobject]@{ Id = 1; Steps = @('g1', 'g3a');                          Weight = 12;  Priority = 'BelowNormal' },
        [pscustomobject]@{ Id = 2; Steps = @('p4a');                                Weight = 40;  Priority = 'AboveNormal' },
        [pscustomobject]@{ Id = 3; Steps = @('p4b');                                Weight = 75;  Priority = 'AboveNormal' },
        [pscustomobject]@{ Id = 4; Steps = @('p5a');                                Weight = 140; Priority = 'AboveNormal' }
    )
    Write-Ci ''
    Write-Ci ('[ci] ==== 并行 lane（jobs={0}，lane 内串行 / lane 间并行）====' -f $Jobs) 'Cyan'
    foreach ($ln in $laneDefs) { Write-Ci ('[ci]   lane{0}: {1}   [{2}]' -f $ln.Id, ($ln.Steps -join ' -> '), $ln.Priority) 'DarkCyan' }
    Write-Ci ''

    $pending = New-Object System.Collections.Generic.List[object]
    foreach ($ln in @($laneDefs | Sort-Object Weight -Descending)) { $pending.Add($ln) }
    $running = @{}
    $laneResults = @{}

    while ($pending.Count -gt 0 -or $running.Count -gt 0) {
        while ($running.Count -lt $Jobs -and $pending.Count -gt 0) {
            $ln = $pending[0]; $pending.RemoveAt(0)
            $resFile = Join-Path $LogDir ('lane{0}.result.tsv' -f $ln.Id)
            $outFile = Join-Path $LogDir ('lane{0}.stdout.log' -f $ln.Id)
            $errFile = Join-Path $LogDir ('lane{0}.stderr.log' -f $ln.Id)
            Remove-Item $resFile, $outFile, $errFile -ErrorAction SilentlyContinue
            $env:CI_LANE_ID = [string]$ln.Id
            $env:CI_LANE_RESULT = $resFile
            $argList = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', ('"' + $PSCommandPath + '"'),
                         '-InternalLane', ($ln.Steps -join ','), '-TimeoutSec', [string]$TimeoutSec, '-Tier', 'full', '-Jobs', '1')
            try {
                $p = Start-Process -FilePath (Get-PSHost) -ArgumentList $argList -WorkingDirectory $Root `
                        -NoNewWindow -PassThru -RedirectStandardOutput $outFile -RedirectStandardError $errFile
                try { $p.PriorityClass = [System.Diagnostics.ProcessPriorityClass]$ln.Priority } catch { }
            } catch {
                $running[$ln.Id] = [pscustomobject]@{ Proc = $null; ResultFile = $resFile; StepNames = $ln.Steps }
                continue
            }
            $running[$ln.Id] = [pscustomobject]@{ Proc = $p; ResultFile = $resFile; StepNames = $ln.Steps }
            Write-Ci ('[ci] lane{0} 启动  PID={1}  steps={2}  [{3}]' -f $ln.Id, $p.Id, ($ln.Steps -join '->'), $ln.Priority) 'DarkCyan'
        }
        $env:CI_LANE_ID = $null
        $env:CI_LANE_RESULT = $null

        # 等任意一条 lane 结束
        $exited = @()
        while ($true) {
            $exited = @($running.Keys | Where-Object { $null -eq $running[$_].Proc -or $running[$_].Proc.HasExited })
            if ($exited.Count -gt 0) { break }
            if ($running.Count -eq 0) { break }
            Start-Sleep -Milliseconds 120
        }

        foreach ($id in $exited) {
            $info = $running[$id]
            $code = -1
            if ($null -ne $info.Proc) { try { $code = $info.Proc.ExitCode } catch { } }
            $rows = @()
            if (Test-Path $info.ResultFile) {
                try {
                    foreach ($line in [System.IO.File]::ReadAllLines($info.ResultFile)) {
                        if ([string]::IsNullOrWhiteSpace($line)) { continue }
                        $pt = $line -split "`t"
                        if ($pt.Count -ge 4) {
                            $rows += [pscustomobject]@{ name = $pt[0]; ok = ($pt[1] -eq '1'); exit = [int]$pt[2]; elapsed = [double]::Parse($pt[3], [System.Globalization.CultureInfo]::InvariantCulture) }
                        }
                    }
                } catch { $rows = @() }
            }
            $laneResults[$id] = $rows
            $running.Remove($id)

            Write-Ci ('[ci] ---- lane{0} 结束  exit={1} ----' -f $id, $code) 'DarkCyan'
            foreach ($row in $rows) {
                if ($row.ok) {
                    Write-Ci ('[ci] [lane{0}] {1,-6} PASS  耗时 {2}' -f $id, $row.name, (Format-Elapsed ([double]$row.elapsed))) 'Green'
                    $script:summary.Add(('PASS  {0,-6} lane{1}  {2}' -f $row.name, $id, (Format-Elapsed ([double]$row.elapsed))))
                    $passed[$row.name] = $true
                } else {
                    Write-Ci ('[ci] [lane{0}] {1,-6} FAIL  exit={2}  耗时 {3}' -f $id, $row.name, $row.exit, (Format-Elapsed ([double]$row.elapsed))) 'Red'
                    $script:summary.Add(('FAIL  {0,-6} lane{1}  exit={2}' -f $row.name, $id, $row.exit))
                }
            }
        }
    }

    # 3) 统计未通过的步骤（并行阶段失败/未跑到的），按 AllSteps 顺序串行重跑（fallback=serial）
    $retrySet = @{}
    foreach ($ln in $laneDefs) {
        $rows = @($laneResults[$ln.Id])
        $okNames = @($rows | Where-Object { $_.ok } | ForEach-Object { $_.name })
        foreach ($sn in $ln.Steps) { if (-not $passed.ContainsKey($sn)) { $retrySet[$sn] = $true } }
    }
    $retryOrdered = @($AllSteps | Where-Object { $retrySet.ContainsKey($_.Name) } | ForEach-Object { $_.Name })

    if ($retryOrdered.Count -gt 0) {
        Write-Ci ''
        Write-Ci ('[ci] 并行阶段有 {0} 步未通过：{1}' -f $retryOrdered.Count, ($retryOrdered -join ', ')) 'Yellow'
        # 打印每个失败步日志尾部 30 行
        foreach ($sn in $retryOrdered) {
            $bLog = Join-Path $LogDir ('{0:00}-{1}.log' -f $StepIndex[$sn], $sn)
            Write-Ci ('[ci] 失败步 {0} 日志尾部 30 行（{1}）：' -f $sn, $bLog) 'Yellow'
            $txt = ''
            if (Test-Path $bLog) { try { $txt = [System.IO.File]::ReadAllText($bLog, [System.Text.Encoding]::UTF8) } catch { } }
            foreach ($l in (Get-TailLines -Text $txt -Count 30)) { Write-Ci ('  | ' + $l) 'DarkYellow' }
        }
        Write-Ci ''
        Write-Ci '[ci] 回退串行重跑未通过步骤（fallback=serial）……' 'Yellow'
        $script:failedIndex = 0; $script:failedName = ''; $script:failedOut = ''
        $retryList = @($AllSteps | Where-Object { $retrySet.ContainsKey($_.Name) })
        Invoke-StepsSerial -Steps $retryList -LaneTag 'serial' -PassedMap $passed
        if ($script:failedIndex -gt 0) {
            return [pscustomobject]@{ Ok = $false; Passed = $passed.Count; FailedName = $script:failedName; FailedOut = $script:failedOut; Fallback = $true }
        }
        return [pscustomobject]@{ Ok = $true; Passed = $passed.Count; FailedName = ''; FailedOut = ''; Fallback = $true }
    }

    return [pscustomobject]@{ Ok = ($passed.Count -ge $Total); Passed = $passed.Count; FailedName = ''; FailedOut = ''; Fallback = $false }
}

# ================================================================ 主调度
if ($mode -eq 'parallel') {
    $res = Invoke-FullParallel
    $passMap = @{}
    $passedCount = $res.Passed
    $fallbackSerial = [bool]$res.Fallback
    if (-not $res.Ok) {
        if ($null -ne $res.FailedName -and $StepIndex.ContainsKey($res.FailedName)) { $failedIndex = $StepIndex[$res.FailedName] }
        else { $failedIndex = 1 }
        $failedName = $res.FailedName
        $failedOut  = $res.FailedOut
    }
} else {
    Invoke-StepsSerial -Steps $selected -LaneTag 'serial'
}

$swAll.Stop()
$totalElapsed = $swAll.Elapsed.TotalSeconds

# ================================================================ 结论
if ($failedIndex -gt 0) {
    Write-Ci '------------------------------------------------------------' 'Red'
    Write-Ci ('[ci] 失败步骤：第 {0} 步 {1}' -f $failedIndex, $failedName) 'Red'
    if ($StepIndex.ContainsKey($failedName)) {
        $fLog = Join-Path $LogDir ('{0:00}-{1}.log' -f $StepIndex[$failedName], $failedName)
        Write-Ci ('[ci] 完整日志：{0}' -f $fLog) 'Yellow'
        if ((Test-Path $fLog) -and [string]::IsNullOrWhiteSpace($failedOut)) {
            try { $failedOut = [System.IO.File]::ReadAllText($fLog, [System.Text.Encoding]::UTF8) } catch { }
        }
    }
    Write-Ci ('[ci] 该步日志尾部 30 行：') 'Yellow'
    foreach ($l in (Get-TailLines -Text $failedOut -Count 30)) { Write-Ci ('  | ' + $l) 'DarkYellow' }

    $hints = Get-TroubleshootHints -Name $failedName
    if ($hints.Count -gt 0) {
        Write-Ci ''
        Write-Ci '[ci] 排查提示：' 'Yellow'
        foreach ($hh in $hints) { Write-Ci ('  * ' + $hh) 'Yellow' }
    }
    Write-Ci ''
}

$summary.Add('')
$tailTag = if ($fallbackSerial) { ' fallback=serial' } else { '' }
if ($failedIndex -eq 0) {
    $summary.Add(('CI RESULT: PASS ({0}/{1}, {2}, jobs={3}){4}' -f $passedCount, $Total, (Format-Elapsed $totalElapsed), $effectiveJobs, $tailTag))
} else {
    $summary.Add(('CI RESULT: FAIL (第 {0} 步)' -f $failedIndex))
    $summary.Add(('[ci] 失败步骤 = {0}' -f $failedName))
}
Save-TextFile -Path (Join-Path $LogDir 'summary.txt') -Lines $summary.ToArray()

Write-Ci '============================================================' 'Cyan'
if ($failedIndex -eq 0) {
    Write-Ci ('  总耗时 {0}   jobs={1}' -f (Format-Elapsed $totalElapsed), $effectiveJobs) 'Cyan'
} else {
    Write-Ci ('  已通过 {0}/{1} 步，总耗时 {2}' -f $passedCount, $Total, (Format-Elapsed $totalElapsed)) 'Cyan'
}
Write-Ci '============================================================' 'Cyan'
if ($failedIndex -eq 0) {
    Write-Host ('CI RESULT: PASS ({0}/{1}, {2}, jobs={3}){4}' -f $passedCount, $Total, (Format-Elapsed $totalElapsed), $effectiveJobs, $tailTag)
    exit 0
}
Write-Host ('CI RESULT: FAIL (第 {0} 步)' -f $failedIndex)
exit 1
