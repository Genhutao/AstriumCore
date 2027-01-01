# ============================================================
#  构建 C++ 宿主骨架（CMake Presets + MSVC/Ninja）
#
#  用法：
#    .\scripts\build-native.ps1                     # Debug
#    .\scripts\build-native.ps1 -Preset msvc-x64-rel
#    .\scripts\build-native.ps1 -RunTests
#    .\scripts\build-native.ps1 -Clean
#    .\scripts\build-native.ps1 -Force              # 发布持续受阻时允许结束宿主进程（默认绝不结束）
#
#  并发/干扰防护（多 agent 同时"构建 + 门禁"时）：
#    - 全局构建锁 build/.locks/build.lock：拿不到就等待（默认 300s），超时明确报错；
#    - 编译/链接写入 build/native/<preset>.staging/，成功后用 File.Replace 原子发布到
#      build/native/<preset>/ —— 门禁/宿主全程只能看到完整文件，链接窗口不再缺 DLL；
#      运行中的宿主继续使用旧映像，因此发布【不需要等待、也不会结束】它们；
#    - 默认【绝不】结束 mcchajian_host 进程（仅显式 -Force 时才在发布持续受阻时结束）；
#    - 链接失败（LNK1168/LNK1104 等文件锁类）自动重试 3 次、每次间隔 10s。
#
#  说明：显式使用 VS 自带的 cmake/ctest，避免 PATH 上的 Python shim。
# ============================================================
[CmdletBinding()]
param(
    [ValidateSet('msvc-x64-debug', 'msvc-x64-rel')][string]$Preset = 'msvc-x64-debug',
    [switch]$RunTests,
    [switch]$Clean,
    [switch]$Force,
    # 跳过 AppCDS 归档生成（默认生成；运行期缺归档会自动回退无 CDS）
    [switch]$SkipCds,
    [ValidateRange(1, 3600)][int]$LockTimeoutSec = 300,
    # Dispatch E2E only: compile against the generated table from this directory,
    # using a private CMake build root and leaving normal outputs untouched.
    [string]$ShadowDispatchTableDir = '',
    [string]$ShadowDispatchBuildDir = '',
    # 跳过构建卫生清理（默认开启）：构建前后清理 MSVC 链接中断/失败残留（~RF*.TMP、半截 .ilk/.exp）
    [switch]$SkipHygiene
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$NativeDir = Join-Path $Root 'native'
if ([bool]$ShadowDispatchTableDir -ne [bool]$ShadowDispatchBuildDir) {
    throw '-ShadowDispatchTableDir and -ShadowDispatchBuildDir must be supplied together'
}

. (Join-Path $PSScriptRoot 'env-cpp.ps1') -Quiet
. (Join-Path $PSScriptRoot 'build-lib.ps1')

if (-not $env:MCCHAJIAN_CMAKE -or -not (Test-Path $env:MCCHAJIAN_CMAKE)) {
    throw "找不到 VS 自带 cmake：$env:MCCHAJIAN_CMAKE（请检查 env-cpp.ps1）"
}

$FinalDir = Join-Path (Join-Path $Root 'build') ('native\' + $Preset)
$StageDir = Join-Path (Join-Path $Root 'build') ('native\' + $Preset + '.staging')
if ($ShadowDispatchBuildDir) {
    if ($Clean -or $Force -or $RunTests) { throw 'Private dispatch builds do not support -Clean, -Force or -RunTests' }
    $shadowTableRoot = (Resolve-Path -LiteralPath $ShadowDispatchTableDir).Path
    foreach ($name in @('shadow_dispatch_table.h', 'shadow_dispatch_table.cpp', 'shadow_layout.h')) {
        if (-not (Test-Path -LiteralPath (Join-Path $shadowTableRoot $name) -PathType Leaf)) {
            throw "incomplete generated dispatch table: $shadowTableRoot ($name missing)"
        }
    }
    $shadowBuildRoot = [System.IO.Path]::GetFullPath($ShadowDispatchBuildDir)
    # The directory must be new: no stale CMake cache, product outputs, or previous evidence.
    New-Item -ItemType Directory -Path $shadowBuildRoot | Out-Null
    $FinalDir = Join-Path $shadowBuildRoot 'final'
    $StageDir = Join-Path $shadowBuildRoot 'staging'
    $SkipCds = $true
    $SkipHygiene = $true
}
$BuildType = if ($Preset -eq 'msvc-x64-rel') { 'RelWithDebInfo' } else { 'Debug' }
$PublishNames = @(
    'mcchajian_host.exe', 'mcchajian_bridge.dll',
    'mcchajian_bridge.lib', 'mcchajian_bridge.exp',
    'mcchajian_bridge.pdb', 'mcchajian_host.pdb',
    'mcchajian_bridge.ilk', 'mcchajian_host.ilk'
)

# ----------------------------------------------------------------------------
#  构建卫生（hygiene）：清理 MSVC 链接器中断/失败残留
#
#  为什么需要：链接/发布被中断（agent 被强杀、构建窗口被打断）会留下
#    build/native/<preset>/**/mcchajian_bridge.dll~RF<hash>.TMP（replace-file 临时文件），
#    以及半截 *.ilk / *.exp（增量链接状态）。它们会持续堆积（实测 134 个 ~RF*.TMP）。
#  本脚本只清理这类"永不属正式产物"的文件，dll/lib/exe/pdb/cds 一律不动；
#  staging 目录整体保留（避免下次全量重编）。
# ----------------------------------------------------------------------------
function Get-LinkResidueFiles {
    param(
        [Parameter(Mandatory = $true)][string]$Dir,
        [switch]$IncludeIntermediates,
        [datetime]$Since = [datetime]::MinValue
    )
    if (-not (Test-Path -LiteralPath $Dir)) { return @() }
    $found = @()
    foreach ($f in @(Get-ChildItem -LiteralPath $Dir -Recurse -File -ErrorAction SilentlyContinue)) {
        $isRfTmp = ($f.Name -match '~RF.*\.TMP$')
        $isInter = ($IncludeIntermediates -and ($f.Name -match '(\.ilk|\.exp)$'))
        if (-not ($isRfTmp -or $isInter)) { continue }
        if ($f.LastWriteTime -lt $Since) { continue }
        $found += $f
    }
    return $found
}

# 构建开始时：清理 build/native 下超过 N 小时（默认 1h）的链接临时文件。
# 只碰 ~RF*.TMP（MSVC 临时文件，永不为正式产物）；有构建锁保护，不会误删并发构建。
function Remove-StaleLinkTemp {
    param(
        [Parameter(Mandatory = $true)][string]$Root,
        [double]$OlderThanHours = 1
    )
    $native = Join-Path (Join-Path $Root 'build') 'native'
    if (-not (Test-Path -LiteralPath $native)) { return 0 }
    $cut = (Get-Date).AddHours(-$OlderThanHours)
    $removed = 0
    foreach ($f in @(Get-ChildItem -LiteralPath $native -Recurse -File -Filter '*~RF*.TMP' -ErrorAction SilentlyContinue)) {
        if ($f.LastWriteTime -ge $cut) { continue }
        try {
            Remove-Item -LiteralPath $f.FullName -Force -ErrorAction SilentlyContinue
            if (-not (Test-Path -LiteralPath $f.FullName)) { $removed++ }
        }
        catch { }
    }
    if ($removed -gt 0) {
        Write-Host ("[build] 已清理过期链接临时文件 {0} 个（超过 {1} 小时）" -f $removed, $OlderThanHours) -ForegroundColor DarkGray
    }
    return $removed
}

# 构建结束时：清理【本次构建尝试】在 staging / final 里产生的链接残留。
#  - 始终清 ~RF*.TMP（本次尝试窗口内产生的）；
#  - 失败时额外清本次产生的半截 .ilk/.exp（下次链接自动重建）。
function Remove-AttemptLinkTemp {
    param(
        [Parameter(Mandatory = $true)][string[]]$Dirs,
        [datetime]$Since = [datetime]::MinValue,
        [switch]$IncludeIntermediates
    )
    $removed = 0
    foreach ($d in $Dirs) {
        if (-not $d) { continue }
        foreach ($f in @(Get-LinkResidueFiles -Dir $d -IncludeIntermediates:$IncludeIntermediates -Since $Since)) {
            try {
                Remove-Item -LiteralPath $f.FullName -Force -ErrorAction SilentlyContinue
                if (-not (Test-Path -LiteralPath $f.FullName)) { $removed++ }
            }
            catch { }
        }
    }
    if ($removed -gt 0) {
        Write-Host ("[build] 已清理本次构建的链接临时残留 {0} 个" -f $removed) -ForegroundColor DarkGray
    }
    return $removed
}

# ----------------------------------------------------------------------------
#  AppCDS 归档生成（构建产物，不入库；失败只告警，不阻断构建）
#
#  为什么 jar 化：HotSpot 的 CDS 只归档 JAR/module 里的类；目录 classpath 里的类
#  会被跳过，且 dynamic dump 遇到"已被使用"的非空目录会直接失败（实测：
#  "Cannot have non-empty directory in paths"）。故先把 java/rt、java/demo 的
#  class 目录打成 rt.jar / demo.jar，再用 jar 布局 dump 一次 dynamic 归档。
#
#  产物：build/native/cds/<preset>/{rt.jar,demo.jar,app.jsa,app.meta,dump.log}
#  运行期（native/src/host/jvm_host.cpp）严格校验归档+元数据后才启用；归档缺失/
#  损坏/classpath 变化/java 源码比归档新 → 自动回退目录 classpath（与无 CDS 一致）。
#  陈旧检测：rt.jar 比 app.jsa 新 → 先删归档再 dump（audit: docs/audits/2026-12-11-appcds-trap.md）
# ----------------------------------------------------------------------------
function Set-EnvOrRemove {
    param([string]$Name, $Value)
    if ($null -eq $Value) {
        Remove-Item -LiteralPath ('Env:\' + $Name) -ErrorAction SilentlyContinue
    }
    else {
        Set-Item -LiteralPath ('Env:\' + $Name) -Value $Value -ErrorAction SilentlyContinue
    }
}

function Invoke-CdsArchiveBuild {
    param(
        [Parameter(Mandatory = $true)][string]$Root,
        [Parameter(Mandatory = $true)][string]$Preset,
        [Parameter(Mandatory = $true)][string]$FinalDir
    )

    $exe = Join-Path $FinalDir 'mcchajian_host.exe'
    $rtClasses = Join-Path $Root 'java\rt\build\classes'
    $demoClasses = Join-Path $Root 'java\demo\build\classes'
    if (-not (Test-Path -LiteralPath $exe)) {
        Write-Host '[build] CDS 跳过：宿主 exe 不存在' -ForegroundColor Yellow
        return
    }
    if (-not (Test-Path -LiteralPath (Join-Path $rtClasses 'com\mcchajian\rt\Bootstrap.class'))) {
        Write-Host '[build] CDS 跳过：java/rt class 未构建（先运行 scripts/build-java-rt.ps1）' -ForegroundColor Yellow
        return
    }

    $cdsDir = Join-Path $Root ('build\native\cds\' + $Preset)
    New-Item -ItemType Directory -Force -Path $cdsDir | Out-Null

    # 与运行期同一个 JDK（JAVA_HOME，缺失时回退 PATH 上的 jar.exe）
    $jarExe = $null
    if ($env:JAVA_HOME) {
        $candidate = Join-Path $env:JAVA_HOME 'bin\jar.exe'
        if (Test-Path -LiteralPath $candidate) { $jarExe = $candidate }
    }
    if (-not $jarExe) {
        $cmd = Get-Command jar.exe -ErrorAction SilentlyContinue
        if ($cmd) { $jarExe = $cmd.Source }
    }
    if (-not $jarExe) {
        Write-Host '[build] CDS 跳过：找不到 jar.exe（JAVA_HOME 未设置）' -ForegroundColor Yellow
        return
    }

    # ---- 1) jar 化：先写临时文件，再目录项级原子换入（并发宿主只会看到完整 jar）----
    foreach ($pair in @(@('rt.jar', $rtClasses), @('demo.jar', $demoClasses))) {
        $name = [string]$pair[0]
        $src = [string]$pair[1]
        if (-not (Test-Path -LiteralPath $src)) { throw "class 目录不存在: $src" }
        $tmp = Join-Path $cdsDir ('.' + $name + '.tmp-' + $PID)
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
        & $jarExe --create --file $tmp --no-compress -C $src .
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $tmp)) {
            throw "jar 打包失败（exit=$LASTEXITCODE）: $name"
        }
        $dst = Join-Path $cdsDir $name
        if (Test-Path -LiteralPath $dst) {
            try { [System.IO.File]::Replace($tmp, $dst, [NullString]::Value) }
            catch { Remove-Item -LiteralPath $dst -Force -ErrorAction SilentlyContinue; Move-Item -LiteralPath $tmp -Destination $dst -Force }
        }
        else {
            Move-Item -LiteralPath $tmp -Destination $dst -Force
        }
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue }
    }

    # ---- 1.5) CDS 陈旧检测：归档必须比 rt.jar 新（Release/Debug 走同一个函数，两个 preset 都覆盖）----
    #  运行期（native/src/host/jvm_host.cpp）以 meta 里记录的 rt.jar size/mtime 作为 classpath 指纹：
    #  rt.jar 每次构建都会重新 jar 化（mtime 必然变新），旧归档随之失效 ——
    #    · 轻则 JVM 拒用归档：启动退回目录 classpath，启动退化 −18~20%；
    #    · 重则 host 读到归档里的旧类（GetStaticMethodID 找不到新方法 → 静默失败）。
    #  所以只要 rt.jar 比 app.jsa 新（或 app.meta 缺失），先删掉这对归档，让下面的 dump 必然重跑；
    #  dump 若因 java class 滞后而被跳过，宁缺毋滥（运行期回退目录 classpath，功能正确）。
    $rtJarPath = Join-Path $cdsDir 'rt.jar'
    $cdsArchive = Join-Path $cdsDir 'app.jsa'
    $cdsMeta = Join-Path $cdsDir 'app.meta'
    $cdsStale = $false
    $cdsStaleWhy = ''
    if ((-not (Test-Path -LiteralPath $cdsArchive)) -or (-not (Test-Path -LiteralPath $cdsMeta))) {
        $cdsStale = $true
        $cdsStaleWhy = 'archive/meta missing'
    }
    elseif ((Get-Item -LiteralPath $rtJarPath).LastWriteTimeUtc -gt
        (Get-Item -LiteralPath $cdsArchive).LastWriteTimeUtc) {
        $cdsStale = $true
        $cdsStaleWhy = 'app.jsa older than rt.jar'
    }
    if ($cdsStale) {
        Write-Host ("[cds] {0}: archive stale ({1}) -> removing app.jsa/app.meta, dump will regenerate" -f `
                $Preset, $cdsStaleWhy) -ForegroundColor Yellow
        Remove-Item -LiteralPath $cdsArchive -Force -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $cdsMeta -Force -ErrorAction SilentlyContinue
    }

    # ---- 2) dump：跑一次正常启动，JVM 在 DestroyJavaVM 时生成 dynamic 归档 ----
    $dumpLog = Join-Path $cdsDir 'dump.log'
    $prevDump = $env:MCCHAJIAN_CDS_DUMP
    $prevMods = $env:MCCHAJIAN_MODS_DIR
    $prevShadow = $env:MCCHAJIAN_SHADOW_CLASSES
    $prevProbe = $env:MCCHAJIAN_PROBE
    $prevClasslog = $env:MCCHAJIAN_CLASSLOG
    $prevCdslog = $env:MCCHAJIAN_CDS_LOG
    $dumpRc = -1
    $env:MCCHAJIAN_CDS_DUMP = '1'
    $env:MCCHAJIAN_MODS_DIR = ''
    $env:MCCHAJIAN_SHADOW_CLASSES = ''
    $env:MCCHAJIAN_PROBE = ''
    $env:MCCHAJIAN_CLASSLOG = ''
    $env:MCCHAJIAN_CDS_LOG = ''
    try {
        Push-Location -LiteralPath $Root
        try {
            # 宿主 dump 会往 stderr 写诊断行（classpath 行等）；脚本级 Stop 策略会把
            # 原生命令的 stderr 当成终止错误。这里临时放宽为 Continue，只按退出码 +
            # dump.log 判定 dump 成败（否则"dump 成功"也会被误判成失败）。
            $prevEap = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            try {
                & $exe 40 --fast *> $dumpLog
                $dumpRc = $LASTEXITCODE
            }
            finally { $ErrorActionPreference = $prevEap }
        }
        finally { Pop-Location }
    }
    finally {
        Set-EnvOrRemove 'MCCHAJIAN_CDS_DUMP' $prevDump
        Set-EnvOrRemove 'MCCHAJIAN_MODS_DIR' $prevMods
        Set-EnvOrRemove 'MCCHAJIAN_SHADOW_CLASSES' $prevShadow
        Set-EnvOrRemove 'MCCHAJIAN_PROBE' $prevProbe
        Set-EnvOrRemove 'MCCHAJIAN_CLASSLOG' $prevClasslog
        Set-EnvOrRemove 'MCCHAJIAN_CDS_LOG' $prevCdslog
    }

    $archive = Join-Path $cdsDir 'app.jsa'
    $meta = Join-Path $cdsDir 'app.meta'
    $dumpText = ''
    if (Test-Path -LiteralPath $dumpLog) {
        $dumpText = [string](Get-Content -LiteralPath $dumpLog -Raw -ErrorAction SilentlyContinue)
    }
    if ($dumpRc -ne 0) {
        Write-Host ("[build] CDS 归档生成失败：dump exit={0}（详见 {1}）" -f $dumpRc, $dumpLog) -ForegroundColor Yellow
        return
    }
    if (($dumpText -notmatch 'cds dump complete') -or (-not (Test-Path -LiteralPath $archive)) -or
        (-not (Test-Path -LiteralPath $meta))) {
        # 把宿主 preflight 的跳过原因透出来：常见是 "java classes older than sources"，
        # 此时必须【先】跑 scripts/build-java-rt.ps1 再 build-native，否则归档永远不更新。
        $skipReason = ''
        foreach ($l in @($dumpText -split "`n")) {
            if ($l -match 'cds dump skipped:') {
                $skipReason = $l.Trim()
                break
            }
        }
        $reason = 'dump 未完成（java class 比源码旧时会自动跳过；详见 dump.log）'
        Write-Host ("[build] CDS 归档未生成：{0} {1}" -f $reason, $dumpLog) -ForegroundColor Yellow
        if ($skipReason) {
            Write-Host ("[build] CDS skip reason: {0}" -f $skipReason) -ForegroundColor Yellow
        }
        return
    }

    $size = (Get-Item -LiteralPath $archive).Length
    Write-Host ("[build] CDS 归档已生成：{0} ({1:N0} bytes) + app.meta（cds dir: {2}）" -f `
            'app.jsa', $size, $cdsDir) -ForegroundColor Green
    # ---- 3) 落盘校验：归档必须比 rt.jar 新（运行期用 rt.jar 的 size/mtime 做 classpath 指纹）----
    $rtJarStat = Get-Item -LiteralPath (Join-Path $cdsDir 'rt.jar') -ErrorAction SilentlyContinue
    $archiveStat = Get-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    if ($rtJarStat -and $archiveStat -and
        ($archiveStat.LastWriteTimeUtc -lt $rtJarStat.LastWriteTimeUtc)) {
        Write-Host ("[cds] 警告：app.jsa 仍比 rt.jar 旧（{0} < {1}），宿主会回退目录 classpath" -f `
                $archiveStat.LastWriteTime.ToString('HH:mm:ss'), $rtJarStat.LastWriteTime.ToString('HH:mm:ss')) `
            -ForegroundColor Yellow
    }
    else {
        Write-Host ("[cds] fresh: app.jsa ({0}) >= rt.jar ({1}) [{2}]" -f `
                $archiveStat.LastWriteTime.ToString('HH:mm:ss'), $rtJarStat.LastWriteTime.ToString('HH:mm:ss'), $Preset) `
            -ForegroundColor Green
    }

}

# 全局构建锁：与 build-java-rt / gen-registry / gen-api / build-codegen 共用，
# 保证同一时刻只有一个构建在写产物（并发方等待而不是 LNK1168 失败）。
$lock = Enter-BuildLock -Root $Root -Name 'build' -TimeoutSec $LockTimeoutSec -Purpose ("build-native " + $Preset)
try {
    # 本次构建尝试的起始时间：用于区分"本次尝试产生的中间残留"与历史产物
    # （结束时只清这个时间点之后产生的 .ilk/.exp；开始时另按 1 小时阈值清 ~RF*.TMP）。
    $buildStart = Get-Date
    $buildOk = $false
    # 构建开始卫生：清理 build/native 下超过 1 小时的链接临时文件（~RF*.TMP），
    # 这些是 MSVC 链接器被中断后的 replace-file 临时文件，永远不是正式产物。
    if (-not $SkipHygiene) {
        [void](Remove-StaleLinkTemp -Root $Root -OlderThanHours 1)
    }
    if ($Clean) {
        foreach ($d in @($StageDir, $FinalDir)) {
            if (Test-Path -LiteralPath $d) { Remove-Item -LiteralPath $d -Recurse -Force }
        }
        Write-Host "[build] 已清理 staging/final 产物目录（$Preset）" -ForegroundColor Yellow
    }

    if (-not (Test-Path -LiteralPath $FinalDir)) {
        New-Item -ItemType Directory -Force -Path $FinalDir | Out-Null
    }

    # 配置到 staging 目录（最终目录留给"原子发布"的产物）
    Write-Host "[build] configure ($Preset -> staging)" -ForegroundColor Cyan
    $cmakeArgs = @('-S', $NativeDir, '-B', $StageDir, '-G', 'Ninja',
        "-DCMAKE_BUILD_TYPE=$BuildType", '-DCMAKE_EXPORT_COMPILE_COMMANDS=ON',
        "-DCMAKE_PROJECT_mcchajian_INCLUDE:FILEPATH=$NativeDir/cmake/msvc-show-includes.cmake")
    $originalCxxFlags = $env:CXXFLAGS
    try {
        if ($ShadowDispatchBuildDir) {
            # CMake reads CXXFLAGS into the fresh cache, avoiding Windows PowerShell's
            # native argument quote handling for an include directory with spaces.
            $env:CXXFLAGS = '{0} /DMC_SHADOW_DISPATCH_TABLE_OVERRIDE /I"{1}"' -f $originalCxxFlags, $shadowTableRoot
            Write-Host "[dispatch-table] include: $shadowTableRoot"
        }
        & $env:MCCHAJIAN_CMAKE @cmakeArgs
        if ($LASTEXITCODE -ne 0) { throw "configure 失败 (exit $LASTEXITCODE)" }
    }
    finally {
        if ($ShadowDispatchBuildDir) { $env:CXXFLAGS = $originalCxxFlags }
    }

    # 构建（编译/链接都发生在 staging：不触碰门禁正在使用的最终产物，
    # 也无需结束任何正在运行的宿主进程）
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        Write-Host ("[build] build (staging, 第 {0}/3 次)" -f $attempt) -ForegroundColor Cyan
        $lines = New-Object System.Collections.Generic.List[string]
        & $env:MCCHAJIAN_CMAKE --build $StageDir 2>&1 | ForEach-Object {
            $s = [string]$_
            $lines.Add($s)
            Write-Host $s
        }
        $code = $LASTEXITCODE
        if ($code -eq 0) { $buildOk = $true; break }

        $text = ($lines -join "`n")
        $lockLike = ($text -match '(?i)LNK1168|LNK1104|LNK1201|cannot open file|无法打开文件|Access is denied|拒绝访问')
        if (-not $lockLike -or $attempt -ge 3) { break }
        Write-Host "[build] 构建失败疑似文件锁（LNK1168 类），10s 后重试（门禁/杀软可能短暂占用文件）" -ForegroundColor Yellow
        Start-Sleep -Seconds 10
    }
    if (-not $buildOk) { throw "build 失败（详见上方输出）" }

    # 原子发布：无变化则跳过；运行中的宿主不等待、不结束（见 build-lib.ps1）
    Publish-BuildArtifacts -Root $Root -StageDir $StageDir -FinalDir $FinalDir `
        -Names $PublishNames -Force:$Force -Tag 'build'

    # AppCDS：生成/更新 dynamic CDS 归档（构建产物）。失败只告警，不阻断构建。
    if (-not $SkipCds) {
        try {
            Invoke-CdsArchiveBuild -Root $Root -Preset $Preset -FinalDir $FinalDir
        }
        catch {
            Write-Host ("[build] CDS 归档生成失败（运行期会自动回退无 CDS）：{0}" -f `
                    $_.Exception.Message) -ForegroundColor Yellow
        }
    }

    if ($RunTests) {
        Write-Host "[build] test" -ForegroundColor Cyan
        & $env:MCCHAJIAN_CTEST --test-dir $StageDir --output-on-failure
        if ($LASTEXITCODE -ne 0) { throw "测试失败 (exit $LASTEXITCODE)" }
    }
}
finally {
    # 构建结束卫生：只清【本次构建尝试】在 staging / final 里留下的链接临时文件。
    #  - 成功：仅清 ~RF*.TMP（MSVC 链接中断残留，永不属正式产物）；
    #  - 失败/异常：额外清本次产生的半截 .ilk / .exp（增量链接状态，下次链接自动重建）。
    #  绝不删 staging 目录整体（否则下次全量重编），也绝不碰 dll/exe/pdb/cds 等正式产物。
    #  清理异常只告警，不替换/吞掉原始异常（finally 结束后原异常照常抛出）。
    if (-not $SkipHygiene) {
        try {
            $cleanDirs = @($StageDir, $FinalDir)
            $inclIntermediates = -not $buildOk
            [void](Remove-AttemptLinkTemp -Dirs $cleanDirs -Since $buildStart -IncludeIntermediates:$inclIntermediates)
        }
        catch {
            Write-Host ("[build] 构建残留清理失败（不改变构建结果）：{0}" -f $_.Exception.Message) -ForegroundColor Yellow
        }
    }
    Exit-BuildLock $lock
}
