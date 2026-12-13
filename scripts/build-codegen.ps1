#Requires -Version 5.1
# ============================================================
#  build-codegen.ps1 —— 编译 P1 API 生成器 tools/codegen/src/.../ApiGen.java
#
#  用法（仓库根或任意目录）：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-codegen.ps1
#    powershell ... -File scripts/build-codegen.ps1 -Clean
#
#  说明：
#    - ApiGen 依赖 JDK 自带的 jdk.internal.org.objectweb.asm，需 --add-exports。
#    - 产物：tools/codegen/out（供 gen-api.ps1 以 java -cp 运行）。
#    - 本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [switch]$Clean,
    # gen-api 已在同一进程持有全局构建锁时传 -NoLock，避免自锁
    [switch]$NoLock
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot

# ---- 全局构建锁（被 gen-api 以 -NoLock 调用时跳过，避免同进程重复加锁）----
. (Join-Path $PSScriptRoot 'build-lib.ps1')
$lock = $null
if (-not $NoLock) {
    $lock = Enter-BuildLock -Root $Root -Name 'build' -TimeoutSec 300 -Purpose 'build-codegen'
}

# ---- JDK ----
$envScript = Join-Path $PSScriptRoot 'env.ps1'
if (Test-Path $envScript) { . $envScript -Quiet }

$javacExe = 'javac'
if ($env:JAVA_HOME) {
    $candidate = Join-Path $env:JAVA_HOME 'bin\javac.exe'
    if (Test-Path $candidate) { $javacExe = $candidate }
}

# ---- 路径 ----
$src = Join-Path $Root 'tools\codegen\src\mcchajian\codegen\ApiGen.java'
$out = Join-Path $Root 'tools\codegen\out'
$exports = 'java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED'

if (-not (Test-Path $src)) { throw "找不到 ApiGen 源码：$src" }

if ($Clean -and (Test-Path $out)) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force -Path $out | Out-Null

Write-Host ("[build-codegen] javac = {0}" -f $javacExe)
Write-Host ("[build-codegen] src   = {0}" -f $src)
Write-Host ("[build-codegen] out   = {0}" -f $out)

# 原生 javac 会把提示写到 stderr，Stop 策略下可能被当成终止错误，这里临时放宽。
$prevEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try {
    & $javacExe --add-exports $exports -encoding UTF-8 -d $out $src
    $code = $LASTEXITCODE
}
finally {
    $ErrorActionPreference = $prevEap
}

if ($code -ne 0) { throw "编译 ApiGen 失败（exit $code）" }
Exit-BuildLock $lock
Write-Host '[build-codegen] ok'
