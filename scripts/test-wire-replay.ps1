param([Parameter(Mandatory=$true)][string]$NativeDir)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'env-cpp.ps1') -Quiet
$bin = (Resolve-Path $NativeDir).Path
$dir = Join-Path $root 'build/wire-replay-test'
New-Item -ItemType Directory -Force $dir | Out-Null
$oldPath = $env:PATH
Push-Location $dir
try {
    $env:PATH = "$bin;$oldPath"
    & cl.exe /nologo /O2 /W4 /WX /MD /EHsc /utf-8 /std:c++20 /UNDEBUG /DNOMINMAX "/I$root/native/src/world" "/I$root/native/src/bridge" "$root/native/tests/wire_replay_test.cpp" "$bin/mcchajian_bridge.lib" /Fe:wire_replay_test.exe
    if ($LASTEXITCODE) { throw 'Wire replay test build failed' }
    & .\wire_replay_test.exe
    if ($LASTEXITCODE) { throw 'Wire replay guard failed' }
} finally {
    $env:PATH = $oldPath
    Pop-Location
}
