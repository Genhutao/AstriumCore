param([Parameter(Mandatory=$true)][string]$NativeDir, [switch]$RoofChurn, [switch]$RoofStress)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'env-cpp.ps1') -Quiet
$lib = (Resolve-Path (Join-Path $NativeDir 'mcchajian_bridge.lib')).Path
$dir = Join-Path $root 'build/mixed-plugin'
$extra = @()
if ($RoofChurn -and $RoofStress) { throw 'Choose one roof mode' }
if ($RoofChurn) {
    $dir = Join-Path $root 'build/roof-plugin'
    $extra = @('/DASTRIUM_ROOF_BENCH=1')
}
if ($RoofStress) {
    $dir = Join-Path $root 'build/roof-stress-plugin'
    $extra = @('/DASTRIUM_ROOF_STRESS_BENCH=1')
}
New-Item -ItemType Directory -Force $dir | Out-Null
Push-Location $dir
try {
    & cl.exe @extra /nologo /O2 /W4 /MD /EHsc /utf-8 /std:c++20 /LD /DNOMINMAX "/I$root/native/include" "/I$root/native/src/world" "/I$root/native/src/bridge" "/I$env:JAVA_HOME/include" "/I$env:JAVA_HOME/include/win32" "$root/native/tests/mixed_tick_plugin.cpp" $lib /Fe:mixed_tick.dll
    if ($LASTEXITCODE) { throw 'mixed tick plugin build failed' }
} finally { Pop-Location }
