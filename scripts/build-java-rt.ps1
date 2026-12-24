#Requires -Version 5.1
# ============================================================
#  build-java-rt.ps1 —— 编译 P0 Java 转接口(java/rt)与演示插件(java/demo)
#
#  用法（在仓库根或任意目录）：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
#
#  说明：
#    - 优先 dot-source scripts/env.ps1 取得 JDK 21；缺失则回退到 JAVA_HOME / PATH。
#    - javac --release 21 -encoding UTF-8，分别编译到各自 build/classes。
#    - 本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot

# ---- JDK ----
$envScript = Join-Path $PSScriptRoot 'env.ps1'
if (Test-Path $envScript) {
    . $envScript -Quiet
}

$javac = 'javac'
if ($env:JAVA_HOME) {
    $candidate = Join-Path $env:JAVA_HOME 'bin\javac.exe'
    if (Test-Path $candidate) {
        $javac = $candidate
    }
}

# ---- 路径 ----
$rtSrc   = Join-Path $Root 'java\rt\src'
$rtOut   = Join-Path $Root 'java\rt\build\classes'
$rtStage = Join-Path $Root ("java\rt\build\classes.stage." + $PID)
$rtOld   = Join-Path $Root ("java\rt\build\classes.old." + $PID)
$demoSrc = Join-Path $Root 'java\demo\src'
$demoOut = Join-Path $Root 'java\demo\build\classes'
$demoStage = Join-Path $Root ("java\demo\build\classes.stage." + $PID)
$demoOld   = Join-Path $Root ("java\demo\build\classes.old." + $PID)

if (-not (Test-Path $rtSrc)) {
    throw "找不到 java/rt 源码目录：$rtSrc"
}
if (-not (Test-Path $demoSrc)) {
    throw "找不到 java/demo 源码目录：$demoSrc"
}

$rtFiles = @(Get-ChildItem -Path $rtSrc -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$demoFiles = @(Get-ChildItem -Path $demoSrc -Recurse -Filter *.java | ForEach-Object { $_.FullName })
# javac @argfile：Windows 命令行 32767 字符上限的规避（源文件数增长后会超限）。
# 每个路径加双引号 + 正斜杠无关，javac argfile 支持空白分隔与引号包裹。
function Write-JavacArgFile {
    param([Parameter(Mandatory = $true)][string]$Path,
          [Parameter(Mandatory = $true)][string[]]$Files)
    $lines = foreach ($f in $Files) { '"' + ($f -replace '\\', '/') + '"' }
    # 必须用「无 BOM」UTF-8：PowerShell 5.1 的 Set-Content -Encoding UTF8 会带 BOM，
    # 而 javac 会把 BOM 当成文件名首字符 -> 「错误: 无效文件名: ?J:/...」。
    [System.IO.File]::WriteAllLines($Path, $lines, (New-Object System.Text.UTF8Encoding($false)))
}
$rtArgFile = Join-Path $rtStage 'rt-sources.txt'
$demoArgFile = Join-Path $demoStage 'demo-sources.txt'


if ($rtFiles.Count -eq 0)   { throw "java/rt 下没有 .java 源文件" }
if ($demoFiles.Count -eq 0) { throw "java/demo 下没有 .java 源文件" }

# ---- 构建锁（全局锁，与 build-native / gen-registry / gen-api 共用）----
# 拿不到锁 → 等待（默认 300s）而不是直接失败；持锁进程退出（含被强杀）时
# Windows 自动关闭句柄，不会留下需要人工清理的死锁文件。
. (Join-Path $PSScriptRoot 'build-lib.ps1')
$lock = Enter-BuildLock -Root $Root -Name 'build' -TimeoutSec 300 -Purpose 'build-java-rt'

try {
# ---- 清理并重建输出目录 ----
# 先清 staging；正式目录只在最后一步换入（并发方不会看到"半空目录"）
foreach ($d in @($rtStage, $rtOld, $demoStage, $demoOld)) {
    if (Test-Path $d) { Remove-Item -Recurse -Force $d }
}
New-Item -ItemType Directory -Force -Path $rtStage   | Out-Null
New-Item -ItemType Directory -Force -Path $demoStage | Out-Null
if (-not (Test-Path $rtOut))   { New-Item -ItemType Directory -Force -Path $rtOut   | Out-Null }
if (-not (Test-Path $demoOut)) { New-Item -ItemType Directory -Force -Path $demoOut | Out-Null }
# stage 目录已就绪，现在写 javac @argfile
Write-JavacArgFile -Path $rtArgFile   -Files $rtFiles
Write-JavacArgFile -Path $demoArgFile -Files $demoFiles

# ---- classpath：生成物（API 壳）+ 依赖 ----
# P5b 起，java/rt 手写类需要引用生成物中的 org.bukkit.Material / World / Player 等
$genClasses = Join-Path $Root 'tools\codegen\gen-api-classes'
$depsCpFile = Join-Path $Root 'tools\codegen\deps-cp.txt'
$cpParts = @()
if (Test-Path $genClasses) { $cpParts += $genClasses }
if (Test-Path $depsCpFile) { $cpParts += (Get-Content -Raw $depsCpFile).Trim('"') }
$rtCp = ($cpParts | Where-Object { $_ }) -join ';'
if ($rtCp) { Write-Host ("[java-build] rt-cp: gen+{0} deps" -f $(if (Test-Path $depsCpFile) { '53' } else { '0' })) }

# ---- 编译 java/rt ----
Write-Host ("[java-build] javac={0}" -f $javac)
Write-Host ("[java-build] rt   : {0} file(s)" -f $rtFiles.Count)
# Windows 命令行上限 32767 字符：源文件数增长后会超限（391 文件 × 均 86 字符 ≈ 33.6k）。
# 修法：把文件列表写成 @argfile（javac 自己读文件，不受 shell 命令行长度限制）。
if ($rtCp) {
    & $javac --release 21 -encoding UTF-8 -cp $rtCp -d $rtStage "@$rtArgFile"
} else {
    & $javac --release 21 -encoding UTF-8 -d $rtStage "@$rtArgFile"
}
if ($LASTEXITCODE -ne 0) {
    throw "javac 编译 java/rt 失败（exit $LASTEXITCODE）"
}

# ---- 编译 java/demo（依赖 java/rt）----
Write-Host ("[java-build] demo : {0} file(s)" -f $demoFiles.Count)
$demoCp = if ($rtCp) { "$rtStage;$rtCp" } else { "$rtStage" }
& $javac --release 21 -encoding UTF-8 -cp $demoCp -d $demoStage "@$demoArgFile"
if ($LASTEXITCODE -ne 0) {
    throw "javac 编译 java/demo 失败（exit $LASTEXITCODE）"
}

# ---- 把生成物类并入 rt 输出（不覆盖手写类）----
# 运行时宿主默认 classpath 是 java/rt/build/classes;java/demo/build/classes，
# 因此把生成物（Material/World/Player 等）拷贝进来，保证插件与宿主能解析。
$copied = 0
if (Test-Path $genClasses) {
    Get-ChildItem -Path $genClasses -Recurse -Filter *.class | ForEach-Object {
        $rel = $_.FullName.Substring($genClasses.Length + 1)
        $dst = Join-Path $rtStage $rel
        if (-not (Test-Path $dst)) {
            $dir = Split-Path -Parent $dst
            if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
            Copy-Item -Force $_.FullName $dst
            $copied++
        }
    }
    Write-Host ("[java-build] gen-classes merged: {0} file(s)" -f $copied)
}

# ---- 运行时资源（java/rt/resources/vanilla-data.zip = 内置原版战利品表）----
# 宿主 classpath 是 java/rt/build/classes，资源随类目录一起换入；CommandFunctions 以
# /vanilla-data.zip 资源定位。缺失时不阻断（只是没有内置原版表）。
$rtResources = Join-Path $Root 'java\rt\resources'
if (Test-Path $rtResources) {
    # 第 132 轮：递归复制资源（含 META-INF/services 的 SLF4J provider 注册；vanilla-data.zip 仍在根）。
    Get-ChildItem -Path $rtResources -Force | ForEach-Object {
        Copy-Item -Force -Recurse $_.FullName (Join-Path $rtStage $_.Name)
    }
    Write-Host '[java-build] rt resources copied'
}

Write-Host '[java-build] ok'
# ---- 原子换入：旧的改名→新的改名→删旧（窗口仅数毫秒）----
# 换入必须是"目录替换"而不是"目录嵌套"：Move-Item 在目标已存在时会把源移进目标里。
# 用 .NET Move 并对目标存在性显式判定；失败时回滚并报错（不允许静默半成品）。
function Swap-Dir([string]$stage, [string]$final, [string]$old) {
    if (-not (Test-Path $stage)) { throw "staging 不存在: $stage" }
    if (Test-Path $old)   { Remove-Item -Recurse -Force $old -ErrorAction SilentlyContinue }
    if (Test-Path $final) {
        try { [System.IO.Directory]::Move($final, $old) }
        catch { throw "无法移走旧目录 $final : $($_.Exception.Message)" }
    }
    try { [System.IO.Directory]::Move($stage, $final) }
    catch {
        if (Test-Path $old) { [System.IO.Directory]::Move($old, $final) }   # 回滚
        throw "无法换入 $final : $($_.Exception.Message)"
    }
    if (Test-Path $old) { Remove-Item -Recurse -Force $old -ErrorAction SilentlyContinue }
}
Swap-Dir $rtStage   $rtOut   $rtOld
Swap-Dir $demoStage $demoOut $demoOld

Write-Host ("[java-build] rt   = {0}" -f $rtOut)
Write-Host ("[java-build] demo = {0}" -f $demoOut)
}
finally {
    # ---- 收尾卫生：成功 / 失败 / 异常 / 中断都必须清理【本进程 PID】的 stage 目录 ----
    # 上一版只在成功路径末尾删除，javac 失败或进程被中断都会把
    # classes.stage.<PID> 永久留在 java/rt/build、java/demo/build（实测 321 个残留）。
    # 这里只删本进程自己创建的 classes.stage.<PID> / classes.old.<PID>，绝不清其它
    # PID 的 stage 目录（并发构建各自负责自己的收尾，互不破坏）。
    # Swap-Dir 成功后 stage 已被移入正式目录，此时 Test-Path 为假，自然不会误删产物。
    # finally 内不吞原始异常：单个目录清理失败只告警并继续，异常仍按原样抛出。
    foreach ($d in @($rtStage, $rtOld, $demoStage, $demoOld)) {
        if (-not $d) { continue }
        try {
            if (Test-Path -LiteralPath $d) {
                Remove-Item -LiteralPath $d -Recurse -Force -ErrorAction SilentlyContinue
            }
        }
        catch {
            Write-Host ("[java-build] 清理停留目录失败（不改变构建结果）：{0} : {1}" -f $d, $_.Exception.Message) -ForegroundColor Yellow
        }
        if (Test-Path -LiteralPath $d) {
            Write-Host ("[java-build] 警告：残留目录未能删除（可能被其它进程占用）：{0}" -f $d) -ForegroundColor Yellow
        }
    }
    # 释放构建锁（成功与失败路径都显式释放；进程退出时句柄也会被系统自动关闭）
    Exit-BuildLock $lock
}
