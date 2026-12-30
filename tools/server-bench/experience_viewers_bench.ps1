# Run in an x64 MSVC developer shell. The executable stays in a unique temp folder.
[CmdletBinding()]
param([string] $OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-xp-viewers-" + [guid]::NewGuid().ToString('N'))))

$ErrorActionPreference = 'Stop'
$compiler = (Get-Command cl.exe -CommandType Application -ErrorAction Stop).Source
$source = Join-Path $PSScriptRoot 'experience_viewers_bench.cpp'
$directory = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
$object = Join-Path $directory 'experience_viewers_bench.obj'
$exe = Join-Path $directory 'experience_viewers_bench.exe'
& $compiler /nologo /std:c++20 /O2 /EHsc /W4 /utf-8 "/Fo$object" "/Fe$exe" $source
if ($LASTEXITCODE -ne 0) { throw "C++ benchmark compilation failed with $LASTEXITCODE" }
& $exe
if ($LASTEXITCODE -ne 0) { throw "Viewer validation failed with $LASTEXITCODE" }
