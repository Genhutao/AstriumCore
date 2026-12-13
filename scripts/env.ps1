# ============================================================
#  环境激活脚本（仅影响当前 PowerShell 会话，可重复加载）
#
#  用法：
#    . .\scripts\env.ps1              # JDK 21 + Gradle 8（默认，适合 1.21.x）
#    . .\scripts\env.ps1 -Java 17     # JDK 17（适合 1.20.x 目标）
#    . .\scripts\env.ps1 -Gradle 9    # 切到 Gradle 9
#
#  注意：必须用 “点 + 空格” 的方式加载（dot-sourcing），否则变量不会留在当前会话。
# ============================================================
param(
    [ValidateSet('17', '21')][string]$Java = '21',
    [ValidateSet('8', '9')][string]$Gradle = '8',
    [switch]$Quiet
)

$Root = Split-Path -Parent $PSScriptRoot

# ---- JDK ----
$jdkMap = @{
    '21' = 'F:\JDK21\jdk-21.0.3+9'
    '17' = 'F:\JDK17'
}
$javaHome = $jdkMap[$Java]
if (-not (Test-Path "$javaHome\bin\java.exe")) {
    Write-Error "找不到 JDK $Java：$javaHome"
    return
}
$env:JAVA_HOME = $javaHome

# ---- Maven ----
$env:MAVEN_HOME = Join-Path $Root '_env\apache-maven-3.10.2'

# ---- Gradle ----
$gradleDir = if ($Gradle -eq '9') { '_env\gradle-9.9.3\gradle-9.9.3' } else { '_env\gradle-8.14.3\gradle-8.14.3' }
$env:GRADLE_HOME = Join-Path $Root $gradleDir

# ---- Git（便携版）----
$env:GIT_HOME = Join-Path $Root '_env\PortableGit'

# ---- PATH：把 JDK 与本工具链放到最前面（去重，避免重复加载时不断叠加）----
$prepend = @("$env:JAVA_HOME\bin", "$env:MAVEN_HOME\bin", "$env:GRADLE_HOME\bin")
if (Test-Path "$env:GIT_HOME\cmd\git.exe") { $prepend += "$env:GIT_HOME\cmd" }
$rest = @($env:Path -split ';' | Where-Object { $_ -ne '' -and $prepend -notcontains $_ })
$env:Path = ($prepend -join ';') + ';' + ($rest -join ';')

if (-not $Quiet) {
    Write-Host "环境已就绪：" -ForegroundColor Green
    Write-Host ("  JAVA_HOME   = {0}" -f $env:JAVA_HOME)
    Write-Host ("  MAVEN_HOME  = {0}" -f $env:MAVEN_HOME)
    Write-Host ("  GRADLE_HOME = {0}" -f $env:GRADLE_HOME)
    Write-Host ("  GIT_HOME    = {0}" -f $env:GIT_HOME)

    # java -version 输出到 stderr，调用方可能设置了 Stop，这里临时放宽
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'SilentlyContinue'
    $v = (cmd /c "`"$env:JAVA_HOME\bin\java.exe`" -version 2>&1" | Select-Object -First 1)
    $ErrorActionPreference = $prevEap
    Write-Host ("  java        = {0}" -f $v)
}
