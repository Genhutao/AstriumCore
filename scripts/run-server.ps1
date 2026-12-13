# ============================================================
#  本地测试服：自动下载 Paper 并加载 .\dist 下的插件
#
#  用法：
#    .\scripts\run-server.ps1                    # 默认 Paper 1.21.11 / 2G 内存
#    .\scripts\run-server.ps1 -Version 1.20.4
#    .\scripts\run-server.ps1 -Memory 4G -Fresh  # -Fresh 清空世界重来
#
#  服务器目录：<仓库>\_testserver
#  进入服务器控制台后可用 stop / plugins / reload confirm 等命令
# ============================================================
[CmdletBinding()]
param(
    [string]$Version = '1.21.11',
    # 只加载该目标构建出的插件，避免同一插件的多个变体同时进服导致「名称冲突」
    [ValidateSet('paper121', 'paper120', 'folia121', 'spigot120')][string]$Profile = 'paper121',
    [string]$Memory = '2G',
    [switch]$Fresh,
    [string]$ServerDir
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'env.ps1') -Quiet
if (-not $ServerDir) { $ServerDir = Join-Path $Root '_testserver' }
$DistDir = Join-Path $Root 'dist'

New-Item -ItemType Directory -Force -Path $ServerDir | Out-Null

$jarPath = Join-Path $ServerDir 'paper.jar'

# ---- 下载 Paper（PaperMC v3 API）----
if (-not (Test-Path $jarPath)) {
    Write-Host "正在查询 Paper $Version 的最新构建..." -ForegroundColor Cyan
    $apiUrl = "https://fill.papermc.io/v3/projects/paper/versions/$Version/builds"
    $builds = Invoke-RestMethod -Uri $apiUrl -TimeoutSec 60 -Headers @{ 'User-Agent' = 'mc-plugin-env/1.0' }
    $build = $builds | Sort-Object id -Descending | Select-Object -First 1
    if (-not $build) { throw "未找到 Paper $Version 的可用构建" }

    $dl = $build.downloads.'server:default'
    if (-not $dl) { throw "该构建没有可用的服务端 jar" }

    Write-Host ("下载 build {0} -> {1}（{2:N1} MB）" -f $build.id, $jarPath, ($dl.size / 1MB)) -ForegroundColor Cyan
    curl.exe -L --silent --show-error --retry 3 --speed-limit 10240 --speed-time 60 -o $jarPath $dl.url

    # curl 偶发失败时用 Invoke-WebRequest 兜底
    $ok = (Test-Path $jarPath) -and ((Get-Item $jarPath).Length -eq $dl.size)
    if (-not $ok) {
        Write-Host "curl 下载不完整，改用 Invoke-WebRequest 重试..." -ForegroundColor Yellow
        Remove-Item $jarPath -Force -ErrorAction SilentlyContinue
        $ProgressPreference = 'SilentlyContinue'
        Invoke-WebRequest -Uri $dl.url -OutFile $jarPath -TimeoutSec 1800 -UseBasicParsing
    }
    if (-not (Test-Path $jarPath)) { throw "Paper 下载失败，请检查网络" }

    # 校验 sha256
    $actual = (Get-FileHash $jarPath -Algorithm SHA256).Hash.ToLower()
    if ($actual -ne $dl.checksums.sha256.ToLower()) {
        Remove-Item $jarPath -Force
        throw "Paper jar 校验失败（期望 $($dl.checksums.sha256)，实际 $actual）"
    }
    Write-Host "sha256 校验通过" -ForegroundColor Green
}

# ---- 首次初始化 ----
$eula = Join-Path $ServerDir 'eula.txt'
if (-not (Test-Path $eula)) {
    @(
        '# 同意 Minecraft EULA 才能启动服务器',
        '# https://aka.ms/MinecraftEULA',
        'eula=true'
    ) | Set-Content -Path $eula -Encoding ASCII
    Write-Host "已生成 eula.txt（同意 EULA）" -ForegroundColor Yellow
}

$props = Join-Path $ServerDir 'server.properties'
if (-not (Test-Path $props)) {
    @(
        'online-mode=false',
        'max-players=10',
        'view-distance=6',
        'simulation-distance=4',
        'spawn-protection=0',
        'level-type=flat',
        'motd=local test server'
    ) | Set-Content -Path $props -Encoding ASCII
    Write-Host "已生成 server.properties（离线模式，便于本地测试）" -ForegroundColor Yellow
}

if ($Fresh) {
    foreach ($d in @('world', 'world_nether', 'world_the_end', 'logs', 'plugins')) {
        $p = Join-Path $ServerDir $d
        if (Test-Path $p) { Remove-Item $p -Recurse -Force }
    }
    Write-Host "已清空世界与插件目录" -ForegroundColor Yellow
}

# ---- 同步 dist 里属于当前目标的插件 ----
# dist 里同一插件会有 paper121/paper120/folia121/spigot120 多份，
# 全部拷进 plugins/ 会触发 Ambiguous plugin name，所以只取当前目标的版本。
$pluginsDir = Join-Path $ServerDir 'plugins'
New-Item -ItemType Directory -Force -Path $pluginsDir | Out-Null

# 清掉上一次同步留下的其它目标版本，以及 Paper 的重映射缓存
Get-ChildItem $pluginsDir -Filter *.jar -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -match '-(paper121|paper120|folia121|spigot120)\.jar$' } |
    Remove-Item -Force
$remapDir = Join-Path $pluginsDir '.paper-remapped'
if (Test-Path $remapDir) { Remove-Item $remapDir -Recurse -Force }

if (Test-Path $DistDir) {
    $jars = @(Get-ChildItem $DistDir -Filter "*-$Profile.jar")
    if ($jars.Count -eq 0) {
        Write-Host ("dist 里没有 {0} 目标的插件，先运行 .\scripts\build-all.ps1 -Profile {0}" -f $Profile) -ForegroundColor Yellow
    }
    foreach ($j in $jars) {
        $simpleName = $j.Name -replace ("-" + [regex]::Escape($Profile) + "\.jar$"), '.jar'
        Copy-Item $j.FullName (Join-Path $pluginsDir $simpleName) -Force
        Write-Host ("  + 插件 {0}  ->  {1}" -f $j.Name, $simpleName) -ForegroundColor DarkGray
    }
}

# ---- 启动 ----
Write-Host ""
Write-Host ("启动 Paper {0}，内存 {1}" -f $Version, $Memory) -ForegroundColor Green
Write-Host "首次启动会生成世界，可能需要 1-2 分钟；控制台输入 stop 关服。" -ForegroundColor DarkGray
Write-Host ""

Push-Location $ServerDir
try {
    & java "-Xms$Memory" "-Xmx$Memory" -XX:+UseG1GC -jar 'paper.jar' nogui
}
finally {
    Pop-Location
}
