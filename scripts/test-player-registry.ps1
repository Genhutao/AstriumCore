param([Parameter(Mandatory=$true)][string]$NativeDir)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'env-cpp.ps1') -Quiet
$bin = (Resolve-Path $NativeDir).Path
$dir = Join-Path $root 'build/player-registry-test'
New-Item -ItemType Directory -Force $dir | Out-Null
$oldPath = $env:PATH
Push-Location $dir
try {
    $env:PATH = "$bin;$oldPath"
    & cl.exe /nologo /O2 /W4 /WX /MD /EHsc /utf-8 /std:c++20 /UNDEBUG /DNOMINMAX `
        "/I$root/native/src/net" "/I$root/native/src/bridge" `
        "$root/native/tests/player_registry_test.cpp" "$bin/mcchajian_bridge.lib" /Fe:player_registry_test.exe
    if ($LASTEXITCODE) { throw 'player registry test build failed' }
    & .\player_registry_test.exe
    if ($LASTEXITCODE) { throw 'player registry test failed' }
} finally {
    $env:PATH = $oldPath
    Pop-Location
}
