#Requires -Version 5.1
# ============================================================
#  build-runtime-host.ps1 - build the embedding-host E2E harness (HostShadowRuntime.exe)
#
#  The harness links the PRODUCTION bridge DLL (build/native/msvc-x64-debug/
#  mcchajian_bridge.lib), so the C++ side it exercises is the real shadowmem.cpp
#  implementation shipped by the runtime - no test copy of the pool code.
#
#  Usage:
#    powershell -NoProfile -ExecutionPolicy Bypass -File build-runtime-host.ps1
# ============================================================
[CmdletBinding()]
param(
    [string]$OutDir = ''
)

$ErrorActionPreference = 'Stop'

$Repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..\..\..')).Path
$GenHome = Join-Path $Repo 'tools\codegen\gen-nms'
$BridgeDir = Join-Path $Repo 'build\native\msvc-x64-debug'
$Source = Join-Path $PSScriptRoot 'HostShadowRuntime.cpp'

if ([string]::IsNullOrEmpty($OutDir)) {
    $OutDir = Join-Path $GenHome 'build\tmp\shadow-runtime'
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$BridgeDll = Join-Path $BridgeDir 'mcchajian_bridge.dll'
$BridgeLib = Join-Path $BridgeDir 'mcchajian_bridge.lib'
if (-not (Test-Path $BridgeDll)) { throw "bridge DLL not built: $BridgeDll (run scripts/build-native.ps1)" }
if (-not (Test-Path $BridgeLib)) { throw "bridge import library not found: $BridgeLib" }

$envScript = Join-Path $Repo 'scripts\env.ps1'
if (Test-Path $envScript) { . $envScript -Quiet }
. (Join-Path $Repo 'scripts\env-cpp.ps1') -Quiet

if (-not $env:JAVA_HOME) { throw 'JAVA_HOME is not set (scripts/env.ps1 should provide it)' }
$jdk = $env:JAVA_HOME
$jniInc = Join-Path $jdk 'include'
$jniIncWin = Join-Path $jdk 'include\win32'

$Exe = Join-Path $OutDir 'HostShadowRuntime.exe'

Push-Location $OutDir
try {
    $clArgs = @(
        '/nologo', '/EHsc', '/W4', '/O2', '/std:c++17', '/utf-8', '/MD',
        "/I$jniInc", "/I$jniIncWin",
        "/I$Repo\native\src\bridge", "/I$Repo\native\include",
        $Source, $BridgeLib,
        "/Fe:$Exe"
    )
    Write-Host ("[build-runtime-host] cl " + ($clArgs -join ' '))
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
# The exe imports mcchajian_bridge.dll by name: keep the production DLL next to it.
Copy-Item -Force $BridgeDll (Join-Path $OutDir 'mcchajian_bridge.dll')

Write-Host "[build-runtime-host] ok, warnings=0 -> $Exe"
