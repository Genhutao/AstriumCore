# ============================================================
#  C++ 环境自检：编译器 / SDK / CMake / Ninja / JDK JNI / vcpkg
#  用法：.\scripts\check-cpp-env.ps1 [-Full]
#  兼容 PowerShell 5.1（不使用 ?: 与 ?. 语法）
# ============================================================
[CmdletBinding()]
param([switch]$Full)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot

. (Join-Path $PSScriptRoot 'env-cpp.ps1') -Quiet

$script:fail = 0
function Check($name, $ok, $detail) {
    if ($ok) { Write-Host ("[ OK ] {0,-14} {1}" -f $name, $detail) -ForegroundColor Green }
    else     { Write-Host ("[FAIL] {0,-14} {1}" -f $name, $detail) -ForegroundColor Red; $script:fail++ }
}

function Get-Exe([string]$n) {
    $c = Get-Command $n -ErrorAction SilentlyContinue
    if ($c) { return $c.Source }
    return $null
}

$cl     = Get-Exe 'cl.exe'
$link   = Get-Exe 'link.exe'
$cmake  = Get-Exe 'cmake.exe'
$ninja  = Get-Exe 'ninja.exe'
$vcpkgP = 'F:\vcpkg\vcpkg.exe'

$jniH   = $null; $jvmLib = $null
if ($env:JAVA_HOME) {
    $jniH   = Join-Path $env:JAVA_HOME 'include\jni.h'
    $jvmLib = Join-Path $env:JAVA_HOME 'lib\jvm.lib'
}

$cmakeVer = 'missing'
if ($cmake) { $cmakeVer = (& $cmake --version | Select-Object -First 1) }
$ninjaVer = 'missing'
if ($ninja) { $ninjaVer = (& $ninja --version) }

Check 'MSVC cl'      ([bool]$cl)     $cl
Check 'MSVC link'    ([bool]$link)   $link
Check 'CMake'        ([bool]$cmake)  $cmakeVer
Check 'Ninja'        ([bool]$ninja)  $ninjaVer
Check 'Windows SDK'  ([bool]$env:WindowsSdkDir) ($env:WindowsSdkDir + '' + $env:WindowsSDKVersion)
Check 'JDK jni.h'    (($jniH) -and (Test-Path $jniH))   $jniH
Check 'JDK jvm.lib'  (($jvmLib) -and (Test-Path $jvmLib)) $jvmLib
Check 'vcpkg'        (Test-Path $vcpkgP) $vcpkgP

if ($fail -eq 0) {
    Write-Host "`n环境自检通过。" -ForegroundColor Green
} else {
    Write-Host "`n有 $fail 项未通过，请检查 env-cpp.ps1 的 VsRoot / JDK 路径。" -ForegroundColor Yellow
}

if ($Full -and $fail -eq 0) {
    Write-Host "`n=== 编译冒烟 ===" -ForegroundColor Cyan
    & (Join-Path $PSScriptRoot 'build-native.ps1') -Preset msvc-x64-debug -RunTests
    if ($LASTEXITCODE -ne 0) { throw "编译冒烟失败" }
}