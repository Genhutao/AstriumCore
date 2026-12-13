#Requires -Version 5.1
# ============================================================
#  build-lib.ps1 —— 构建协同库（全局构建锁 / 原子发布 / 产物就绪）
#
#  被 build-native.ps1、build-java-rt.ps1、gen-registry.ps1、gen-api.ps1、
#  build-codegen.ps1 以及 verify-*.ps1 dot-source。
#
#  解决的问题（多个 agent 并发"构建 + 门禁"时互相干扰）：
#    1) 并发构建互相踩踏（LNK1168/文件锁）→ 全部写产物的脚本共享同一把
#       全局构建锁 build/.locks/build.lock（独占文件句柄 FileShare.None）。
#       拿不到锁就等待（默认 300s），超时明确报错；进程退出句柄自动释放，
#       不会留下"死锁文件"。
#    2) 链接期间 mcchajian_bridge.dll 短暂缺失/被写 → 构建先写 staging 目录，
#       完成后用 File.Replace 做"目录项级原子发布"到最终目录：门禁/宿主全程
#       只能看到完整文件，链接窗口不再出现 0xC0000135。
#    Windows 允许对正在运行的 exe / 已映射的 dll 做目录项级替换（运行中的
#    进程继续使用旧映像），所以发布【不需要结束进程，也不需要等待】。
#    3) build 不再杀正在跑门禁的宿主进程：默认绝不结束 mcchajian_host；
#       仅当用户显式 -Force 时才在发布受阻时结束（用于清理卡死的宿主）。
#    4) 门禁没有"等构建完成"机制 → 门禁启动前检查宿主/DLL 是否可读，
#       若构建正在进行则等待（不改变门禁任何断言，仅避免把构建窗口误判为 FAIL）。
#
#  说明：本文件必须为 UTF-8 带 BOM（PowerShell 5.1 按 GBK 解析否则中文注释报语法错）。
# ============================================================

# ---------------------------------------------------------------- 全局构建锁

# 锁文件所在目录：<repo>/build/.locks
function Get-BuildLockDir {
    param([string]$Root)
    $dir = Join-Path (Join-Path $Root 'build') '.locks'
    if (-not (Test-Path -LiteralPath $dir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    return $dir
}

function Get-BuildLockPath {
    param([string]$Root, [string]$Name = 'build')
    return (Join-Path (Get-BuildLockDir -Root $Root) ($Name + '.lock'))
}

# 独占获取全局构建锁；拿不到则等待（带超时）。
# 返回锁对象（含 Stream 句柄），必须传给 Exit-BuildLock 释放。
function Enter-BuildLock {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$Root,
        [string]$Name = 'build',
        [ValidateRange(1, 3600)][int]$TimeoutSec = 300,
        [string]$Purpose = ''
    )

    $path = Get-BuildLockPath -Root $Root -Name $Name
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $notified = $false

    while ($true) {
        $fs = $null
        try {
            # FileShare.None = 独占。同一时刻只有一个进程能持有；
            # 持锁进程退出（含被强杀）时 Windows 自动关闭句柄，锁随之释放。
            $fs = [System.IO.File]::Open(
                $path,
                [System.IO.FileMode]::OpenOrCreate,
                [System.IO.FileAccess]::ReadWrite,
                [System.IO.FileShare]::None)
        }
        catch {
            $fs = $null
        }

        if ($null -ne $fs) {
            # 写入持锁者信息，便于人工排查（不影响锁语义）
            try {
                $txt = ("pid={0}`nname={1}`npurpose={2}`nacquired={3}`n" -f `
                        $PID, $Name, $Purpose, (Get-Date).ToString('o'))
                $bytes = [System.Text.Encoding]::ASCII.GetBytes($txt)
                $fs.SetLength(0)
                $fs.Write($bytes, 0, $bytes.Length)
                $fs.Flush()
            }
            catch { }
            $waited = $sw.Elapsed.TotalSeconds
            $sw.Stop()
            if ($waited -ge 1.0) {
                Write-Host ("[{0}] 已获得构建锁（等待 {1:N1}s）" -f $Name, $waited)
            }
            return [pscustomobject]@{
                Name      = $Name
                Path      = $path
                Stream    = $fs
                WaitedSec = $waited
            }
        }

        if (-not $notified) {
            Write-Host ("[{0}] 另一个构建正在进行，等待构建锁（最多 {1}s）：{2}" -f `
                $Name, $TimeoutSec, (Split-Path -Leaf $path)) -ForegroundColor Yellow
            if ($Purpose) {
                Write-Host ("[{0}] 本进程等待原因：{1}" -f $Name, $Purpose) -ForegroundColor DarkGray
            }
            $notified = $true
        }

        if ($sw.Elapsed.TotalSeconds -ge $TimeoutSec) {
            # 注意：文件被独占时 Get-Content 失败会返回 AutomationNull，直接 .Trim() 会抛空引用；
            # 这里先做 [string] 类型判定，保证给用户的是清晰的超时报错。
            $holder = $null
            try { $holder = Get-Content -Raw -LiteralPath $path -ErrorAction SilentlyContinue } catch { }
            $holderText = if ($holder -is [string]) { $holder.Trim() } else { '' }
            throw ("另一个构建正在进行，等待构建锁超时（{0}s）。`n锁文件: {1}`n持锁者: {2}`n如果确认没有构建在运行（进程被强杀后极少出现），删除该锁文件后重试。" -f `
                $TimeoutSec, $path, $holderText)
        }

        Start-Sleep -Milliseconds 250
    }
}

# 释放全局构建锁（幂等；进程退出时句柄也会被系统自动释放）
function Exit-BuildLock {
    param($Lock)
    if ($null -eq $Lock) { return }
    try {
        if ($null -ne $Lock.Stream) { $Lock.Stream.Dispose() }
    }
    catch { }
    try { $Lock.Stream = $null } catch { }
}

# 当前是否有进程持有全局构建锁（只探测，不获取）。
# 能拿到独占句柄说明没人持锁；拿到后立即释放。
function Test-BuildLockHeld {
    param([string]$Root, [string]$Name = 'build')

    $path = Get-BuildLockPath -Root $Root -Name $Name
    if (-not (Test-Path -LiteralPath $path)) { return $false }

    $fs = $null
    try {
        $fs = [System.IO.File]::Open(
            $path,
            [System.IO.FileMode]::Open,
            [System.IO.FileAccess]::ReadWrite,
            [System.IO.FileShare]::None)
        return $false
    }
    catch {
        return $true
    }
    finally {
        if ($null -ne $fs) {
            try { $fs.Dispose() } catch { }
        }
    }
}

# ---------------------------------------------------------------- 宿主进程（仅 -Force 使用）

# 等待 mcchajian_host 进程全部自然退出；只有显式 -Force 且等待超时时才结束进程。
# 注意：原子发布本身不需要它——正常运行中的宿主可以继续使用旧映像，
#       本函数只用于"用户显式 -Force 清理卡死宿主"的场景（或人工排查）。
function Wait-NoHostProcess {
    [CmdletBinding()]
    param(
        [ValidateRange(0, 3600)][int]$TimeoutSec = 10,
        [switch]$Force,
        [string]$Tag = 'build',
        [string[]]$ProcessNames = @('mcchajian_host')
    )

    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $notified = $false

    while ($true) {
        $procs = @(Get-Process -Name $ProcessNames -ErrorAction SilentlyContinue)
        if ($procs.Count -eq 0) {
            if ($notified) {
                Write-Host ("[{0}] 宿主进程已全部自然退出（等待 {1:N1}s）" -f $Tag, $sw.Elapsed.TotalSeconds)
            }
            return $true
        }

        if (-not $notified) {
            Write-Host ("[{0}] 检测到 {1} 个 mcchajian_host 正在运行：默认不结束进程，等待其自然退出 ..." -f `
                $Tag, $procs.Count) -ForegroundColor Yellow
            $notified = $true
        }

        if ($sw.Elapsed.TotalSeconds -ge $TimeoutSec) {
            if ($Force) {
                Write-Host ("[{0}] 等待超时（{1}s），已指定 -Force：结束 {2} 个宿主进程" -f `
                    $Tag, $TimeoutSec, $procs.Count) -ForegroundColor Yellow
                $procs | Stop-Process -Force -ErrorAction SilentlyContinue
                Start-Sleep -Milliseconds 300
                return $true
            }
            throw ("等待正在运行的 mcchajian_host 退出超时（{0}s）。`n默认不结束他人的进程；确认可以结束后重试并显式加 -Force。" -f $TimeoutSec)
        }

        Start-Sleep -Milliseconds 250
    }
}

# ---------------------------------------------------------------- 产物可读 / 就绪

# 文件存在且可读（能被共享读打开，长度 > 0）。
# 链接器/写入方持独占句柄时返回 $false —— 用来识别"正在被写"的产物。
function Test-McFileReadable {
    param([string]$Path)

    if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $false }

    $fs = $null
    try {
        $fs = [System.IO.File]::Open(
            $Path,
            [System.IO.FileMode]::Open,
            [System.IO.FileAccess]::Read,
            [System.IO.FileShare]::ReadWrite)
        return ($fs.Length -gt 0)
    }
    catch {
        return $false
    }
    finally {
        if ($null -ne $fs) {
            try { $fs.Dispose() } catch { }
        }
    }
}

# 门禁启动前的"构建就绪"检查：
#   - 产物都已存在且可读 → 立即返回 $true；
#   - 产物缺失/被写，且当前有构建持锁 → 等待（最多 TimeoutSec）直到可读；
#   - 产物缺失且没有构建在进行 → 立即返回 $false（交给门禁自己的断言判定）。
# 本函数只做前置等待，不抛异常、不改变任何门禁断言。
function Wait-BuildArtifactsReady {
    [CmdletBinding()]
    param(
        [string]$Root,
        [string[]]$RelPaths = @(
            'build/native/msvc-x64-debug/mcchajian_host.exe',
            'build/native/msvc-x64-debug/mcchajian_bridge.dll'
        ),
        [ValidateRange(0, 3600)][int]$TimeoutSec = 60,
        [string]$Tag = 'gate',
        [string]$LockName = 'build'
    )

    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $notified = $false

    while ($true) {
        $missing = New-Object System.Collections.Generic.List[string]
        foreach ($rel in $RelPaths) {
            $full = Join-Path $Root $rel
            if (-not (Test-McFileReadable -Path $full)) { $missing.Add($rel) }
        }

        if ($missing.Count -eq 0) {
            if ($notified) {
                Write-Host ("[{0}] 构建产物已就绪（等待 {1:N1}s）" -f $Tag, $sw.Elapsed.TotalSeconds)
            }
            return $true
        }

        if (-not (Test-BuildLockHeld -Root $Root -Name $LockName)) {
            # 没有构建在进行：产物缺失是真实状态，不做无谓等待
            Write-Host ("[{0}] 构建产物当前不可用（且无构建在进行）：{1}" -f `
                $Tag, ($missing -join ', ')) -ForegroundColor Yellow
            return $false
        }

        if (-not $notified) {
            Write-Host ("[{0}] 检测到构建正在进行，等待产物可读（最多 {1}s）：{2}" -f `
                $Tag, $TimeoutSec, ($missing -join ', ')) -ForegroundColor Yellow
            $notified = $true
        }

        if ($sw.Elapsed.TotalSeconds -ge $TimeoutSec) {
            Write-Host ("[{0}] 等待构建产物超时（{1}s），继续执行（由门禁自身断言判定）" -f `
                $Tag, $TimeoutSec) -ForegroundColor Yellow
            return $false
        }

        Start-Sleep -Milliseconds 250
    }
}

# ---------------------------------------------------------------- 原子发布

# 清理最终目录里历史发布遗留的临时/备份文件（被占用时跳过，下次再清）。
function Clear-StalePublishFiles {
    param([string]$FinalDir, [string]$Tag = 'build')

    if (-not (Test-Path -LiteralPath $FinalDir)) { return }
    foreach ($f in @(Get-ChildItem -LiteralPath $FinalDir -Force -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match '\.publish-\d+\.tmp$' -or $_.Name -match '\.old-\d+$' })) {
        try { Remove-Item -LiteralPath $f.FullName -Force -ErrorAction Stop }
        catch {
            Write-Host ("[{0}] 历史发布残留暂无法清理（下次构建再试）：{1}" -f $Tag, $f.Name) -ForegroundColor DarkGray
        }
    }
}

# 把 staging 产物原子发布到最终目录：
#   1) 按 SHA-256 跳过未变化的文件（无变化时零打扰）；
#   2) 先全部预拷贝到最终目录的临时名；
#   3) 逐个 File.Replace 做目录项级原子换入 —— 门禁/宿主只会看到完整的旧文件或
#      完整的新文件；Windows 允许替换正在运行的 exe / 已映射的 dll（运行中的进程
#      继续使用旧映像），因此默认【不等待、不结束】任何宿主进程；
#   4) 换入失败（杀软/其他进程短暂占用）→ 重试 + 改名兜底；只有显式 -Force 才会
#      在持续受阻时结束宿主进程。
function Publish-BuildArtifacts {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$Root,
        [Parameter(Mandatory = $true)][string]$StageDir,
        [Parameter(Mandatory = $true)][string]$FinalDir,
        [string[]]$Names = @(),
        [ValidateRange(1, 3600)][int]$ReplaceTimeoutSec = 30,
        [switch]$Force,
        [string]$Tag = 'build'
    )

    if (-not (Test-Path -LiteralPath $StageDir)) {
        throw ("staging 目录不存在，无法发布：{0}" -f $StageDir)
    }

    if (-not (Test-Path -LiteralPath $FinalDir)) {
        New-Item -ItemType Directory -Force -Path $FinalDir | Out-Null
    }
    Clear-StalePublishFiles -FinalDir $FinalDir -Tag $Tag

    # ---- 1) 找出需要发布的文件 ----
    $changed = New-Object System.Collections.Generic.List[string]
    foreach ($n in $Names) {
        $s = Join-Path $StageDir $n
        if (-not (Test-Path -LiteralPath $s -PathType Leaf)) { continue }
        $d = Join-Path $FinalDir $n
        $same = $false
        if (Test-Path -LiteralPath $d -PathType Leaf) {
            try {
                $hs = (Get-FileHash -LiteralPath $s -Algorithm SHA256).Hash
                $hd = (Get-FileHash -LiteralPath $d -Algorithm SHA256).Hash
                $same = ($hs -eq $hd)
            }
            catch { $same = $false }
        }
        if (-not $same) { $changed.Add($n) }
    }

    if ($changed.Count -eq 0) {
        Write-Host ("[{0}] 产物无变化，跳过发布（不打扰正在运行的门禁/宿主）" -f $Tag)
        return
    }

    Write-Host ("[{0}] 发布产物 {1} 个：{2}" -f $Tag, $changed.Count, ($changed -join ', '))

    # ---- 2) 预拷贝到最终目录的临时名（此阶段不动正式文件）----
    $tmpMap = @{}
    try {
        foreach ($n in $changed) {
            $tmp = Join-Path $FinalDir ('.' + $n + '.publish-' + $PID + '.tmp')
            Copy-Item -LiteralPath (Join-Path $StageDir $n) -Destination $tmp -Force
            $tmpMap[$n] = $tmp
        }

        # ---- 3) 逐个原子换入（失败重试；运行中的 exe/dll 也可以被替换）----
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $killed = $false
        foreach ($n in $changed) {
            $tmp = $tmpMap[$n]
            $dst = Join-Path $FinalDir $n
            while ($true) {
                $done = $false
                try {
                    if (Test-Path -LiteralPath $dst -PathType Leaf) {
                        [System.IO.File]::Replace($tmp, $dst, [NullString]::Value)
                    }
                    else {
                        [System.IO.File]::Move($tmp, $dst)
                    }
                    $done = $true
                }
                catch {
                    # 兜底：把旧文件改名挪开，再把新文件换进来（运行中的 exe/dll 允许改名；
                    # 旧文件可能被运行中的进程占用而暂不能删除，留下由下次构建清理）。
                    try {
                        if (Test-Path -LiteralPath $dst -PathType Leaf) {
                            $old = $dst + '.old-' + $PID
                            if (Test-Path -LiteralPath $old) { Remove-Item -LiteralPath $old -Force -ErrorAction SilentlyContinue }
                            [System.IO.File]::Move($dst, $old)
                        }
                        [System.IO.File]::Move($tmp, $dst)
                        $done = $true
                    }
                    catch { $done = $false }
                }

                if ($done) {
                    Write-Host ("[{0}] 已发布 {1}" -f $Tag, $n)
                    break
                }

                if (-not $killed -and $Force) {
                    # 仅在用户显式 -Force 时清理占用的宿主进程
                    $null = Wait-NoHostProcess -TimeoutSec 2 -Force -Tag $Tag
                    $killed = $true
                    continue
                }
                if ($sw.Elapsed.TotalSeconds -ge $ReplaceTimeoutSec) {
                    throw ("发布产物失败（{0}）：文件被占用，重试 {1}s 仍超时。`n默认不结束进程；确认可以结束后重试并显式加 -Force。" -f `
                        $n, $ReplaceTimeoutSec)
                }
                Start-Sleep -Milliseconds 200
            }
        }

        Write-Host ("[{0}] 发布完成（{1:N2}s）" -f $Tag, $sw.Elapsed.TotalSeconds)
    }
    finally {
        foreach ($tmp in @($tmpMap.Values)) {
            if (Test-Path -LiteralPath $tmp) {
                Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
            }
        }
    }
}


# ---------------------------------------------------------------------------
# Get-LoadAdjustedBudgetSec —— 按当前系统 CPU 负载放宽门禁墙钟预算
#
# 背景：多个 agent 并发构建/跑门禁时，嵌套门禁的墙钟会涨到 1.5–2x，
#       导致"断言全 PASS 但超预算"的假红（2026-12-10 实测 343–550s vs 300s）。
# 做法：**不改断言、不放宽语义**，只把"时间预算"按负载线性放大，
#       并在输出里显式打印放大倍数，使空闲机器上仍是原始严格预算。
# ---------------------------------------------------------------------------
function Get-LoadAdjustedBudgetSec {
    param(
        [Parameter(Mandatory = $true)][double]$BaseSec,
        [double]$MaxScale = 3.0,
        [switch]$Quiet
    )
    $scale = 1.0
    try {
        $cpu = (Get-CimInstance Win32_Processor -ErrorAction Stop |
                Measure-Object -Property LoadPercentage -Average).Average
        if ($null -ne $cpu) {
            $c = [double]$cpu
            if ($c -ge 90) { $scale = 2.5 }
            elseif ($c -ge 75) { $scale = 2.0 }
            elseif ($c -ge 60) { $scale = 1.6 }
            elseif ($c -ge 40) { $scale = 1.3 }
            else { $scale = 1.0 }
        }
    } catch {
        $scale = 1.0
    }
    if ($scale -gt $MaxScale) { $scale = $MaxScale }
    $adjusted = [math]::Round($BaseSec * $scale, 1)
    if (-not $Quiet -and $scale -gt 1.0) {
        Write-Host ("[budget] 系统 CPU {0:N0}% -> 墙钟预算 {1}s x {2} = {3}s (断言与语义未放宽)" -f `
            $cpu, $BaseSec, $scale, $adjusted)
    }
    return $adjusted
}

# ---------------------------------------------------------------------------
# Sync-GenApiIfStale —— skip-runtime.txt 比 gen-api 产物新时自动重跑生成器
#
# 背景：任何 agent 新增手写类都会往 skip-runtime.txt 追加 FQN，但必须重跑
#       gen-api 才能删掉对应的旧生成壳；忘了重跑就会让 p5b 断言 6（whitelist）
#       报 generatedPresent=N 假红。2026-12-10 一天内反复踩了 3 次。
# 做法：比对 mtime；stale 就调 scripts/gen-api.ps1（它自带全局构建锁）。
# ---------------------------------------------------------------------------
function Sync-GenApiIfStale {
    param([switch]$Quiet)
    $root = Split-Path -Parent $PSScriptRoot
    $skip = Join-Path $root 'tools\codegen\skip-runtime.txt'
    $genDir = Join-Path $root 'tools\codegen\gen-api'
    if (-not (Test-Path $skip) -or -not (Test-Path $genDir)) { return $false }
    $skipTime = (Get-Item $skip).LastWriteTimeUtc
    $genTime = (Get-Item $genDir).LastWriteTimeUtc
    if ($skipTime -le $genTime) { return $false }
    if (-not $Quiet) {
        Write-Host ("[gen-api] skip-runtime.txt 比生成物新（{0:HH:mm:ss} > {1:HH:mm:ss}），自动重跑生成器" -f `
            $skipTime.ToLocalTime(), $genTime.ToLocalTime())
    }
    $script = Join-Path $root 'scripts\gen-api.ps1'
    & powershell -NoProfile -ExecutionPolicy Bypass -File $script | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "自动重跑 gen-api 失败（exit $LASTEXITCODE）" }
    return $true
}
