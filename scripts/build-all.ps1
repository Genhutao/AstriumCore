# ============================================================
#  批量构建所有插件
#
#  用法：
#    .\scripts\build-all.ps1                          # 全部按 Paper 1.21.x 构建
#    .\scripts\build-all.ps1 -Profile paper120        # 切到 1.20.x 目标
#    .\scripts\build-all.ps1 -Only AutoTree,CoinShop  # 只构建指定插件
#    .\scripts\build-all.ps1 -Clean                   # 先 clean
#
#  产物汇总到 .\dist\<插件名>-<profile>.jar
# ============================================================
[CmdletBinding()]
param(
    [ValidateSet('paper121', 'paper120', 'folia121', 'spigot120')]
    [string]$Profile = 'paper121',

    [string[]]$Only,

    [switch]$Clean,

    [string]$PluginsDir,
    [string]$DistDir
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot
if (-not $PluginsDir) { $PluginsDir = Join-Path $Root 'plugins' }
if (-not $DistDir) { $DistDir = Join-Path $Root 'dist' }

# 保证 mvn / gradle 可用（新开的终端不一定继承了已更新的 PATH）
. (Join-Path $PSScriptRoot 'env.ps1') -Java 21 -Gradle 8 -Quiet

New-Item -ItemType Directory -Force -Path $DistDir | Out-Null

$projects = Get-ChildItem $PluginsDir -Directory -ErrorAction SilentlyContinue | Where-Object {
    (Test-Path (Join-Path $_.FullName 'pom.xml')) -or (Test-Path (Join-Path $_.FullName 'build.gradle'))
}
if ($Only) { $projects = $projects | Where-Object { $Only -contains $_.Name } }

if (-not $projects) { Write-Host "没有找到可构建的工程（$PluginsDir）" -ForegroundColor Yellow; return }

$results = @()
foreach ($p in $projects) {
    $name = $p.Name
    $isMaven = Test-Path (Join-Path $p.FullName 'pom.xml')
    $toolName = if ($isMaven) { 'maven' } else { 'gradle' }
    Write-Host ""
    Write-Host ("=== [{0}] {1} ===" -f $toolName, $name) -ForegroundColor Cyan

    $sw = [Diagnostics.Stopwatch]::StartNew()
    Push-Location $p.FullName
    # 原生程序（mvn/gradle）会往 stderr 写普通提示（如 javac 的 deprecation 注记），
    # 在 Stop 策略下会被当成终止错误，这里临时放宽，只依据退出码判断成败。
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        if ($isMaven) {
            $buildArgs = @("-P$Profile", 'package', '-B')
            if ($Clean) { $buildArgs = @('clean') + $buildArgs }
            & mvn @buildArgs 2>&1 | ForEach-Object { "$_" } | Out-Host
            $code = $LASTEXITCODE
            $jarDir = Join-Path $p.FullName 'target'
        }
        else {
            $buildArgs = @('build', "-Ptarget=$Profile", '--console=plain')
            if ($Clean) { $buildArgs = @('clean') + $buildArgs }
            & gradle @buildArgs 2>&1 | ForEach-Object { "$_" } | Out-Host
            $code = $LASTEXITCODE
            $jarDir = Join-Path $p.FullName 'build\libs'
        }
    }
    finally {
        $ErrorActionPreference = $prevEap
        Pop-Location
        $sw.Stop()
    }

    $jar = $null
    if ($code -eq 0 -and (Test-Path $jarDir)) {
        $jar = Get-ChildItem $jarDir -Filter *.jar -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch '(-sources|-javadoc|-dev|-original|plain)\.jar$' } |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
    }

    if ($jar) {
        $outName = "{0}-{1}.jar" -f $name, $Profile
        Copy-Item $jar.FullName (Join-Path $DistDir $outName) -Force
        $results += [pscustomobject]@{
            Plugin  = $name
            Tool    = $toolName
            Status  = 'OK'
            Seconds = [math]::Round($sw.Elapsed.TotalSeconds, 1)
            Jar     = $outName
        }
    }
    else {
        $results += [pscustomobject]@{
            Plugin  = $name
            Tool    = $toolName
            Status  = "FAILED (exit $code)"
            Seconds = [math]::Round($sw.Elapsed.TotalSeconds, 1)
            Jar     = ''
        }
    }
}

Write-Host ""
Write-Host "===== 构建结果 =====" -ForegroundColor Green
$results | Format-Table -AutoSize

$failed = @($results | Where-Object { $_.Status -ne 'OK' })
if ($failed.Count -gt 0) {
    Write-Host ("有 {0} 个工程构建失败。" -f $failed.Count) -ForegroundColor Red
    exit 1
}
Write-Host ("全部成功，产物位于：{0}" -f $DistDir) -ForegroundColor Green
