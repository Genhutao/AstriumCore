#Requires -Version 5.1
# ============================================================
#  build-dispatch-harness.ps1 - build HostShadowDispatch.exe (dispatch e2e harness)
#
#  The harness links the import library and stages the DLL from the same bridge
#  build (Debug by default). No test copy of the dispatch code is compiled.
#
#  Usage:
#    powershell -NoProfile -ExecutionPolicy Bypass -File build-dispatch-harness.ps1 \
#      -OutDir <dir> [-BridgeDir <native build dir>]
# ============================================================
[CmdletBinding()]
param(
    [string]$OutDir = '',
    [string]$BridgeDir = ''
)

$ErrorActionPreference = 'Stop'

$Repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..\..')).Path
$GenHome = Join-Path $Repo 'tools\codegen\gen-nms'
$Source = Join-Path $PSScriptRoot 'HostShadowDispatch.cpp'

if (-not $BridgeDir) { $BridgeDir = Join-Path $Repo 'build\native\msvc-x64-debug' }
$BridgeDir = (Resolve-Path -LiteralPath $BridgeDir).Path
if (-not $OutDir) { $OutDir = Join-Path $GenHome 'build\tmp\dispatch' }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$OutDir = (Resolve-Path -LiteralPath $OutDir).Path
if ($OutDir -eq $BridgeDir) { throw 'harness output must not be the native build directory' }

$BridgeDll = Join-Path $BridgeDir 'mcchajian_bridge.dll'
$BridgeLib = Join-Path $BridgeDir 'mcchajian_bridge.lib'
if (-not (Test-Path $BridgeDll)) { throw "bridge DLL not built: $BridgeDll (run scripts/build-native.ps1)" }
if (-not (Test-Path $BridgeLib)) { throw "bridge import library not found: $BridgeLib" }

$envScript = Join-Path $Repo 'scripts\env.ps1'
if (-not $env:JAVA_HOME -and (Test-Path $envScript)) { . $envScript -Quiet }
. (Join-Path $Repo 'scripts\env-cpp.ps1') -Quiet

if (-not $env:JAVA_HOME) { throw 'JAVA_HOME is not set (scripts/env.ps1 should provide it)' }
$jdk = $env:JAVA_HOME
$jniInc = Join-Path $jdk 'include'
$jniIncWin = Join-Path $jdk 'include\win32'

$Exe = Join-Path $OutDir 'HostShadowDispatch.exe'

Push-Location $OutDir
try {
    $clArgs = @(
        '/nologo', '/EHsc', '/W4', '/O2', '/std:c++20', '/utf-8', '/MD',
        "/I$jniInc", "/I$jniIncWin",

        "/I$Repo\native\src\bridge", "/I$Repo\native\src\world", "/I$Repo\native\include",
        $Source, $BridgeLib,
        "/Fe:$Exe"
    )
    Write-Host ("[build-dispatch-harness] cl " + ($clArgs -join ' '))
    $output = & cl.exe @clArgs 2>&1
    $output | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { throw "cl failed (exit $LASTEXITCODE)" }
    $warnings = @($output | Where-Object { $_ -match 'warning\s+[A-Z]+\d+' })
    if ($warnings.Count -gt 0) { throw ("cl reported $($warnings.Count) warning(s)") }
}
finally {
    Pop-Location
}

if (-not (Test-Path $Exe)) { throw "harness executable not produced: $Exe" }
Copy-Item -Force $BridgeDll (Join-Path $OutDir 'mcchajian_bridge.dll')

Write-Host "[build-dispatch-harness] ok, warnings=0 -> $Exe"

