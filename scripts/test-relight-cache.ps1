param([string]$NativeDir='native', [string]$Samples='')
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'env-cpp.ps1') -Quiet
$src = [IO.File]::ReadAllText((Resolve-Path (Join-Path $NativeDir 'src/world/light.cpp')).Path)
$start = $src.IndexOf('struct light_arrays {')
$end = $src.IndexOf('void resize_arrays(')
if ($start -lt 0 -or $end -le $start -or !$src.Contains('namespace relight {')) { throw 'Cannot locate private cache implementation' }
$dir = Join-Path $root ('build/relight-test-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $dir | Out-Null
[IO.File]::WriteAllText((Join-Path $dir 'relight_under_test.inc'), $src.Substring($start, $end-$start))
$files = @()
if ($Samples) {
    $files = @(Get-ChildItem -LiteralPath $Samples -Filter 'sky-*.bin' -File | Sort-Object Name | ForEach-Object { $_.FullName })
    if ($files.Count -ne 60) { throw 'Expected 60 ordered samples' }
}
Push-Location $dir
try {
    & cl.exe /nologo /O2 /W4 /MD /EHsc /utf-8 /std:c++20 "/I$dir" "$root/native/tests/relight_cache_test.cpp" /Fe:relight_test.exe
    if ($LASTEXITCODE) { throw 'Relight test compilation failed' }
    & .\relight_test.exe @files
    if ($LASTEXITCODE) { throw 'Relight test failed' }
} finally { Pop-Location }
