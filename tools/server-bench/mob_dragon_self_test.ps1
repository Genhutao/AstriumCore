# Run in an x64 MSVC developer shell with JAVA_HOME pointed at a JDK.
[CmdletBinding()]
param([string] $OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-dragon-" + [guid]::NewGuid().ToString('N'))))

$ErrorActionPreference = 'Stop'
$compiler = (Get-Command cl.exe -CommandType Application -ErrorAction Stop).Source
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/../../native").Path
$jni = Join-Path $env:JAVA_HOME 'include'
$miniz = Join-Path $root 'third_party/miniz'
$directory = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
$exe = Join-Path $directory 'mob_dragon_self_test.exe'
$sources = @(
    "$PSScriptRoot/mob_dragon_self_test.cpp"
    "$root/src/world/mobs.cpp"
    "$root/src/world/mob_storage.cpp"
    "$root/src/bridge/nbt.cpp"
    "$root/src/world/projectiles.cpp"
    "$root/src/net/buffer.cpp"
    "$root/src/net/varint.cpp"
    "$root/src/bridge/entitypool.cpp"
    "$root/src/bridge/combat.cpp"
    "$root/gen/mob_types.gen.cpp"
    "$root/gen/furnace_data.gen.cpp"
    "$miniz/miniz.c"
    "$miniz/miniz_tdef.c"
    "$miniz/miniz_tinfl.c"
)
$flags = @(
    '/nologo','/std:c++20','/O2','/Gy','/Gw','/EHsc','/W4','/utf-8'
    '/D_CRT_SECURE_NO_WARNINGS','/DMINIZ_NO_ZLIB_COMPATIBLE_NAMES','/DMINIZ_NO_ARCHIVE_APIS'
    "/I$root/include","/I$root/src/world","/I$root/src/bridge","/I$miniz","/I$jni","/I$jni/win32"
)
Push-Location -LiteralPath $directory
try {
    & $compiler @flags "/Fe$exe" @sources /link /INCREMENTAL:NO /OPT:REF
    if ($LASTEXITCODE -ne 0) { throw "dragon test compilation failed with $LASTEXITCODE" }
    & $exe (Join-Path $directory ([guid]::NewGuid().ToString('N')))
    if ($LASTEXITCODE -ne 0) { throw "dragon test failed with $LASTEXITCODE" }
} finally {
    Pop-Location
}
