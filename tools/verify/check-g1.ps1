# Offline integration checks. All child scripts and host output are fixtures.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$sourcePath = Join-Path $root 'scripts/verify-g1.ps1'
$bytes = [IO.File]::ReadAllBytes($sourcePath)
if ($bytes.Length -lt 3 -or ($bytes[0..2] -join ',') -ne '239,187,191') { throw 'G1 script must have a UTF-8 BOM' }
$tokens = $null
$errors = $null
[void][System.Management.Automation.Language.Parser]::ParseFile($sourcePath, [ref]$tokens, [ref]$errors)
if ($errors) { throw ($errors -join "`n") }
$source = [IO.File]::ReadAllText($sourcePath)
$buildStart = $source.IndexOf('if (-not $SkipBuild) {')
if ($buildStart -lt 0) { throw 'Missing G1 build stage' }
$hostStub = @'
function Get-Command {
    param([string]$Name, $CommandType, $ErrorAction)
    if ($Name -eq 'bash') { return }
    Microsoft.PowerShell.Core\Get-Command @PSBoundParameters
}
function Invoke-HostProcess {
    param($ExePath, $Arguments, $TimeoutSec)
    Write-Host '[fixture] host invoked'
    $values = @(1, 40, 39, 39, 40, 2)
    if ($env:G1_TEST_CASE -eq 'badNumeric') { $values = @(11, 400, 390, 390, 400, 20) }
    if ($env:G1_TEST_CASE -eq 'badSuffix') { $values = @('1x', '40.0', '39e1', '39-', '40suffix', '2.5') }
    $lines = @('[host] bridge abi={0}', '[host] jvm created', '[java] plugin=fixture',
               '[java] pluginTicks={1} nativeReadTicks={2} unsafeTicks={3}',
               '[host] ticks={4} commands_drained={5}', 'G1-OK')
    $stdout = ($lines -join "`n") -f $values
    if ($env:G1_TEST_CASE -eq 'extraOutput') { $stdout += ("`nextra" * 70) }
    return [pscustomobject]@{ ExitCode = 0; Elapsed = 0.1; TimedOut = $false; StdOut = $stdout; StdErr = '' }
}
'@
$temp = Join-Path ([IO.Path]::GetTempPath()) ('g1-gates-' + [guid]::NewGuid())
$previousCase = $env:G1_TEST_CASE
try {
    $scripts = New-Item -ItemType Directory -Path (Join-Path $temp 'scripts') -Force
    $build = New-Item -ItemType Directory -Path (Join-Path $temp 'build/native/msvc-x64-debug') -Force
    $entry = Join-Path $scripts.FullName 'verify-g1.ps1'
    [IO.File]::WriteAllText($entry, $source.Insert($buildStart, $hostStub + "`n"), (New-Object Text.UTF8Encoding($true)))
    Set-Content -LiteralPath (Join-Path $build.FullName 'mcchajian_host.exe') -Value 'host stub'
    Set-Content -LiteralPath (Join-Path $scripts.FullName 'build-lib.ps1') -Value 'function Wait-BuildArtifactsReady { }'
    $java = Join-Path $scripts.FullName 'build-java-rt.ps1'
    $native = Join-Path $scripts.FullName 'build-native.ps1'
    Set-Content -LiteralPath $java -Value 'Write-Output java-fixture; if ($env:G1_TEST_CASE -in "javaFail", "skipBuild") { exit 7 }; exit 0'
    Set-Content -LiteralPath $native -Value 'Write-Output native-fixture; if ($env:G1_TEST_CASE -eq "nativeFail") { exit 9 }; exit 0'
    $shell = (Get-Process -Id $PID).Path
    foreach ($case in 'reference', 'extraOutput', 'badNumeric', 'badSuffix', 'javaFail', 'nativeFail', 'skipBuild', 'missingJava', 'missingNative') {
        $env:G1_TEST_CASE = $case
        $arguments = @()
        if ($case -eq 'skipBuild') { $arguments = @('-SkipBuild', '-NoRegress') }
        if ($case -eq 'missingJava') { Remove-Item -LiteralPath $java }
        if ($case -eq 'missingNative') { Remove-Item -LiteralPath $native }
        $output = & $shell -NoProfile -ExecutionPolicy Bypass -File $entry @arguments
        $code = $LASTEXITCODE
        $result = @($output -match '^\[G1\] RESULT:') -join ' '
        $expected = if ($case -in 'reference', 'extraOutput', 'skipBuild', 'missingJava') { 0 } else { 1 }
        $hostInvoked = $output -contains '[fixture] host invoked'
        $shouldRunHost = $case -notin 'javaFail', 'nativeFail', 'missingNative'
        $expectedVerdict = if ($expected -eq 0) { 'PASS \(9/9,' } else { 'FAIL \(' }
        if ($code -ne $expected -or $result -notmatch $expectedVerdict -or $hostInvoked -ne $shouldRunHost) {
            throw "Unexpected ${case}: $code`n$($output -join "`n")"
        }
        if ($case -eq 'javaFail' -and ($result -notmatch 'exit=7' -or $output -notcontains '[G1] | java-fixture')) { throw 'Java failure lost diagnostic' }
        if ($case -eq 'nativeFail' -and ($result -notmatch 'exit=9' -or $output -notcontains '[G1] | native-fixture')) { throw 'Native failure lost diagnostic' }
        if ($case -in 'badNumeric', 'badSuffix' -and $result -notmatch 'FAIL \(3/9,') { throw 'All six numeric checks should fail' }
        Write-Output ("{0}: exit={1}; host={2}; {3}" -f $case, $code, $hostInvoked, $result)
    }
} finally {
    $env:G1_TEST_CASE = $previousCase
    if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Recurse -Force }
}
