# 第 56 轮（B5-3）审计：100 模组 + 20 并发 10 分钟长稳/内存平台 + ARM64 阻塞证据

日期：2026-12-19
基线：`9dfab0b`（B5-2 heavy_join 13 目标回归）。B5 缺口：20 并发重型包只跑过 60 s；长稳最长
10 分钟为 Lite/无重模组；无小时级/重型泄漏观察；ARM64 验证为 0。本轮在 100 模组 + 20 回环
客户端（1 GiB / 4 核）下跑 **600 s 连续在线**，按 2 s 采样 RSS，检查 TPS/tick 间隔与内存平台；
另归档 ARM64/非 Windows 平台阻塞证据。

## 1. 10 分钟长稳（`heavy_scale_probe --bots 20 --perf-seconds 600`）
- 包与启动：同 round54 —— 41 顶层 jar、`discovered=115 skipped=15 loaded=100 initialized=100
  failed=0 jar-errors=0 mixin-targets=260`；20/20 回环客户端进 PLAY（顺序加入总 1.0 s；
  单 46–63 ms）；`/list` = 20 of max 20 online；`/perf start` 后连续在线 600 s，`/perf stop`
  后 `/setblock`+`/execute if block` 冒烟通过，OP bot `/stop` 正常关停。
- **全窗口 tick 证据**：host.log 的 `Set Time(0x6F)` 同步共 607 次采样，最后
  `ticks=12140, game_time=61260`，`events_pushed=12155` → 600 s 窗口约 **20.2 tick/s**、无停摆；
  总进程时长 622.2 s。
- **`/perf` 报告（尾部 120 s 窗口）**：`TickTimings` 采样器为 2400 tick（120 s）环形缓冲，
  故 600 s 运行只覆盖最后 120 s：**2400 ticks / 120.000 s → TPS 20.00**；tick wall-clock
  interval **avg=50.00 ms, p50=46.77, p95=62.55, max=64.97**（samples=2400）；JFR 171,429 B。
  归档：`docs/audits/heavy-scale-long-perf-tail.txt`、`docs/audits/heavy-scale-long-result.json`
  （含 `full_run` 与 320 个 RSS 采样）。
- **内存**：RSS join0 567.8 MiB → t+0 635.4 → t+150 638.6 → t+300 640.6 → t+450 640.6 →
  t+598 **640.7 MiB**（150 s 后进入平台，450 s 内 +2.1 MiB 且 t+300→t+598 仅 +0.1 MiB）；
  Job Object **峰值提交 686 MiB / 1024 MiB（67.0%）**；无持续增长/泄漏迹象（10 分钟尺度）。
- 关停：`exit_code=0, killed=False`，无崩溃标记；**14/14 checks** 全过。

## 2. 探针增强
- `heavy_scale_probe.py` 增加 `full_run` 记录：从 host.log 解析 `Set Time ... ticks=` 最大值/采样数
  与 `events_pushed`，并注明 `/perf` 仅 2400-tick 环形窗口；解决"长跑时 perf 只覆盖 120 s"的
  证据盲区（RSS/elapsed/Set Time 证明全窗口运行）。
- 归档长稳 result/perf-tail；重跑命令：
  `python tools/server-bench/heavy_scale_probe.py --host build/lite-host/heavy-r5/final/mcchajian_host.exe --shadow build/fabric-r12z/classes-real-intermediary --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named --out build/heavy-scale-long --bots 20 --perf-seconds 600`

## 3. ARM64 / 非 Windows 阻塞证据（`docs/audits/2026-12-19-arm64-platform-blocker.md`）
- 本机 Windows x64（`PROCESSOR_ARCHITECTURE=AMD64`）；探测确认 **无** `aarch64-linux-gnu-g++/gcc`、
  `qemu-aarch64(-static)`、`docker`、`podman`、`zig`、`clang-cl`，无 ARM64 硬件/远程主机 →
  **无法交叉编译、无法仿真运行、无法真机测试**。
- 仓库：`native/CMakePresets.json` 仅 `msvc-x64-debug/rel`；`scripts/build-native.ps1`
  `ValidateSet('msvc-x64-debug','msvc-x64-rel')`；CI 仅 `windows-latest`(x64) 与 `ubuntu-latest`(x64)，
  无 arm64 runner/cross job；online-mode 加密仅 Windows BCrypt+WinHTTP；Job 限额工具仅 Windows；
  POSIX 分支未运行验证。
- 最小补齐路径（需 CI ARM64 runner 或真机）：aarch64 交叉/原生构建 preset + CI job → ARM64
  启动/1-bot/基础探针 → ABI/对齐（`gen_layout.py --check`）aarch64 实测 → 加密跨平台实现 →
  ARM64 性能/长稳基线。**本环境不声称 ARM64 已完成/已验证**。

## 4. 边界与未覆盖（如实）
- 仍为 **20 个回环协议客户端**（非 20 真人图形客户端）、flat 夹具、空闲 bot（KeepAlive/区块 ack）、
  无跑图/战斗/红石/实体/容器压力；无跨维度玩家。
- 10 分钟而非小时/天级；单次长稳（另有 round54 两次 60 s）——未见内存漂移但不能替代小时级/多
  重启泄漏测试；JVM 堆/元空间/native 侧车未单独做 heap dump 分析（仅 RSS + Job 峰值）。
- `/perf` 自身环形窗口 120 s；全窗口 TPS 依据 `Set Time` tick 计数与 `events_pushed` 间接证明，
  不是逐 tick 直方图。
- 峰值 686 MiB/1024 MiB（67%）仍有约 1/3 余量；加视距/实体/掉落物/真实玩家跑图可能逼近上限。
- ARM64、真实 20 客户端、online-mode、多小时稳定性、100 模组全部内容逐一玩法验证仍未完成。
