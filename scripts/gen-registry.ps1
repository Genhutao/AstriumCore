#Requires -Version 5.1
# ============================================================
#  gen-registry.ps1 —— 一条命令生成方块注册表两产物
#
#  依据契约：docs/contracts/registry-v1.md（冻结）
#  输入：reference/mcdata/blocks.json（list，1166 项）
#  产物：
#    native/gen/block_registry.gen.cpp
#    java/rt/src/com/mcchajian/rt/BlockRegistry.java
#
#  生成器是构建期 Python 工具（tools/regigen/gen_registry.py），
#  按 name 排序输出，两次运行逐字节一致，头注释含数据源与 sha256。
#
#  用法（仓库根或任意目录）：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/gen-registry.ps1
#    powershell ... -File scripts/gen-registry.ps1 -Verify   # 额外生成两次并校验一致
#
#  可选参数：
#    -Python <exe>   指定 Python 可执行文件（默认 python）
#    -Verify         生成到临时目录再比对 SHA-256，证明确定性
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================
[CmdletBinding()]
param(
    [string]$Python = 'python',
    [switch]$Verify
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot

# ---- 全局构建锁：与 build-native / build-java-rt / gen-api 共用，避免并发写产物 ----
. (Join-Path $PSScriptRoot 'build-lib.ps1')
$lock = Enter-BuildLock -Root $Root -Name 'build' -TimeoutSec 300 -Purpose 'gen-registry'

$GenScript = Join-Path $Root 'tools\regigen\gen_registry.py'
$Blocks    = Join-Path $Root 'reference\mcdata\blocks.json'
$OutCpp    = Join-Path $Root 'native\gen\block_registry.gen.cpp'
$OutJava   = Join-Path $Root 'java\rt\src\com\mcchajian\rt\BlockRegistry.java'

foreach ($p in @($GenScript, $Blocks)) {
    if (-not (Test-Path $p)) { throw "缺少输入：$p" }
}

Write-Host '============================================================'
Write-Host '[gen-registry] 生成方块注册表（C++ 表 + Java 镜像）'
Write-Host '============================================================'
Write-Host ("[gen-registry] python = {0}" -f $Python)
Write-Host ("[gen-registry] blocks = {0}" -f $Blocks)

# ---- 生成主产物 ----
& $Python $GenScript --blocks $Blocks --out-cpp $OutCpp --out-java $OutJava
if ($LASTEXITCODE -ne 0) { throw "生成器失败（exit $LASTEXITCODE）" }

# ---- 可选：确定性校验（生成两次逐字节一致）----
if ($Verify) {
    $tmpRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('mcchajian-regigen-' + [System.Guid]::NewGuid().ToString('N'))
    $tmpCpp  = Join-Path $tmpRoot 'block_registry.gen.cpp'
    $tmpJava = Join-Path $tmpRoot 'BlockRegistry.java'
    New-Item -ItemType Directory -Force -Path $tmpRoot | Out-Null
    try {
        & $Python $GenScript --blocks $Blocks --out-cpp $tmpCpp --out-java $tmpJava
        if ($LASTEXITCODE -ne 0) { throw "第二次生成失败（exit $LASTEXITCODE）" }

        foreach ($pair in @(@($OutCpp, $tmpCpp), @($OutJava, $tmpJava))) {
            $a = (Get-FileHash -Algorithm SHA256 -Path $pair[0]).Hash
            $b = (Get-FileHash -Algorithm SHA256 -Path $pair[1]).Hash
            if ($a -ne $b) {
                throw ("确定性校验失败：{0}`n  {1}`n  {2}" -f $pair[0], $a, $b)
            }
            Write-Host ("[gen-registry] diff=0 {0} sha256={1}" -f (Split-Path -Leaf $pair[0]), $a)
        }
    }
    finally {
        if (Test-Path $tmpRoot) { Remove-Item -Recurse -Force $tmpRoot -ErrorAction SilentlyContinue }
    }
}

Write-Host ("[gen-registry] cpp  = {0}" -f $OutCpp)
Write-Host ("[gen-registry] java = {0}" -f $OutJava)
Exit-BuildLock $lock
Write-Host '[gen-registry] ok'
