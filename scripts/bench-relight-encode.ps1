param([string]$NativeDir='native', [string]$Samples='')
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'env-cpp.ps1') -Quiet
$source=[IO.File]::ReadAllText((Resolve-Path (Join-Path $NativeDir 'src/world/light.cpp')).Path)
$start=$source.IndexOf('struct light_arrays {')
$end=$source.IndexOf('void resize_arrays(')
if ($start -lt 0 -or $end -le $start -or !$source.Contains('namespace relight {')) {throw 'Missing private encoder'}
$dir=Join-Path $root ('build/encode-bench-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $dir | Out-Null
[IO.File]::WriteAllText((Join-Path $dir 'relight_under_test.inc'),$source.Substring($start,$end-$start))
$files=@()
if ($Samples) {
    $files=@(Get-ChildItem -LiteralPath $Samples -File -Filter 'sky-*.bin' | Sort-Object Name | Select-Object -First 40 | ForEach-Object { $_.FullName })
    if ($files.Count -ne 40) {throw 'Expected 40 ordered samples'}
}
Push-Location $dir
try {
    & cl.exe /nologo /O2 /W4 /MD /EHsc /utf-8 /std:c++20 "/I$dir" "$root/native/tests/relight_encode_bench.cpp" /Fe:encode.exe
    if ($LASTEXITCODE) {throw 'Compile failed'}
    & .\encode.exe @files
    if ($LASTEXITCODE) {throw 'Benchmark failed'}
} finally { Pop-Location }
