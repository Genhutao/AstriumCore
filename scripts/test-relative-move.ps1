$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'env-cpp.ps1') -Quiet
$dir = Join-Path $root 'build/relative-move-test'
New-Item -ItemType Directory -Force $dir | Out-Null
Push-Location $dir
try {
    & cl.exe /nologo /O2 /W4 /WX /EHsc /utf-8 /std:c++20 /UNDEBUG "$root/native/tests/relative_move_batch_test.cpp" /Fe:relative_move_batch_test.exe
    if ($LASTEXITCODE) { throw 'relative move batch build failed' }
    & .\relative_move_batch_test.exe
    if ($LASTEXITCODE) { throw 'relative move validation failed' }
} finally { Pop-Location }
