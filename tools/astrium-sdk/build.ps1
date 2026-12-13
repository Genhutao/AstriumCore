#Requires -Version 5.1
# ============================================================================
#  Astrium native plugin SDK build (MSVC cl /LD)
#
#  Usage:
#    powershell -NoProfile -ExecutionPolicy Bypass -File tools\astrium-sdk\build.ps1
#    powershell ... -File tools\astrium-sdk\build.ps1 -Clean
#    powershell ... -File tools\astrium-sdk\build.ps1 -OutRoot D:\somewhere
#
#  Output layout (each sub-directory is a valid --astrium-plugins target):
#    out\good\          hello_plugin.dll, tick_plugin.dll   (positive e2e)
#    out\bench\         bench_plugin.dll                    (dispatch benchmark)
#    out\batch\         batch_plugin.dll                    (SIMD batch API sample)
#    out\bad-abi\       bad_abi.dll                         (ABI 2 mismatch)
#    out\bad-noexports\ bad_noexports.dll                   (missing exports)
#    out\bad-init\      bad_init.dll                        (init returns 7)
#    out\bad-dll\       bad_dll.dll                         (not a PE file)
#
#  Flags: /W4 /WX /O2 /TC (pure C) -- the SDK samples must compile with zero
#  warnings, otherwise the build fails.
# ============================================================================
[CmdletBinding()]
param(
    [string]$OutRoot = '',
    [switch]$Clean
)

$ErrorActionPreference = 'Stop'
$SdkRoot = $PSScriptRoot
if ([string]::IsNullOrEmpty($OutRoot)) { $OutRoot = Join-Path $SdkRoot 'out' }
$RepoRoot = Split-Path -Parent (Split-Path -Parent $SdkRoot)
$NativeInclude = Join-Path $RepoRoot 'native\include'
$Samples = Join-Path $SdkRoot 'sample'

foreach ($need in @((Join-Path $NativeInclude 'astrium\plugin.h'),
                    (Join-Path $Samples 'hello_plugin.c'))) {
    if (-not (Test-Path $need)) { throw "missing required file: $need" }
}

. (Join-Path $RepoRoot 'scripts\env-cpp.ps1') -Quiet
$clCommand = Get-Command cl.exe -ErrorAction SilentlyContinue
if (-not $clCommand) { throw "cl.exe not on PATH (env-cpp.ps1 failed to load MSVC?)" }
$cl = $clCommand.Source

if ($Clean -and (Test-Path $OutRoot)) {
    Remove-Item $OutRoot -Recurse -Force
    Write-Host "[sdk] cleaned $OutRoot"
}

function Build-Plugin {
    param([string]$Source, [string]$DllName, [string]$Group)
    $outDir = Join-Path $OutRoot $Group
    New-Item -ItemType Directory -Path $outDir -Force | Out-Null
    $src = Join-Path $Samples $Source
    $dll = Join-Path $outDir $DllName
    $objDir = "$outDir\"
    Write-Host "[sdk] cl /LD /W4 /WX $Source -> $Group\$DllName" -ForegroundColor Cyan
    & $cl /nologo /LD /W4 /WX /O2 /TC /utf-8 "/I$NativeInclude" $src "/Fo$objDir" "/Fe$dll" "/Fd$objDir"
    if ($LASTEXITCODE -ne 0) { throw "compile failed: $Source (exit $LASTEXITCODE)" }
    $size = (Get-Item $dll).Length
    Write-Host ("[sdk] OK {0}\{1} ({2} bytes)" -f $Group, $DllName, $size)
}

Build-Plugin -Source 'hello_plugin.c'    -DllName 'hello_plugin.dll'    -Group 'good'
Build-Plugin -Source 'tick_plugin.c'     -DllName 'tick_plugin.dll'     -Group 'good'
# v1.2：玩家 JOIN/LEAVE + 实体自动绑定样例（单独一组，便于 e2e 只加载它）
Build-Plugin -Source 'player_plugin.c'   -DllName 'player_plugin.dll'   -Group 'players'
Build-Plugin -Source 'bench_plugin.c'    -DllName 'bench_plugin.dll'    -Group 'bench'
Build-Plugin -Source 'batch_plugin.c'    -DllName 'batch_plugin.dll'    -Group 'batch'
Build-Plugin -Source 'bad_abi.c'         -DllName 'bad_abi.dll'         -Group 'bad-abi'
Build-Plugin -Source 'bad_noexports.c'   -DllName 'bad_noexports.dll'   -Group 'bad-noexports'
Build-Plugin -Source 'bad_init.c'        -DllName 'bad_init.dll'        -Group 'bad-init'

# --- mixed: one good plugin + every failure case (proves per-plugin isolation) ---
$mixedDir = Join-Path $OutRoot 'mixed'
New-Item -ItemType Directory -Path $mixedDir -Force | Out-Null
Copy-Item (Join-Path $OutRoot 'good\hello_plugin.dll') $mixedDir -Force
Copy-Item (Join-Path $OutRoot 'bad-abi\bad_abi.dll') $mixedDir -Force
Copy-Item (Join-Path $OutRoot 'bad-noexports\bad_noexports.dll') $mixedDir -Force
Copy-Item (Join-Path $OutRoot 'bad-init\bad_init.dll') $mixedDir -Force

# --- bad DLL: a text file with a .dll extension (LoadLibrary must fail cleanly) ---
$badDllDir = Join-Path $OutRoot 'bad-dll'
New-Item -ItemType Directory -Path $badDllDir -Force | Out-Null
[System.IO.File]::WriteAllText((Join-Path $badDllDir 'bad_dll.dll'),
                               "this is deliberately not a PE image`r`n")
Copy-Item (Join-Path $badDllDir 'bad_dll.dll') $mixedDir -Force

$all = Get-ChildItem -Path $OutRoot -Recurse -Filter *.dll
Write-Host ""
Write-Host ("[sdk] built {0} DLLs under {1}" -f $all.Count, $OutRoot) -ForegroundColor Green
$all | Sort-Object FullName | ForEach-Object {
    Write-Host ("       {0}  ({1} bytes)" -f $_.FullName.Substring($OutRoot.Length + 1), $_.Length)
}
