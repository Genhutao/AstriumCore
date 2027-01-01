# Run in an x64 MSVC developer shell with JDK 21.
[CmdletBinding()]
param(
    [string] $OutDir = (Join-Path ([IO.Path]::GetTempPath()) ("astrium-climate-" + [guid]::NewGuid().ToString('N'))),
    [string] $Classes = (Join-Path $PSScriptRoot '../../java/rt/build/classes'),
    [string] $VanillaLibs = ''
)
$ErrorActionPreference = 'Stop'
$dir = (New-Item -Path $OutDir -ItemType Directory -Force).FullName
$deps = (Get-Content -Raw "$PSScriptRoot/../codegen/deps-cp.txt").Trim().Trim('"')
$classesPath = (Resolve-Path -LiteralPath $Classes).Path
$extra = @()
$cp = "$dir;$classesPath;$deps"
if ($VanillaLibs) {
    $lib = (Resolve-Path -LiteralPath $VanillaLibs).Path
    $cp = "$cp;$lib/*"
    $extra += '--original-noise'
}
Push-Location -LiteralPath $dir
try {
    & cl.exe /nologo /std:c++20 /O2 /EHsc /W4 /WX /utf-8 /Feclimate.exe "$PSScriptRoot/climate_self_test.cpp"
    if ($LASTEXITCODE -ne 0) { throw 'native compile failed' }
    & .\climate.exe climate.bin
    if ($LASTEXITCODE -ne 0) { throw 'native climate check failed' }
    & javac.exe -proc:none --release 21 -encoding UTF-8 -d $dir -cp $cp "$PSScriptRoot/ClimateParity.java"
    if ($LASTEXITCODE -ne 0) { throw 'climate parity compile failed' }
    & java.exe -ea -cp $cp com.mcchajian.rt.bukkit.ClimateParity climate.bin @extra
    if ($LASTEXITCODE -ne 0) { throw 'temperature, snowfall or quart interpolation differs' }
} finally {
    Pop-Location
}
