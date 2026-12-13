#Requires -Version 5.1
# ============================================================
#  Build the shadow-memory test DLL (shadowmem.cpp + test JNI helpers).
#
#  Called by run-shadow-test.sh; kept in PowerShell because MSVC needs the
#  vcvars environment that scripts/env-cpp.ps1 injects.
#
#  Usage:
#    powershell -NoProfile -ExecutionPolicy Bypass -File build-test-dll.ps1 `
#      -RepoRoot <repo> -JdkHome <jdk> -ShadowmemSrc <shadowmem.cpp> `
#      -TestSrc <shadow_test_jni.cpp> -OutDll <dll>
# ============================================================
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$RepoRoot,
    [Parameter(Mandatory = $true)][string]$JdkHome,
    [Parameter(Mandatory = $true)][string]$ShadowmemSrc,
    [Parameter(Mandatory = $true)][string]$TestSrc,
    [Parameter(Mandatory = $true)][string]$OutDll
)

$ErrorActionPreference = 'Stop'

. (Join-Path $RepoRoot 'scripts\env-cpp.ps1') -Quiet

$bridgeDir = Split-Path -Parent $ShadowmemSrc
$inc = Join-Path $JdkHome 'include'
$incWin = Join-Path $JdkHome 'include\win32'

$ShadowmemSrc = (Resolve-Path -LiteralPath $ShadowmemSrc).Path
$TestSrc = (Resolve-Path -LiteralPath $TestSrc).Path
$OutDll = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutDll)
$clArgs = @(
    '/nologo', '/LD', '/O2', '/W4', '/WX', '/EHsc', '/std:c++20', '/utf-8',
    '/D_CRT_SECURE_NO_WARNINGS', '/DNOMINMAX', '/DWIN32_LEAN_AND_MEAN',
    "/I$bridgeDir", "/I$inc", "/I$incWin",
    $ShadowmemSrc, $TestSrc,
    "/Fe:$OutDll"
)

# MSVC emits object files in its current directory by default. Keep them
# with the DLL so isolated verification does not leave files in the repo root.
Push-Location -LiteralPath (Split-Path -Parent $OutDll)
try {
    Write-Host ("[build-test-dll] cl " + ($clArgs -join ' '))
    $output = & cl.exe @clArgs 2>&1
    $output | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { throw "cl failed (exit $LASTEXITCODE)" }
}
finally { Pop-Location }
if (-not (Test-Path $OutDll)) {
    throw "test DLL not produced: $OutDll"
}
Write-Host "[build-test-dll] ok, warnings=0 -> $OutDll"
