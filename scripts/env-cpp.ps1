# ============================================================
#  C++ 工具链环境（MSVC Build Tools + CMake + Ninja + JDK）
#
#  用法：
#    . .\scripts\env-cpp.ps1          # 当前会话生效
#    .\scripts\check-cpp-env.ps1      # 自检
#
#  说明：Windows 下 MSVC 需要 vcvars 注入 PATH/INCLUDE/LIB，
#        本脚本从 vcvars64.bat 抽取环境变量并写回当前会话。
# ============================================================
[CmdletBinding()]
param(
    # Build Tools 根目录（含 VC\Tools\MSVC）
    [string]$VsRoot = 'F:\AI-All\OLY\.tools\vsbt',
    # 目标架构
    [ValidateSet('x64', 'x86', 'arm64')][string]$Arch = 'x64',
    [switch]$Quiet
)

$ErrorActionPreference = 'Stop'

$vcvars = Join-Path $VsRoot 'VC\Auxiliary\Build\vcvarsall.bat'
if (-not (Test-Path $vcvars)) { throw "找不到 vcvarsall：$vcvars" }

# ---- 抽取 vcvars 注入的环境 ----
$raw = cmd.exe /c "`"$vcvars`" $Arch >nul 2>&1 && set" 2>$null
$vars = @{}
foreach ($line in $raw) {
    $i = $line.IndexOf('=')
    if ($i -gt 0) { $vars[$line.Substring(0, $i)] = $line.Substring($i + 1) }
}

foreach ($k in $vars.Keys) {
    # 只接管编译器相关的关键变量，避免污染会话
    if ($k -in @('PATH', 'INCLUDE', 'LIB', 'LIBPATH', 'VCINSTALLDIR', 'VCToolsInstallDir',
                'WindowsSdkDir', 'WindowsSDKVersion', 'VCToolsVersion', 'VSCMD_ARG_TGT_ARCH',
                'Platform', 'UCRTVersion')) {
        Set-Item -Path "Env:$k" -Value $vars[$k]
    }
}

# ---- CMake / Ninja（VS 自带，强制前置） ----
# 注意：vcvars 的 PATH 里可能已含 VS CMake 目录，但排在 Python 的 cmake.exe 之后，
#       会导致 "cmake" 解析到坏的 shim（静默退出）。这里去重后无条件前置。
$cmakeBin = Join-Path $VsRoot 'Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin'
$ninjaBin = Join-Path $VsRoot 'Common7\IDE\CommonExtensions\Microsoft\CMake\Ninja'

$parts = $env:PATH -split ';' | Where-Object { $_ -and ($_ -ne $cmakeBin) -and ($_ -ne $ninjaBin) }
$env:PATH = (@($cmakeBin, $ninjaBin) + $parts) -join ';'

$env:MCCHAJIAN_CMAKE = Join-Path $cmakeBin 'cmake.exe'
$env:MCCHAJIAN_CTEST = Join-Path $cmakeBin 'ctest.exe'
$env:MCCHAJIAN_NINJA = Join-Path $ninjaBin 'ninja.exe'

# ---- JDK（供 JNI 头与 jvm.lib） ----
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'F:\JDK21\jdk-21.0.3+9' }
$env:JNI_INCLUDE = "$env:JAVA_HOME\include;$env:JAVA_HOME\include\win32"
$env:JNI_LIB     = "$env:JAVA_HOME\lib"

if (-not $Quiet) {
    Write-Host "[env-cpp] MSVC  : $env:VCToolsInstallDir" -ForegroundColor Cyan
    Write-Host "[env-cpp] SDK   : $env:WindowsSdkDir$env:WindowsSDKVersion" -ForegroundColor Cyan
    Write-Host "[env-cpp] JDK   : $env:JAVA_HOME" -ForegroundColor Cyan
    Write-Host "[env-cpp] CMake : $cmakeBin" -ForegroundColor Cyan
}