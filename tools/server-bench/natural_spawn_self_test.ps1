# Run in an x64 MSVC developer shell with JDK 21 and release reports libraries.
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$VanillaLibs,
    [string]$OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-spawn-" + [guid]::NewGuid().ToString('N')))
)
$ErrorActionPreference = 'Stop'
$lib = (Resolve-Path -LiteralPath $VanillaLibs).Path
$dir = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
Push-Location -LiteralPath $dir
try {
    & python -B -X utf8 "$PSScriptRoot/../codegen/geometry/spawn_index.py" --check --libs $lib --oracle masks.bin
    if ($LASTEXITCODE -ne 0) { throw 'release spawn table verification failed' }
    & cl.exe /nologo /std:c++20 /O2 /EHsc /W4 /WX /utf-8 /Fespawn.exe "$PSScriptRoot/natural_spawn_self_test.cpp"
    if ($LASTEXITCODE -ne 0) { throw 'spawn check compilation failed' }
    & .\spawn.exe masks.bin
    if ($LASTEXITCODE -ne 0) { throw 'spawn or light parity failure' }
} finally {
    Pop-Location
}
