# Run in an x64 MSVC developer shell.
[CmdletBinding()]
param([string] $OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-eye-storage-" + [guid]::NewGuid().ToString('N'))))

$ErrorActionPreference = 'Stop'
$compiler = (Get-Command cl.exe -CommandType Application -ErrorAction Stop).Source
$miniz = (Resolve-Path -LiteralPath "$PSScriptRoot/../../native/third_party/miniz").Path
$dir = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
$exe = Join-Path $dir 'ender_eye_storage_self_test.exe'
$flags = @('/nologo','/O2','/W4','/WX','/utf-8','/D_CRT_SECURE_NO_WARNINGS',
    '/DMINIZ_NO_ZLIB_APIS','/DMINIZ_NO_ARCHIVE_APIS',"/I$miniz")
Push-Location -LiteralPath $dir
try {
    & $compiler @flags /c "$miniz/miniz.c"
    if ($LASTEXITCODE -ne 0) { throw "miniz compilation failed with $LASTEXITCODE" }
    & $compiler @flags /std:c++20 /EHsc "/Fe$exe" "$PSScriptRoot/ender_eye_storage_self_test.cpp" miniz.obj
    if ($LASTEXITCODE -ne 0) { throw "eye storage test compilation failed with $LASTEXITCODE" }
    & $exe (Join-Path $dir ([guid]::NewGuid().ToString('N')))
    if ($LASTEXITCODE -ne 0) { throw "eye storage test failed with $LASTEXITCODE" }
} finally {
    Pop-Location
}
