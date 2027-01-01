# Run in an x64 MSVC developer shell.
[CmdletBinding()]
param([string] $OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-survival-mechanics-" + [guid]::NewGuid().ToString('N'))))

$ErrorActionPreference = 'Stop'
$compiler = (Get-Command cl.exe -CommandType Application -ErrorAction Stop).Source
$dir = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
$exe = Join-Path $dir 'survival_mechanics_self_test.exe'
Push-Location -LiteralPath $dir
try {
    & $compiler /nologo /std:c++20 /O2 /EHsc /W4 /WX /utf-8 "/Fe$exe" "$PSScriptRoot/survival_mechanics_self_test.cpp"
    if ($LASTEXITCODE -ne 0) { throw "survival mechanics test compilation failed with $LASTEXITCODE" }
    & $exe
    if ($LASTEXITCODE -ne 0) { throw "survival mechanics test failed with $LASTEXITCODE" }
} finally {
    Pop-Location
}
