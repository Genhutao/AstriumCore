# ============================================================
#  环境自检：确认工具链与依赖仓库都可用
#  用法： .\scripts\check-env.ps1
# ============================================================
$ErrorActionPreference = 'Continue'
$Root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'env.ps1') -Quiet

function Line($k, $v) { Write-Host ("  {0,-30}{1}" -f $k, $v) }

function Probe($url) {
    try {
        $r = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 25
        return [int]$r.StatusCode
    }
    catch {
        if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode }
        return 0
    }
}

Write-Host "=== 工具链 ===" -ForegroundColor Cyan
$javaCmd = Get-Command java -ErrorAction SilentlyContinue
$mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue
$gradleCmd = Get-Command gradle -ErrorAction SilentlyContinue
$gitCmd = Get-Command git -ErrorAction SilentlyContinue
Line 'java'   $(if ($javaCmd) { (& java -version 2>&1 | Select-Object -First 1) } else { '缺失' })
Line 'mvn'    $(if ($mvnCmd) { (& mvn -v 2>&1 | Select-Object -First 1) } else { '缺失' })
Line 'gradle' $(if ($gradleCmd) { (& gradle -v 2>&1 | Select-String '^Gradle ') } else { '缺失' })
Line 'git'    $(if ($gitCmd) { (& git --version 2>&1) } else { '缺失' })

Write-Host ""
Write-Host "=== JDK ===" -ForegroundColor Cyan
foreach ($p in @('F:\JDK17', 'F:\JDK21\jdk-21.0.3+9')) {
    $ok = Test-Path "$p\bin\javac.exe"
    Line (Split-Path $p -Leaf) $(if ($ok) { "OK  ($p)" } else { '缺失' })
}

Write-Host ""
Write-Host "=== 依赖仓库连通性 ===" -ForegroundColor Cyan
$probes = @(
    @{ n = 'papermc';        u = 'https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/maven-metadata.xml' },
    @{ n = 'spigotmc';       u = 'https://hub.spigotmc.org/nexus/content/repositories/snapshots/org/spigotmc/spigot-api/maven-metadata.xml' },
    @{ n = 'aliyun-central'; u = 'https://maven.aliyun.com/repository/central/org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.pom' },
    @{ n = 'gradle-plugins'; u = 'https://plugins.gradle.org/m2/com/gradleup/shadow/com.gradleup.shadow.gradle.plugin/maven-metadata.xml' },
    @{ n = 'paper-download'; u = 'https://fill.papermc.io/v3/projects/paper' }
)
foreach ($x in $probes) {
    $code = Probe $x.u
    Line $x.n $(if ($code -eq 200) { 'OK' } else { "失败 (HTTP $code)" })
}

Write-Host ""
Write-Host "=== 关键依赖 ===" -ForegroundColor Cyan
$checks = @(
    @{ n = 'paper-api 1.21.11';  u = 'https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/1.21.11-R0.1-SNAPSHOT/maven-metadata.xml' },
    @{ n = 'paper-api 1.20.4';   u = 'https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/1.20.4-R0.1-SNAPSHOT/maven-metadata.xml' },
    @{ n = 'folia-api 1.21.11';  u = 'https://repo.papermc.io/repository/maven-public/dev/folia/folia-api/1.21.11-R0.1-SNAPSHOT/maven-metadata.xml' },
    @{ n = 'spigot-api 1.20.4';  u = 'https://hub.spigotmc.org/nexus/content/repositories/snapshots/org/spigotmc/spigot-api/1.20.4-R0.1-SNAPSHOT/maven-metadata.xml' }
)
foreach ($c in $checks) {
    $code = Probe $c.u
    Line $c.n $(if ($code -eq 200) { 'OK' } else { "失败 (HTTP $code)" })
}

Write-Host ""
Write-Host "=== 配置文件 ===" -ForegroundColor Cyan
Line '~/.m2/settings.xml'          $(if (Test-Path "$env:USERPROFILE\.m2\settings.xml") { 'OK' } else { '缺失' })
Line '~/.gradle/init.gradle'       $(if (Test-Path "$env:USERPROFILE\.gradle\init.gradle") { 'OK' } else { '缺失' })
Line '~/.gradle/gradle.properties' $(if (Test-Path "$env:USERPROFILE\.gradle\gradle.properties") { 'OK' } else { '缺失' })

Write-Host ""
Write-Host "=== 执行策略 ===" -ForegroundColor Cyan
Line 'CurrentUser' ((Get-ExecutionPolicy -Scope CurrentUser))
