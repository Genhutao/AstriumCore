# Run in an x64 MSVC developer shell. Keep objects outside the native build tree.
[CmdletBinding()]
param([string] $OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-melee-" + [guid]::NewGuid().ToString('N'))))

$ErrorActionPreference = 'Stop'
$compiler = (Get-Command cl.exe -CommandType Application -ErrorAction Stop).Source
$headers = Join-Path $PSScriptRoot '../../native/include'
$bridge = Join-Path $PSScriptRoot '../../native/src/bridge'
$directory = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
foreach ($check in 'melee_self_test', 'mob_collision_self_test', 'mob_index_self_test', 'mob_views_self_test', 'item_views_self_test', 'item_stack_self_test', 'player_views_self_test', 'projectile_self_test') {
    $source = Join-Path $PSScriptRoot "$check.cpp"
    $sources = @($source)
    if ($check -in 'player_views_self_test','mob_views_self_test') {
        $sources += 'buffer', 'packet', 'varint' | ForEach-Object { Join-Path $PSScriptRoot "../../native/src/net/$_.cpp" }
    }
    if ($check -eq 'projectile_self_test') {
        $miniz = Join-Path $PSScriptRoot '../../native/third_party/miniz'
        $sources += @('/DMINIZ_NO_ZLIB_APIS', '/DMINIZ_NO_ARCHIVE_APIS', "/I$miniz")
        $sources += 'buffer', 'varint' | ForEach-Object { Join-Path $PSScriptRoot "../../native/src/net/$_.cpp" }
        $sources += Join-Path $PSScriptRoot '../../native/src/world/projectiles.cpp'
        $sources += Join-Path $miniz 'miniz.c'
    }
    $exe = Join-Path $directory "$check.exe"
    Push-Location -LiteralPath $directory
    try {
        & $compiler /nologo /std:c++20 /O2 /EHsc /W4 /utf-8 "/I$headers" "/I$bridge" "/Fe$exe" @sources
    } finally {
        Pop-Location
    }
    if ($LASTEXITCODE -ne 0) { throw "$check compilation failed with $LASTEXITCODE" }
    & $exe
    if ($LASTEXITCODE -ne 0) { throw "$check failed with $LASTEXITCODE" }
}
