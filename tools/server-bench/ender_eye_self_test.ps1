# Run in an x64 MSVC developer shell.
[CmdletBinding()]
param([string] $OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-eye-" + [guid]::NewGuid().ToString('N'))))

$ErrorActionPreference = 'Stop'
$compiler = (Get-Command cl.exe -CommandType Application -ErrorAction Stop).Source
$dir = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
$exe = Join-Path $dir 'ender_eye_self_test.exe'
Push-Location -LiteralPath $dir
try {
    & $compiler /nologo /std:c++20 /O2 /EHsc /W4 /WX /utf-8 "/Fe$exe" "$PSScriptRoot/ender_eye_self_test.cpp"
    if ($LASTEXITCODE -ne 0) { throw "ender eye test compilation failed with $LASTEXITCODE" }
    & $exe
    if ($LASTEXITCODE -ne 0) { throw "ender eye test failed with $LASTEXITCODE" }
} finally {
    Pop-Location
}
