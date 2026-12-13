#Requires -Version 5.1
# ============================================================
#  gen-api.ps1 —— 一条命令跑通 P1 API 壳生成全流程
#
#  步骤：
#    1) 编译生成器 ApiGen.java               -> tools/codegen/out
#    2) 扫描 paper-api.jar 生成接口壳源码     -> tools/codegen/gen-api
#    3) 写出 API 索引                         -> tools/codegen/api-index.json
#    4) javac 编译全部生成源码，要求 0 error   -> tools/codegen/gen-api-classes
#
#  用法（仓库根或任意目录）：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/gen-api.ps1
#
#  可选参数：
#    -Jar <path>          输入 jar（默认 reference/api/paper-api-1.21.11-R0.1-20260511.115010-91.jar）
#    -IndexFile <path>    API 索引输出（默认 tools/codegen/api-index.json）
#    -GenDir <path>       生成源码目录（默认 tools/codegen/gen-api）
#    -ClassesDir <path>   生成源码编译产物（默认 tools/codegen/gen-api-classes）
#
#  说明：
#    - 依赖 classpath 来自 tools/codegen/deps-cp.txt（Maven 解析，Windows 分号分隔）。
#    - 生成是确定性的：同一 jar 两次生成逐文件 SHA-256 一致。
#    - 本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [string]$Jar,
    [string]$IndexFile,
    [string]$GenDir,
    [string]$ClassesDir
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot

# ---- 全局构建锁：与 build-native / build-java-rt / gen-registry 共用，避免并发写产物 ----
. (Join-Path $PSScriptRoot 'build-lib.ps1')
$lock = Enter-BuildLock -Root $Root -Name 'build' -TimeoutSec 300 -Purpose 'gen-api'

# ---- 默认路径 ----
if (-not $Jar)        { $Jar        = Join-Path $Root 'reference\api\paper-api-1.21.11-R0.1-20260511.115010-91.jar' }
if (-not $IndexFile)  { $IndexFile  = Join-Path $Root 'tools\codegen\api-index.json' }
if (-not $GenDir)     { $GenDir     = Join-Path $Root 'tools\codegen\gen-api' }
if (-not $ClassesDir) { $ClassesDir = Join-Path $Root 'tools\codegen\gen-api-classes' }

$OutDir  = Join-Path $Root 'tools\codegen\out'
$CpFile  = Join-Path $Root 'tools\codegen\deps-cp.txt'
$SrcList = Join-Path $Root 'tools\codegen\sources.txt'
$ErrFile = Join-Path $Root 'tools\codegen\javac-err.txt'
$exports = 'java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED'

# ---- JDK ----
$envScript = Join-Path $PSScriptRoot 'env.ps1'
if (Test-Path $envScript) { . $envScript -Quiet }

$javaExe = 'java'
$javacExe = 'javac'
if ($env:JAVA_HOME) {
    $jc = Join-Path $env:JAVA_HOME 'bin\javac.exe'
    $j = Join-Path $env:JAVA_HOME 'bin\java.exe'
    if (Test-Path $jc) { $javacExe = $jc }
    if (Test-Path $j)  { $javaExe  = $j }
}

# ---- 前置检查 ----
if (-not (Test-Path $Jar))     { throw "找不到输入 jar：$Jar" }
if (-not (Test-Path $CpFile))  { throw "找不到依赖 classpath 文件：$CpFile" }

$cpRaw = (Get-Content -Raw -Path $CpFile).Replace('"', '').Trim()

Write-Host '============================================================'
Write-Host '[gen-api] P1 API 壳生成'
Write-Host '============================================================'
Write-Host ("[gen-api] jar          = {0}" -f $Jar)
Write-Host ("[gen-api] gen-dir       = {0}" -f $GenDir)
Write-Host ("[gen-api] classes-dir   = {0}" -f $ClassesDir)

# ---- 1) 编译生成器 ----
& (Join-Path $PSScriptRoot 'build-codegen.ps1') -Clean -NoLock
if (-not (Test-Path (Join-Path $OutDir 'mcchajian\codegen\ApiGen.class'))) {
    throw "生成器未编译成功，缺少 $OutDir\mcchajian\codegen\ApiGen.class"
}

# ---- 2) 清理生成目录 ----
foreach ($d in @($GenDir, $ClassesDir)) {
    if (Test-Path $d) { Remove-Item -Recurse -Force $d }
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}
if (Test-Path $SrcList) { Remove-Item -Force $SrcList }

# ---- 3) 扫描 jar 生成接口壳 + 索引 ----
# 手写运行时类白名单（契约 bukkit-event-subset-v1 §6）
$skipFile = Join-Path $Root 'tools/codegen/skip-runtime.txt'
$skipArgs = @()
if (Test-Path $skipFile) { $skipArgs = @('--skip-list', $skipFile) }
$prevEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try {
    & $javaExe --add-exports $exports -cp $OutDir mcchajian.codegen.ApiGen $Jar $GenDir @skipArgs --index $IndexFile --cp $cpRaw
    $genCode = $LASTEXITCODE
}
finally {
    $ErrorActionPreference = $prevEap
}
if ($genCode -ne 0) { throw "ApiGen 运行失败（exit $genCode）" }

# ---- 4) 收集源码清单（供 javac @argfile）----
$files = @(Get-ChildItem -Path $GenDir -Recurse -Filter *.java -File | ForEach-Object { $_.FullName })
if ($files.Count -eq 0) { throw "没有生成任何 .java：$GenDir" }
# 注意：javac @argfile 不能带 BOM，否则首个路径会被污染。这里用 ASCII（路径均为 ASCII）。
Set-Content -Path $SrcList -Value $files -Encoding ASCII
Write-Host ("[gen-api] sources       = {0} file(s) -> {1}" -f $files.Count, $SrcList)

# ---- 5) 编译生成源码 ----
$cp = (Get-Content -Raw -Path $CpFile).Replace('"', '').Trim()
$prevEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try {
    $diag = @(& $javacExe '-J-Duser.language=en' '-J-Duser.country=US' -nowarn -encoding UTF-8 -cp $cp -d $ClassesDir "@$SrcList" 2>&1 | ForEach-Object { "$_" })
    $javacCode = $LASTEXITCODE
}
finally {
    $ErrorActionPreference = $prevEap
}

$diag | Set-Content -Path $ErrFile -Encoding UTF8
$diag | ForEach-Object { Write-Host $_ }
$errorCount = @($diag | Where-Object { $_ -match 'error:' }).Count

Write-Host '------------------------------------------------------------'
if ($javacCode -ne 0 -or $errorCount -gt 0) {
    throw "javac 编译生成源码失败：exit=$javacCode errors=$errorCount（详见 $ErrFile）"
}
Write-Host ("[gen-api] javac ok：0 error（{0} 个生成文件）" -f $files.Count)
Write-Host ("[gen-api] classes = {0}" -f $ClassesDir)
Exit-BuildLock $lock
Write-Host '[gen-api] done'
