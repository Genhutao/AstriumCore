# Run in an x64 MSVC developer shell with JAVA_HOME pointed at a JDK.
[CmdletBinding()]
param([string] $OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-egg-" + [guid]::NewGuid().ToString('N'))))
$ErrorActionPreference = 'Stop'
$compiler = (Get-Command cl.exe -CommandType Application -ErrorAction Stop).Source
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/../../native").Path
$jni = Join-Path $env:JAVA_HOME 'include'
$dir = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
$exe = Join-Path $dir 'dragon_egg_self_test.exe'
$sources = @(
    "$PSScriptRoot/dragon_egg_self_test.cpp"
    "$root/src/world/dragon_egg.cpp"
    "$root/src/world/gameplay_rules.cpp"
    "$root/gen/block_registry.gen.cpp"
    "$root/gen/block_replaceable.gen.cpp"
    "$root/gen/furnace_data.gen.cpp"
)
$flags = @(
    '/nologo','/std:c++20','/O2','/EHsc','/W4','/WX','/utf-8','/D_CRT_SECURE_NO_WARNINGS'
    "/I$root/include","/I$root/src/world","/I$root/src/net","/I$root/src/bridge","/I$jni","/I$jni/win32"
)
Push-Location -LiteralPath $dir
try {
    & $compiler @flags "/Fe$exe" @sources
    if ($LASTEXITCODE -ne 0) { throw "dragon egg test compilation failed with $LASTEXITCODE" }
    & $exe
    if ($LASTEXITCODE -ne 0) { throw "dragon egg test failed with $LASTEXITCODE" }
} finally {
    Pop-Location
}
