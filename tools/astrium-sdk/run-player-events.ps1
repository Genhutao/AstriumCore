#Requires -Version 5.1
# ============================================================================
#  Astrium v1.2 玩家事件 / 实体自动绑定 —— 可重复自测
#
#  在没有真实 Minecraft 客户端（网络层接线由 net owner 落地）的情况下，本脚本用
#  宿主内置的**标注自测**（ASTRIUM_SELFTEST_PLAYER=1）驱动一条真实链路：
#
#     astrium_host_player_join/move/leave（模拟网络线程入队）
#       -> astrium_host_player_sync / astrium_host_entity_sync（tick 边界）
#       -> ASTRIUM_EV_PLAYER_JOIN/LEAVE 派发 + 实体池写入 + 影子 Entity 自动绑定
#       -> 样例插件 player_plugin 在 TICK 里查询 ASTRIUM_CAP_ENTITY_POOL 并打印
#          "影子层读回坐标"（走 Entity.getX/getY/getZ 的同一 curated handler）
#
#  自测参数是环境变量，默认不设置时宿主零输出差异（默认 40 --fast 基线不变）。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File tools\astrium-sdk\run-player-events.ps1
#    ... -SkipSdkBuild   # 复用已构建的 DLL
#
#  判据（任一失败 exit 1）：
#   1) PLAYER_JOIN：id=1001 name=SelftestPlayer（网络层真实参数形状）
#   2) PLAYER_LEAVE：同 id/name
#   3) pos 同步：(12.50,64.00,7.25) -> (13.50,64.25,8.75)（真实 host tick 后的值）
#   4) 实体绑定：bound=1 + shadow_ok=1 + shadow_get_xyz 与 pos 逐值相等
#   5) 两次运行目标行归一化后一致（确定性）
# ============================================================================
[CmdletBinding()]
param(
    [switch]$SkipSdkBuild,
    [int]$Ticks = 8,
    [string]$HostExecutable
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$HostExe = if ($HostExecutable) { $HostExecutable } else { Join-Path $Root 'build\native\msvc-x64-debug\mcchajian_host.exe' }
$PluginsDir = Join-Path $Root 'tools\astrium-sdk\out\players'
$SdkBuild = Join-Path $Root 'tools\astrium-sdk\build.ps1'

if (-not $SkipSdkBuild) {
    Write-Host "[player-events] build SDK samples" -ForegroundColor Cyan
    & powershell -NoProfile -ExecutionPolicy Bypass -File $SdkBuild | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "SDK build failed ($LASTEXITCODE)" }
}
if (-not (Test-Path -LiteralPath $HostExe)) {
    throw "缺少宿主产物：$HostExe（先跑 scripts\build-native.ps1）"
}
if (-not (Test-Path -LiteralPath (Join-Path $PluginsDir 'player_plugin.dll'))) {
    throw "缺少样例插件：$PluginsDir\player_plugin.dll"
}

$env:ASTRIUM_SELFTEST_PLAYER = '1'
function Run-Once {
    # 宿主会往 stderr 打诊断（classpath 等）；PowerShell 5.1 在 Stop 下会把 stderr
    # 当成终止错误，所以这里局部降级为 Continue 再收集合并输出。
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & $HostExe $Ticks --fast --astrium-plugins $PluginsDir 2>&1 |
            ForEach-Object { [string]$_ }
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    if ($code -ne 0) { throw "host exit=$code" }
    return $out
}

$failures = New-Object System.Collections.Generic.List[string]
function Check([string]$name, [bool]$ok, [string]$detail) {
    if ($ok) {
        Write-Host ("[player-events] {0} PASS  {1}" -f $name, $detail) -ForegroundColor Green
    } else {
        Write-Host ("[player-events] {0} FAIL  {1}" -f $name, $detail) -ForegroundColor Red
        $failures.Add($name)
    }
}

$run1 = Run-Once
$target = $run1 | Where-Object {
    $_ -match '\[player\] (join|leave|sync) ' -or $_ -match '\[astrium-plugin\] player ev ' -or
    $_ -match 'entity_sync bound='
}
$target | ForEach-Object { Write-Host $_ }

$join = $target | Where-Object { $_ -match '\[player\] join id=1001 name=SelftestPlayer' } | Select-Object -First 1
$leave = $target | Where-Object { $_ -match '\[player\] leave id=1001 name=SelftestPlayer' } | Select-Object -First 1
$evJoin = $target | Where-Object { $_ -match 'player ev kind=join id=1001 name="SelftestPlayer" subs=1' } | Select-Object -First 1
$evLeave = $target | Where-Object { $_ -match 'player ev kind=leave id=1001 name="SelftestPlayer" subs=1' } | Select-Object -First 1
$sync1 = $target | Where-Object { $_ -match 'sync tick=2 id=1001 .*pos=\(12\.50,64\.00,7\.25\)' } | Select-Object -First 1
$sync2 = $target | Where-Object { $_ -match 'sync tick=3 id=1001 .*pos=\(13\.50,64\.25,8\.75\)' } | Select-Object -First 1
$sync3 = $target | Where-Object { $_ -match 'sync tick=4 id=1001 .*pos=\(14\.50,64\.50,9\.75\).*shadow_get_xyz=\(14\.50,64\.50,9\.75\) shadow_ok=1' } | Select-Object -First 1
$sync2Shadow = $sync2 -match 'shadow_get_xyz=\(13\.50,64\.25,8\.75\) shadow_ok=1'
$bound = $target | Where-Object { $_ -match 'entity_sync bound=[1-9][0-9]*/[0-9]+ layout_bytes=1216' } | Select-Object -First 1

Check 'join-event' ($null -ne $join -and $null -ne $evJoin) 'PLAYER_JOIN id=1001 name=SelftestPlayer'
Check 'leave-event' ($null -ne $leave -and $null -ne $evLeave) 'PLAYER_LEAVE id=1001 name=SelftestPlayer'
Check 'pool-position' ($null -ne $sync1 -and $null -ne $sync2) 'pos 12.50,64.00,7.25 -> 13.50,64.25,8.75'
Check 'tick-position-publication' ($sync2Shadow -and $null -ne $sync3) 'post-sync move appears in both views on the next tick'
Check 'entity-bound' ($null -ne $bound) 'entity_sync bound>=1/<capacity> layout_bytes=1216'

$shadow = $target | Where-Object {
    $_ -match 'sync tick=2 id=1001 .*bound=1 shadow_get_xyz=\(12\.50,64\.00,7\.25\) shadow_ok=1'
}
Check 'shadow-getxyz-real' ($null -ne $shadow) 'Entity.getX/getY/getZ 影子层读回真实坐标（非 0）'

$norm1 = ($target | ForEach-Object { $_ -replace '0x[0-9A-Fa-f]+', '0xADDR' }) -join "`n"
$run2 = Run-Once
$target2 = $run2 | Where-Object {
    $_ -match '\[player\] (join|leave|sync) ' -or $_ -match '\[astrium-plugin\] player ev ' -or
    $_ -match 'entity_sync bound='
}
$norm2 = ($target2 | ForEach-Object { $_ -replace '0x[0-9A-Fa-f]+', '0xADDR' }) -join "`n"
Check 'determinism' ($norm1 -eq $norm2 -and $norm1.Length -gt 0) '两次运行目标行一致'

Write-Host ""
if ($failures.Count -eq 0) {
    Write-Host "[player-events] RESULT: PASS (7/7)" -ForegroundColor Green
    exit 0
}
Write-Host ("[player-events] RESULT: FAIL ({0} failed: {1})" -f $failures.Count, ($failures -join ',')) -ForegroundColor Red
exit 1
