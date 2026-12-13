# ============================================================
#  插件工程脚手架 —— 批量生产用
#
#  示例：
#    .\scripts\new-plugin.ps1 -Name AutoTree -Package com.yourname.autotree
#    .\scripts\new-plugin.ps1 -Name CoinShop -Build gradle -Target folia121
#    .\scripts\new-plugin.ps1 -Name VoteReward -Version 2.0.0 -Author Steve
#
#  会在 .\plugins\<Name>\ 下生成完整可构建工程。
# ============================================================
[CmdletBinding()]
param(
    # 插件名（PascalCase，用于主类名与 plugin.yml 的 name）
    [Parameter(Mandatory = $true)][string]$Name,

    # Java 包名，缺省 com.example.<小写插件名>
    [string]$Package,

    # 构建工具：maven / gradle / both
    [ValidateSet('maven', 'gradle', 'both')][string]$Build = 'maven',

    # 默认目标平台（写入 README 说明；构建时仍可用 profile 参数切换）
    [ValidateSet('paper121', 'paper120', 'folia121', 'spigot120')][string]$Target = 'paper121',

    [string]$Version = '1.0.0',
    [string]$Author = $env:USERNAME,
    [string]$Desc = '',
    [string]$Website = '',

    # 输出根目录，缺省 <仓库>\plugins
    [string]$OutDir
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot
$TemplateDir = Join-Path $Root '_templates'
if (-not $OutDir) { $OutDir = Join-Path $Root 'plugins' }

# ---- 参数规整 ----
if ($Name -notmatch '^[A-Za-z][A-Za-z0-9_]*$') {
    throw "插件名只能用字母开头，且只含字母/数字/下划线：$Name"
}
$PluginClass = $Name
$ArtifactId = [regex]::Replace($Name, '(?<!^)(?=[A-Z])', '-').ToLower()
$Cmd = $ArtifactId
if (-not $Package) { $Package = 'com.example.' + $ArtifactId.Replace('-', '') }
$PackagePath = $Package -replace '\.', '\'
$GroupId = $Package
if (-not $Desc) { $Desc = "$Name - Minecraft plugin" }
if (-not $Website) { $Website = '' }

$tokens = @{
    '{{PLUGIN_NAME}}'    = $Name
    '{{PLUGIN_CLASS}}'   = $PluginClass
    '{{ARTIFACT_ID}}'    = $ArtifactId
    '{{GROUP_ID}}'       = $GroupId
    '{{PACKAGE}}'        = $Package
    '{{PACKAGE_PATH}}'   = $PackagePath
    '{{PLUGIN_VERSION}}' = $Version
    '{{AUTHOR}}'         = $Author
    '{{DESC}}'           = $Desc
    '{{WEBSITE}}'        = $Website
    '{{CMD}}'            = $Cmd
    '{{BUILD_TOOL}}'     = $Build
    '{{BUILD_FILE}}'     = $(if ($Build -eq 'gradle') { 'build.gradle' } else { 'pom.xml' })
    '{{TARGET}}'         = $Target
}

$Dest = Join-Path $OutDir $Name
if (Test-Path $Dest) { throw "目录已存在，请先改名或删除：$Dest" }
New-Item -ItemType Directory -Force -Path $Dest | Out-Null

# ---- 复制公共源码 ----
Copy-Item -Path (Join-Path $TemplateDir 'common\*') -Destination $Dest -Recurse -Force

# ---- 复制构建脚本 ----
if ($Build -eq 'maven' -or $Build -eq 'both') {
    Copy-Item (Join-Path $TemplateDir 'maven\pom.xml') (Join-Path $Dest 'pom.xml') -Force
}
if ($Build -eq 'gradle' -or $Build -eq 'both') {
    Copy-Item (Join-Path $TemplateDir 'gradle\build.gradle') (Join-Path $Dest 'build.gradle') -Force
    Copy-Item (Join-Path $TemplateDir 'gradle\settings.gradle') (Join-Path $Dest 'settings.gradle') -Force
}

# ---- 主类文件放到正确的包目录 ----
$srcJava = Join-Path $Dest 'src\main\java'
$templateClass = Join-Path $srcJava 'com\example\{{PLUGIN_CLASS}}.java'
if (Test-Path $templateClass) {
    $targetDir = Join-Path $srcJava $PackagePath
    New-Item -ItemType Directory -Force -Path $targetDir | Out-Null
    Move-Item $templateClass (Join-Path $targetDir ($PluginClass + '.java')) -Force
    # 只清理模板占位包目录，避免误删目标包（两者都在 com\ 下）
    $exampleDir = Join-Path $srcJava 'com\example'
    if (Test-Path $exampleDir) { Remove-Item $exampleDir -Recurse -Force }
    $comDir = Join-Path $srcJava 'com'
    if ((Test-Path $comDir) -and -not (Get-ChildItem $comDir -Force | Select-Object -First 1)) {
        Remove-Item $comDir -Recurse -Force
    }
}

# ---- 文本替换（输出 UTF-8 无 BOM，避免 javac / YAML 解析异常）----
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$textExt = @('.java', '.xml', '.yml', '.yaml', '.gradle', '.md', '.properties', '.txt')
Get-ChildItem $Dest -Recurse -File | ForEach-Object {
    if ($textExt -contains $_.Extension -or $_.Name -eq '.gitignore') {
        $content = [System.IO.File]::ReadAllText($_.FullName, [System.Text.Encoding]::UTF8)
        if ($null -eq $content) { $content = '' }
        foreach ($k in $tokens.Keys) { $content = $content.Replace($k, $tokens[$k]) }
        [System.IO.File]::WriteAllText($_.FullName, $content, $utf8NoBom)
    }
}

Write-Host ""
Write-Host "OK 已生成工程: $Dest" -ForegroundColor Green
Write-Host ("  插件名     : {0}" -f $Name)
Write-Host ("  主类       : {0}.{1}" -f $Package, $PluginClass)
Write-Host ("  命令       : /{0}" -f $Cmd)
Write-Host ("  构建工具   : {0}" -f $Build)
Write-Host ("  默认目标   : {0}" -f $Target)
Write-Host ""
Write-Host "下一步：" -ForegroundColor Cyan
if ($Build -eq 'maven' -or $Build -eq 'both') {
    Write-Host "  cd `"$Dest`"; mvn -P$Target clean package"
}
if ($Build -eq 'gradle' -or $Build -eq 'both') {
    Write-Host "  cd `"$Dest`"; gradle clean build"
}
