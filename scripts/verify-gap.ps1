#Requires -Version 5.1
# ============================================================================
#  verify-gap.ps1 —— P3-06「缺口不回归」门禁（第 25 步）
#
#  作用：跑 tools/gap-audit/gap_audit.py 静态审计，与 tools/gap-audit/baseline.json
#        对比，把「缺口」的变化分层报告出来。**不改任何产品代码，不改任何源文件。**
#
#  分层策略（与文档 docs/遗留清零计划.md L-P3-06 对齐；详见 tools/gap-audit/README.md）：
#
#    FAIL（硬红线，退出码 1）
#      * 未登记的静默假值 > 0  —— 假值比 UOE 危险：插件会基于错值继续跑。
#        （已登记在 allowlist.json 的「契约默认值」不算静默：每一条都有理由。）
#      * AppCDS 归档陈旧（app.jsa 比 rt.jar 旧）—— 宿主退化为目录 classpath（启动 −18~20%）
#        或读到归档里的旧类（GetStaticMethodID 找不到新方法 → 静默失败）
#
#    WARN（不阻断，但必须看见；退出码仍为 0）
#      * 裸 UOE 增加（无「缺什么」说明的 UOE）        —— 应该补说明
#      * 未登记空实现增加 / 未登记空实现 > 0          —— 空实现必须有注释或登记
#      * 新增 TODO / FIXME / 未实现 / 后续优化 / 待完善 —— 债务标记不允许悄悄长
#      * UOE 增长未声明（没有 -AllowIncrease/-UpdateBaseline）—— 提示固化基线
#      * baseline 落后（UOE 减少了）/ allowlist 过期 / allowlist 自基线后变更
#
#    INFO（记录数字，不影响结论）
#      * UOE 抛出点增加（+N）—— 可能是「假值 → 诚实 UOE」的好增加，也可能是新功能边界；
#        这项**绝不是失败**，但必须在基线里固化并写理由。
#      * UOE 减少、债务标记消失、各分类计数……
#
#  -StrictUoe（可选，默认关）：把「UOE 增长」按任务书原始硬规则处理——
#    UOE 抛出点增加 → FAIL（除非同时 -AllowIncrease -Reason "…"）。日常 CI 用默认分层
#    （UOE 增长 INFO），需要「只减不增」冻结期时给 CI 加 -StrictUoe。
#
#  用法：
#    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-gap.ps1
#    powershell ... -File scripts\verify-gap.ps1 -AllowIncrease -Reason "P1-01：假值转诚实 UOE"
#    powershell ... -File scripts\verify-gap.ps1 -StrictUoe            # 冻结期硬规则：UOE 只许减
#    powershell ... -File scripts\verify-gap.ps1 -UpdateBaseline -Reason "P1-02 减少 UOE 后固化"
#    powershell ... -File scripts\verify-gap.ps1 -Python G:\python3.12\python.exe
#
#  何时更新基线（baseline.json）：
#    · UOE 增加且确属「假值 → 诚实 UOE」或「新功能边界明确」→ 用 -UpdateBaseline -Reason "…" 固化；
#      -Reason 会写进 baseline.json 的 history（可审计）。
#    · UOE 减少后 → 建议同批固化，否则基线数字会落后（门禁给 WARN 提醒）。
#    · 静默假值/空实现：先修代码或先登记 allowlist，**不能**靠更新基线绕过。
#
#  退出码：0 = PASS（允许有 WARN）；1 = FAIL（硬红线/审计失败/基线缺失）；2 = 参数或环境错误。
#
#  注意：本文件必须 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析，缺 BOM 中文注释会语法错误）。
# ============================================================================
[CmdletBinding()]
param(
    # Python 可执行文件（默认 python；找不到时自动回退 py -3 / python3）
    [string]$Python = 'python',
    # 基线路径（默认 tools\gap-audit\baseline.json）
    [string]$BaselinePath = '',
    # 允许清单路径（默认 tools\gap-audit\allowlist.json）
    [string]$AllowlistPath = '',
    # 报告输出目录（默认 build\gap-audit）
    [string]$OutDir = '',
    # 声明「本轮 UOE 增长已知」：只抑制「增长未声明」的 WARN；-StrictUoe 下必须给 -Reason 才放行
    [switch]$AllowIncrease,
    # UOE 硬规则模式（任务书原始口径）：UOE 抛出点增加 → FAIL（除非 -AllowIncrease -Reason）
    [switch]$StrictUoe,
    # 说明（-AllowIncrease / -UpdateBaseline 时必填，写入 baseline.history）
    [string]$Reason = '',
    # 用当前扫描结果重建基线（会先拒绝「未登记静默假值」）
    [switch]$UpdateBaseline,
    # 少打印审计工具的原始摘要
    [switch]$Quiet
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch {}

$Root = Split-Path -Parent $PSScriptRoot
$AuditScript = Join-Path $Root 'tools\gap-audit\gap_audit.py'
if (-not $BaselinePath) { $BaselinePath = Join-Path $Root 'tools\gap-audit\baseline.json' }
if (-not $AllowlistPath) { $AllowlistPath = Join-Path $Root 'tools\gap-audit\allowlist.json' }
if (-not $OutDir) { $OutDir = Join-Path $Root 'build\gap-audit' }
$ReportJson = Join-Path $OutDir 'gap-report.json'
$ReportMd = Join-Path $OutDir 'gap-report.md'
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$script:Lines = New-Object System.Collections.Generic.List[string]
$script:FailCount = 0
$script:WarnCount = 0
$script:InfoCount = 0

function Write-Gap {
    param([string]$Msg, [string]$Color = 'Gray')
    $script:Lines.Add($Msg)
    Write-Host $Msg -ForegroundColor $Color
}
function Write-Section {
    param([string]$Title)
    Write-Gap ''
    Write-Gap ('[gap] ---- ' + $Title + ' ----') 'Cyan'
}
function Write-Pass {
    param([string]$Msg)
    Write-Gap ('[gap] PASS  ' + $Msg) 'Green'
}
function Write-Warn {
    param([string]$Msg)
    $script:WarnCount++
    Write-Gap ('[gap] WARN  ' + $Msg) 'Yellow'
}
function Write-Info {
    param([string]$Msg)
    $script:InfoCount++
    Write-Gap ('[gap] INFO  ' + $Msg) 'DarkCyan'
}
function Write-FailLine {
    param([string]$Msg)
    $script:FailCount++
    Write-Gap ('[gap] FAIL  ' + $Msg) 'Red'
}
function Format-Num {
    param($v)
    if ($null -eq $v) { return '0' }
    try { return ([long]$v).ToString('N0', [System.Globalization.CultureInfo]::InvariantCulture) } catch { return [string]$v }
}
function Get-Metric {
    param($Obj, [string]$Name, [long]$Default = 0)
    if ($null -eq $Obj) { return $Default }
    $p = $Obj.PSObject.Properties[$Name]
    if ($null -eq $p -or $null -eq $p.Value) { return $Default }
    try { return [long]$p.Value } catch { return $Default }
}
function Read-JsonFile {
    param([string]$Path)
    if (-not (Test-Path $Path)) { return $null }
    try {
        $raw = [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
        return ($raw | ConvertFrom-Json)
    } catch {
        return $null
    }
}
function Resolve-PythonExe {
    param([string]$Want)
    $tries = New-Object System.Collections.Generic.List[object]
    if (-not [string]::IsNullOrWhiteSpace($Want)) { $tries.Add(@($Want)) }
    $tries.Add(@('python'))
    $tries.Add(@('py', '-3'))
    $tries.Add(@('python3'))
    foreach ($t in $tries) {
        $arr = @($t)
        $exe = [string]$arr[0]
        $pre = @()
        if ($arr.Count -gt 1) { $pre = @($arr[1..($arr.Count - 1)]) }
        $cmd = Get-Command $exe -ErrorAction SilentlyContinue
        if (-not $cmd) { continue }
        try {
            $out = & $cmd.Source @($pre + @('-c', 'import sys;print(sys.version_info[0])')) 2>$null
            if ($LASTEXITCODE -eq 0 -and ("$out").Trim() -eq '3') {
                return [pscustomobject]@{ File = $cmd.Source; Prefix = $pre }
            }
        } catch { }
    }
    return $null
}
function Invoke-Audit {
    param([string[]]$AuditArgs)
    $all = @()
    if ($script:Py.Prefix.Count -gt 0) { $all += $script:Py.Prefix }
    $all += @($AuditScript)
    $all += $AuditArgs
    $lines = New-Object System.Collections.Generic.List[string]
    $oldEap = $ErrorActionPreference
    # 原生命令写 stderr 时，PS 5.1 在 ErrorActionPreference=Stop 下会把它当终止错误；
    # 审计工具会往 stderr 打 WARN，这里显式降级并统一按文本收集。
    $ErrorActionPreference = 'Continue'
    try {
        & $script:Py.File @all 2>&1 | ForEach-Object { $lines.Add([string]$_) }
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $oldEap
    }
    return [pscustomobject]@{ ExitCode = $code; Output = ($lines -join "`n") }
}
function Get-ByFileProp {
    param($Obj, [string]$Name)
    if ($null -eq $Obj) { return $null }
    $p = $Obj.PSObject.Properties[$Name]
    if ($null -eq $p) { return $null }
    return $p.Value
}

# ================================================================ 0) 环境
Write-Gap '============================================================' 'Cyan'
Write-Gap ' P3-06 缺口不回归门禁（verify-gap.ps1）' 'Cyan'
Write-Gap '============================================================' 'Cyan'
Write-Gap ('[gap] root      = ' + $Root)
Write-Gap ('[gap] audit     = ' + $AuditScript)
Write-Gap ('[gap] baseline  = ' + $BaselinePath)
Write-Gap ('[gap] allowlist = ' + $AllowlistPath)

if (-not (Test-Path $AuditScript)) {
    Write-FailLine ('缺审计工具：' + $AuditScript)
    Write-Gap 'GAP RESULT: FAIL (环境不完整)' 'Red'
    exit 1
}
$script:Py = Resolve-PythonExe -Want $Python
if (-not $script:Py) {
    Write-FailLine '找不到 Python 3（审计工具是 Python 脚本；请把 python 加进 PATH 或用 -Python 指定）。'
    Write-Gap 'GAP RESULT: FAIL (缺 Python)' 'Red'
    exit 2
}
Write-Gap ('[gap] python    = ' + $script:Py.File)
Write-Gap ('[gap] 分层      = FAIL:未登记静默假值 | WARN:裸UOE/空实现/新债务标记 | INFO:UOE 增长（含假值→诚实UOE）')

# ================================================================ 1) 可选：更新基线
if ($UpdateBaseline) {
    if ([string]::IsNullOrWhiteSpace($Reason)) {
        Write-FailLine '-UpdateBaseline 必须同时给 -Reason "为什么固化这批数字"（会写进 baseline.history）。'
        Write-Gap 'GAP RESULT: FAIL (参数错误)' 'Red'
        exit 2
    }
    Write-Section '更新基线（-UpdateBaseline）'
    Write-Gap ('[gap] reason    = ' + $Reason)
    $baseOut = Invoke-Audit -AuditArgs @('baseline', '--baseline', $BaselinePath, '--allowlist', $AllowlistPath, '--reason', $Reason)
    foreach ($l in ($baseOut.Output -split "`n")) { if ($l -ne '') { Write-Gap ('[gap]   ' + $l) } }
    if ($baseOut.ExitCode -ne 0) {
        Write-FailLine ('基线更新失败（audit baseline exit=' + $baseOut.ExitCode + '）；见上方原因。')
        Write-Gap 'GAP RESULT: FAIL (基线未更新)' 'Red'
        exit 1
    }
    Write-Pass '基线已按当前快照重建（history 已追加本轮理由）。'
}

# ================================================================ 2) 跑审计（scan）
Write-Section '扫描（gap_audit.py scan）'
$scanArgs = @('scan', '--out-dir', $OutDir, '--allowlist', $AllowlistPath)
if ($Quiet) { $scanArgs += '--quiet' }
$scan = Invoke-Audit -AuditArgs $scanArgs
if (-not $Quiet) {
    foreach ($l in ($scan.Output -split "`n")) { if ($l -ne '') { Write-Gap ('[gap]   ' + $l) 'DarkGray' } }
}
if ($scan.ExitCode -ne 0) {
    Write-FailLine ('审计失败（scan exit=' + $scan.ExitCode + '），无法判定缺口。')
    Write-Gap 'GAP RESULT: FAIL (审计失败)' 'Red'
    exit 1
}
$report = Read-JsonFile -Path $ReportJson
if ($null -eq $report) {
    Write-FailLine ('审计报告无法解析：' + $ReportJson)
    Write-Gap 'GAP RESULT: FAIL (报告损坏)' 'Red'
    exit 1
}
$baseline = Read-JsonFile -Path $BaselinePath
if ($null -eq $baseline) {
    Write-FailLine ('缺基线：' + $BaselinePath)
    Write-Gap '[gap] 修复：先确认当前状态可接受，再运行' 'Yellow'
    Write-Gap '       powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-gap.ps1 -UpdateBaseline -Reason "初始化基线：说明历史数字来源"' 'Yellow'
    Write-Gap 'GAP RESULT: FAIL (缺基线)' 'Red'
    exit 1
}
if ((Get-Metric -Obj $baseline -Name 'schema') -ne 1) {
    Write-Warn ('基线 schema 不是 1（当前 ' + (Get-Metric -Obj $baseline -Name 'schema') + '）；请用 -UpdateBaseline 重建。')
}

$rm = $report.metrics
$bm = $baseline.metrics

# ================================================================ 3) 硬红线：未登记静默假值
Write-Section '硬红线：静默假值（未登记必须为 0）'
$fakeUnallowed = Get-Metric -Obj $rm -Name 'silent_fake_returns_unallowed'
$fakeViolations = @($report.silent_fake_returns.violations)
if ($fakeUnallowed -gt 0) {
    Write-FailLine ('未登记静默假值 = ' + (Format-Num $fakeUnallowed) + '（硬红线；假值会让插件基于错值继续跑）')
    foreach ($v in $fakeViolations) {
        Write-Gap ('[gap]   违规 ' + $v.file + ':' + $v.line + '  ' + $v.method + '() -> ' + $v.value) 'Red'
    }
    Write-Gap '[gap] 修复：改成真实实现；无数据源就改成诚实 UOE（写明缺什么）；确属契约默认值才登记 allowlist。' 'Yellow'
} else {
    $fakeAllowCount = Get-Metric -Obj $rm -Name 'silent_fake_returns_allowed'
    $fakeDocCount = Get-Metric -Obj $rm -Name 'silent_fake_returns_documented'
    Write-Pass ('未登记静默假值 = 0（已登记契约默认值 ' + (Format-Num $fakeAllowCount) + ' 处、有注释/文档 ' + (Format-Num $fakeDocCount) + ' 处）')
}
if ($fakeViolations.Count -gt 0 -and $fakeUnallowed -eq 0) {
    # 理论上不会发生；防御性提示
    Write-Warn ('存在 ' + $fakeViolations.Count + ' 条静默假值明细但未登记计数为 0，报告可能不一致。')
}

# ================================================================ 4) UOE 对比（增长 = INFO，不是失败）
Write-Section 'UOE 对比（增长只 INFO；裸 UOE 增 WARN）'
$curSites = Get-Metric -Obj $rm -Name 'uoe_sites'
$baseSites = Get-Metric -Obj $bm -Name 'uoe_sites'
$curRaw = Get-Metric -Obj $rm -Name 'uoe_occurrences_raw'
$baseRaw = Get-Metric -Obj $bm -Name 'uoe_occurrences_raw'
$curCode = Get-Metric -Obj $rm -Name 'uoe_occurrences_code'
$baseCode = Get-Metric -Obj $bm -Name 'uoe_occurrences_code'
$deltaSites = $curSites - $baseSites
$deltaRaw = $curRaw - $baseRaw
$deltaCode = $curCode - $baseCode
Write-Gap ('[gap] UOE 原始（含注释）: ' + (Format-Num $curRaw) + '（基线 ' + (Format-Num $baseRaw) + '，Δ' + $deltaRaw.ToString('+0;-0;0') + '）')
Write-Gap ('[gap] UOE 代码（不含注释）: ' + (Format-Num $curCode) + '（基线 ' + (Format-Num $baseCode) + '，Δ' + $deltaCode.ToString('+0;-0;0') + '）')
Write-Gap ('[gap] UOE 抛出点            : ' + (Format-Num $curSites) + '（基线 ' + (Format-Num $baseSites) + '，Δ' + $deltaSites.ToString('+0;-0;0') + '）')
$curStrong = Get-Metric -Obj $rm -Name 'uoe_sites_honest_strong'
$curContext = Get-Metric -Obj $rm -Name 'uoe_sites_honest_context'
$curBare = Get-Metric -Obj $rm -Name 'uoe_sites_bare'
$baseBare = Get-Metric -Obj $bm -Name 'uoe_sites_bare'
$curHonest = Get-Metric -Obj $rm -Name 'uoe_sites_honest'
Write-Gap ('[gap]   诚实 UOE = ' + (Format-Num $curHonest) + '（strong「缺什么」' + (Format-Num $curStrong) + ' + context 有说明 ' + (Format-Num $curContext) + '）')
Write-Gap ('[gap]   裸 UOE   = ' + (Format-Num $curBare) + '（基线 ' + (Format-Num $baseBare) + '）')

if ($deltaSites -gt 0) {
    if ($StrictUoe) {
        if ($AllowIncrease -and -not [string]::IsNullOrWhiteSpace($Reason)) {
            Write-Info ('UOE 抛出点增加 +' + $deltaSites + '（-StrictUoe 下已由 -AllowIncrease 声明放行）：' + $Reason)
        } else {
            Write-FailLine ('UOE 抛出点增加 +' + $deltaSites + '（-StrictUoe 硬规则：UOE 只许减；如需放行请加 -AllowIncrease -Reason "原因"）')
        }
    } else {
        Write-Info ('UOE 抛出点增加 +' + $deltaSites + '（非阻塞：可能是「假值→诚实 UOE」的好增加，或新功能边界）')
    }
    # 哪个文件涨了
    $curFiles = $report.uoe_by_file
    $baseFiles = $baseline.uoe_by_file
    $inc = New-Object System.Collections.Generic.List[object]
    $allNames = New-Object System.Collections.Generic.List[string]
    if ($null -ne $curFiles) { foreach ($p in $curFiles.PSObject.Properties) { $allNames.Add($p.Name) } }
    if ($null -ne $baseFiles) { foreach ($p in $baseFiles.PSObject.Properties) { if (-not $allNames.Contains($p.Name)) { $allNames.Add($p.Name) } } }
    foreach ($n in $allNames) {
        $c = Get-ByFileProp -Obj $curFiles -Name $n
        $b = Get-ByFileProp -Obj $baseFiles -Name $n
        $cs = if ($null -ne $c) { [long]$c.sites } else { 0 }
        $bs = if ($null -ne $b) { [long]$b.sites } else { 0 }
        $cr = if ($null -ne $c) { [long]$c.raw } else { 0 }
        $br = if ($null -ne $b) { [long]$b.raw } else { 0 }
        if (($cs - $bs) -ne 0 -or ($cr - $br) -ne 0) {
            $inc.Add([pscustomobject]@{ File = $n; Sites = ($cs - $bs); Raw = ($cr - $br) })
        }
    }
    $shown = 0
    foreach ($row in @($inc | Sort-Object -Property Sites -Descending)) {
        if ($shown -ge 15) { Write-Gap ('[gap]   …… 其余 ' + ($inc.Count - $shown) + ' 个文件省略（完整见 gap-report.md / uoe_by_file）') 'DarkYellow'; break }
        Write-Gap ('[gap]   ' + $row.File + '  sites ' + $row.Sites.ToString('+0;-0;0') + ' / raw ' + $row.Raw.ToString('+0;-0;0')) 'DarkYellow'
        $shown++
    }
    if ($AllowIncrease) {
        if ([string]::IsNullOrWhiteSpace($Reason)) {
            Write-Warn '-AllowIncrease 必须同时给 -Reason；本次不视为已声明。'
        } elseif (-not $StrictUoe) {
            Write-Info ('UOE 增长已声明（-AllowIncrease）：' + $Reason)
        }
    } elseif (-not $StrictUoe) {
        Write-Warn 'UOE 增长未声明。确属「假值转诚实 UOE / 新功能边界」请固化基线：-UpdateBaseline -Reason "原因"（或临时用 -AllowIncrease -Reason "原因"）。'
    }
    Write-Gap '[gap] 处理原则：UOE 增加本身不是失败；但新增 UOE 必须带「缺什么」说明（裸 UOE 会 WARN），且必须在基线上登记理由。' 'DarkYellow'
} elseif ($deltaSites -lt 0) {
    Write-Info ('UOE 抛出点减少 ' + $deltaSites + '（缺口在缩小，很好）')
    Write-Warn '基线数字落后于当前快照。建议同批固化：-UpdateBaseline -Reason "UOE 减少后固化基线"。'
} else {
    Write-Pass ('UOE 抛出点与基线一致（' + (Format-Num $curSites) + '）')
}
if ($deltaSites -le 0 -and ($deltaRaw -gt 0 -or $deltaCode -gt 0)) {
    $dRawTxt = $deltaRaw.ToString('+0;-0;0')
    $dCodeTxt = $deltaCode.ToString('+0;-0;0')
    Write-Warn ('UOE 文本引用增加（raw Δ' + $dRawTxt + ' / code Δ' + $dCodeTxt + '），但抛出点没有增加 —— 属于注释/非抛出引用增加，不算缺口；确认后可更新基线。')
}

# 裸 UOE（无「缺什么」说明）
if ($curBare -gt $baseBare) {
    Write-Warn ('裸 UOE 增加：' + (Format-Num $baseBare) + ' → ' + (Format-Num $curBare) + '（应补「缺什么」说明）')
    $bareSites = @($report.bare_uoe_sites)
    $shown = 0
    foreach ($s in $bareSites) {
        if ($shown -ge 30) { Write-Gap ('[gap]   …… 其余 ' + ($bareSites.Count - $shown) + ' 处省略') 'DarkYellow'; break }
        Write-Gap ('[gap]   裸 UOE ' + $s.file + ':' + $s.line + '  ' + $s.kind) 'Yellow'
        $shown++
    }
} elseif ($curBare -gt 0) {
    Write-Info ('裸 UOE 仍存在 ' + (Format-Num $curBare) + ' 处（不阻塞；建议补「缺什么」说明后更新基线）')
} else {
    Write-Pass '裸 UOE = 0（全部 UOE 都带说明，「诚实 UOE」口径成立）'
}

# ================================================================ 5) 空实现（WARN 级）
Write-Section '空实现（未登记 → WARN）'
$curEmptyU = Get-Metric -Obj $rm -Name 'empty_impls_unallowed'
$baseEmptyU = Get-Metric -Obj $bm -Name 'empty_impls_unallowed'
if ($curEmptyU -gt $baseEmptyU) {
    Write-Warn ('未登记空实现增加：' + (Format-Num $baseEmptyU) + ' → ' + (Format-Num $curEmptyU) + '（空实现必须有注释或登记 allowlist）')
} elseif ($curEmptyU -gt 0) {
    Write-Warn ('未登记空实现 ' + (Format-Num $curEmptyU) + ' 处（不阻塞；必须有注释或登记 allowlist）')
} else {
    $emptyAllowCount = Get-Metric -Obj $rm -Name 'empty_impls_allowed'
    $emptyDocCount = Get-Metric -Obj $rm -Name 'empty_impls_documented'
    $ctorCount = Get-Metric -Obj $rm -Name 'constructors_excluded'
    Write-Pass ('未登记空实现 = 0（已登记已知 no-op ' + (Format-Num $emptyAllowCount) + ' 处、有注释/文档 ' + (Format-Num $emptyDocCount) + ' 处、构造器不计 ' + (Format-Num $ctorCount) + ' 处）')
}
$emptyViol = @($report.empty_impls.violations)
if ($emptyViol.Count -gt 0) {
    $shown = 0
    foreach ($v in $emptyViol) {
        if ($shown -ge 20) { Write-Gap ('[gap]   …… 其余 ' + ($emptyViol.Count - $shown) + ' 处省略') 'DarkYellow'; break }
        Write-Gap ('[gap]   空实现 ' + $v.file + ':' + $v.line + '  ' + $v.signature) 'Yellow'
        $shown++
    }
}

# ================================================================ 6) 债务标记（新增 → WARN）
Write-Section '债务标记（TODO/FIXME/未实现/后续优化/待完善；新增 → WARN）'
function Get-MarkerKeys {
    param($MarkerList)
    $map = @{}
    foreach ($m in @($MarkerList)) {
        if ($null -eq $m) { continue }
        $k = ([string]$m.file) + '|' + ([string]$m.kind) + '|' + ([string]$m.text)
        if ($map.ContainsKey($k)) { $map[$k] = $map[$k] + 1 } else { $map[$k] = 1 }
    }
    return $map
}
$curMap = Get-MarkerKeys -MarkerList $report.debt_markers
$baseMap = Get-MarkerKeys -MarkerList $baseline.debt_markers
$newMarkers = New-Object System.Collections.Generic.List[object]
$removedMarkers = 0
$curLineByKey = @{}
foreach ($m in @($report.debt_markers)) {
    if ($null -eq $m) { continue }
    $k = ([string]$m.file) + '|' + ([string]$m.kind) + '|' + ([string]$m.text)
    if (-not $curLineByKey.ContainsKey($k)) { $curLineByKey[$k] = $m }
}
foreach ($k in $curMap.Keys) {
    $c = [int]$curMap[$k]
    $b = 0
    if ($baseMap.ContainsKey($k)) { $b = [int]$baseMap[$k] }
    if ($c -gt $b) {
        $detail = $curLineByKey[$k]
        $newMarkers.Add([pscustomobject]@{ File = $detail.file; Line = $detail.line; Kind = $detail.kind; Text = $detail.text; Count = ($c - $b) })
    }
}
foreach ($k in $baseMap.Keys) {
    $b = [int]$baseMap[$k]
    $c = 0
    if ($curMap.ContainsKey($k)) { $c = [int]$curMap[$k] }
    if ($b -gt $c) { $removedMarkers += ($b - $c) }
}
$curDebtTotal = Get-Metric -Obj $rm -Name 'debt_markers_total'
$baseDebtTotal = Get-Metric -Obj $bm -Name 'debt_markers_total'
Write-Gap ('[gap] 当前债务标记 ' + (Format-Num $curDebtTotal) + ' 处（基线 ' + (Format-Num $baseDebtTotal) + '）')
$byKind = $rm.debt_markers_by_kind
if ($null -ne $byKind) {
    $parts = @()
    foreach ($p in $byKind.PSObject.Properties) { if ([long]$p.Value -gt 0) { $parts += ($p.Name + '=' + $p.Value) } }
    if ($parts.Count -gt 0) { Write-Gap ('[gap] 分类：' + ($parts -join ' / ')) }
}
if ($newMarkers.Count -gt 0) {
    Write-Warn ('新增债务标记 ' + $newMarkers.Count + ' 处（TODO/FIXME/未实现/后续优化/待完善 不允许悄悄增加；清理或说明）')
    $shown = 0
    foreach ($m in $newMarkers) {
        if ($shown -ge 30) { Write-Gap ('[gap]   …… 其余 ' + ($newMarkers.Count - $shown) + ' 处省略') 'DarkYellow'; break }
        Write-Gap ('[gap]   + ' + $m.File + ':' + $m.Line + '  [' + $m.Kind + '] ' + $m.Text) 'Yellow'
        $shown++
    }
} else {
    Write-Pass '债务标记无新增。'
}
if ($removedMarkers -gt 0) { Write-Info ('本轮移除债务标记 ' + $removedMarkers + ' 处（清债，很好）') }

# ================================================================ 7) 允许清单健康度
Write-Section '允许清单（allowlist.json）健康度'
$repSha = ''
if ($null -ne $report.allowlist) { $repSha = [string]$report.allowlist.sha256 }
$baseSha = ''
if ($null -ne $baseline.allowlist_sha256) { $baseSha = [string]$baseline.allowlist_sha256 }
if ($repSha -ne '' -and $baseSha -ne '' -and ($repSha -ne $baseSha)) {
    Write-Warn 'allowlist.json 自基线后已变更（sha256 不一致）——请人工复核新增/修改的登记项是否都有真实理由。'
} else {
    Write-Gap ('[gap] allowlist sha = ' + ($repSha.Substring(0, [Math]::Min(16, $repSha.Length))) + '（与基线一致）') 'DarkGray'
}
$stale = @($report.allowlist.stale_entries)
if ($stale.Count -gt 0) {
    Write-Warn ('allowlist 有 ' + $stale.Count + ' 条过期登记（源码已不再命中，建议清理；不阻塞）')
    $shown = 0
    foreach ($s in $stale) {
        if ($shown -ge 10) { Write-Gap ('[gap]   …… 其余 ' + ($stale.Count - $shown) + ' 条省略') 'DarkYellow'; break }
        Write-Gap ('[gap]   过期 [' + $s.kind + '] ' + $s.entry) 'Yellow'
        $shown++
    }
} else {
    Write-Gap ('[gap] allowlist 命中 ' + (Format-Num (Get-Metric -Obj $report.allowlist -Name 'matched_entries')) + ' 条，无过期项。') 'DarkGray'
}

# ================================================================ 8) AppCDS 归档新鲜度
Write-Section 'AppCDS 归档新鲜度（app.jsa 必须比 rt.jar 新；陈旧归档会让宿主退化为目录 classpath 或用归档里的旧类）'
$cdsRoot = Join-Path $Root 'build\native\cds'
$cdsChecked = 0
if (Test-Path -LiteralPath $cdsRoot) {
    foreach ($presetDir in @(Get-ChildItem -LiteralPath $cdsRoot -Directory -ErrorAction SilentlyContinue)) {
        $rtJar = Join-Path $presetDir.FullName 'rt.jar'
        if (-not (Test-Path -LiteralPath $rtJar)) { continue }
        $cdsChecked++
        $archive = Join-Path $presetDir.FullName 'app.jsa'
        if (-not (Test-Path -LiteralPath $archive)) {
            Write-Warn ('[' + $presetDir.Name + '] app.jsa 缺失（CDS 未生成：宿主回退目录 classpath，启动慢 18~20%，功能正确；先跑 scripts\build-java-rt.ps1 再 build-native）')
            continue
        }
        $rtTime = (Get-Item -LiteralPath $rtJar).LastWriteTimeUtc
        $arcTime = (Get-Item -LiteralPath $archive).LastWriteTimeUtc
        if ($arcTime -lt $rtTime) {
            Write-FailLine ('[' + $presetDir.Name + '] app.jsa 比 rt.jar 旧（归档陈旧）：宿主会回退（启动退化）或用归档里的旧类（静默失败）；重跑 scripts\build-native.ps1 -Preset ' + $presetDir.Name)
        }
        else {
            Write-Pass ('[' + $presetDir.Name + '] app.jsa ' + $arcTime.ToLocalTime().ToString('HH:mm:ss') + ' >= rt.jar ' + $rtTime.ToLocalTime().ToString('HH:mm:ss'))
        }
    }
}
if ($cdsChecked -eq 0) {
    Write-Info 'CDS 未构建（build/native/cds 下无 rt.jar）：跳过归档新鲜度校验'
}

# ================================================================ 9) 汇总
Write-Section '汇总'
$sumHonest = Get-Metric -Obj $rm -Name 'uoe_sites_honest'
$sumFakeAllow = Get-Metric -Obj $rm -Name 'silent_fake_returns_allowed'
$sumFakeDoc = Get-Metric -Obj $rm -Name 'silent_fake_returns_documented'
$sumEmptyAllow = Get-Metric -Obj $rm -Name 'empty_impls_allowed'
$sumEmptyDoc = Get-Metric -Obj $rm -Name 'empty_impls_documented'
Write-Gap ('[gap] UOE: 原始 ' + (Format-Num $curRaw) + ' / 代码 ' + (Format-Num $curCode) + ' / 抛出点 ' + (Format-Num $curSites) + '（诚实 ' + (Format-Num $sumHonest) + '：strong ' + (Format-Num $curStrong) + ' + context ' + (Format-Num $curContext) + '；裸 ' + (Format-Num $curBare) + '）')
Write-Gap ('[gap] 静默假值: 未登记 ' + (Format-Num $fakeUnallowed) + ' / 已登记 ' + (Format-Num $sumFakeAllow) + ' / 有注释 ' + (Format-Num $sumFakeDoc) + '   ← 未登记必须为 0')
Write-Gap ('[gap] 空实现  : 未登记 ' + (Format-Num $curEmptyU) + ' / 已登记 ' + (Format-Num $sumEmptyAllow) + ' / 有注释 ' + (Format-Num $sumEmptyDoc))
Write-Gap ('[gap] 债务标记: ' + (Format-Num $curDebtTotal) + ' 处（新增 ' + $newMarkers.Count + ' 处）')
Write-Gap ('[gap] 报告    : ' + $ReportMd)
Write-Gap ('[gap] FAIL ' + $script:FailCount + ' / WARN ' + $script:WarnCount + ' / INFO ' + $script:InfoCount)

$verdict = if ($script:FailCount -eq 0) { 'PASS' } else { 'FAIL' }
try {
    $all = New-Object System.Collections.Generic.List[string]
    foreach ($l in $script:Lines) { $all.Add($l) }
    $all.Add('')
    $all.Add('GAP RESULT: ' + $verdict + '  (FAIL=' + $script:FailCount + ', WARN=' + $script:WarnCount + ', INFO=' + $script:InfoCount + ')')
    [System.IO.File]::WriteAllLines((Join-Path $OutDir 'verify-gap-summary.txt'), $all.ToArray(), (New-Object System.Text.UTF8Encoding($false)))
} catch { }

Write-Gap ''
Write-Gap '============================================================' 'Cyan'
if ($verdict -eq 'PASS') {
    Write-Gap ('  GAP RESULT: PASS  (FAIL=0, WARN=' + $script:WarnCount + ', INFO=' + $script:InfoCount + ')') 'Green'
} else {
    Write-Gap ('  GAP RESULT: FAIL  (FAIL=' + $script:FailCount + ')') 'Red'
}
Write-Gap '============================================================' 'Cyan'
if ($verdict -eq 'PASS') {
    Write-Host ('GAP RESULT: PASS (FAIL=0, WARN=' + $script:WarnCount + ', INFO=' + $script:InfoCount + ')')
    exit 0
}
Write-Host ('GAP RESULT: FAIL (FAIL=' + $script:FailCount + ')')
exit 1
