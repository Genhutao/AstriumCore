# ARM64 / 非 Windows 平台阻塞证据（B5 待办，2026-12-19）

> 结论：**ARM64 构建、真机运行、ARM64 性能/长稳与 online-mode 跨平台实测在本机环境无法进行**；
> 这不是"已实现/已验证"，而是真实阻塞项。本文记录可复核的环境探测输出、仓库现状与最小可行路径，
> 避免用"仅添加 preset/workflow"冒充 ARM64 交付。

## 1. 本机环境探测（2026-12-19，Windows x64）
`PROCESSOR_ARCHITECTURE=AMD64`；以下命令逐个探测结果（`command -v`）：

| 工具 | 结果 |
|---|---|
| `aarch64-linux-gnu-g++` / `aarch64-linux-gnu-gcc` | 不存在（无 Linux ARM64 交叉编译器） |
| `qemu-aarch64` / `qemu-aarch64-static` | 不存在（无法用户态仿真运行 ARM64 Linux 二进制） |
| `docker` / `podman` | 不存在（无法拉取 arm64 容器或交叉构建镜像） |
| `zig`（可作 C/C++ 交叉编译器） | 不存在 |
| `clang-cl` | 不存在 |
| ARM64 硬件 / 远程 ARM64 主机 | 无（本会话只有本机 Windows x64） |

因此：无法编译 aarch64 二进制（缺交叉工具链）、无法运行 ARM64 二进制（缺 qemu/真机）、无法用容器
补足工具链、无法登录远程 ARM64 机器；也无可用的 Windows-on-ARM 环境验证 MSVC arm64 产物。

## 2. 仓库现状（与 ARM64 / 平台相关）
- **`native/CMakePresets.json`**：仅 `msvc-x64-debug`、`msvc-x64-rel` 两个 configure preset（Ninja +
  MSVC x64）；无 linux/arm64/交叉工具链 preset。
- **`scripts/build-native.ps1`**：`[ValidateSet('msvc-x64-debug','msvc-x64-rel')]`，只支持两档
  Windows x64 构建（含 CDS 归档、Job 限额测试等 Windows 专属步骤）。
- **`.github/workflows/ci.yml`**：`windows`（windows-latest x64，全量）与 `linux`（ubuntu-latest x64：
  native 构建 + 生成器 + G2；G1 跳过）。无 `ubuntu-24.04-arm` / `windows-11-arm` runner，无
  `gcc-aarch64-linux-gnu` 交叉构建 job。
- **平台相关实现（非 Windows 分支未做运行验证）**：
  - online-mode RSA / AES-CFB8 / sessionserver：仅 Windows（BCrypt + WinHTTP），非 Windows RSA 生成失败；
  - 进程/内存限额：`tools/server-bench/limited_host.py` 用 Windows Job Object（`win32job`），
    Linux 侧无等价限额；
  - 文件/路径：大量 `MoveFileExA`/宽字符路径/注册表式工具为 Windows 路径；POSIX 分支仅编译级存在；
  - 性能/20 bot/100 模组/长稳数据全部是 Windows x64 + 1 GiB/4 核 Job Object 实测。

## 3. 要达到"ARM64 真实可用"还缺什么（最小路径）
1. **工具链与构建**（无真机也可先做）：
   - Linux ARM64：CI 增加 `ubuntu-24.04-arm` 原生 runner（或 `gcc-aarch64-linux-gnu` +
     CMake toolchain file 交叉编译 + qemu-user 冒烟），补 `CMakePresets` 的 `linux-aarch64-*`；
   - Windows ARM64：在 Windows runner 安装 MSVC ARM64 组件，补 `msvc-arm64-rel` preset；
   - 先在 CI 产出 ARM64 二进制与 `ctest`/host 自测（能做的编译/单测级别验证）。
2. **运行验证**（必须 ARM64 执行环境）：
   - `mcchajian_host` 启动 + 1 bot 进服 + 基础命令/方块/容器探针；
   - ABI/布局（`gen_layout.py --check`）在 aarch64 上的对齐/大小验证（ARM64 对齐要求更严格，
     结构体/共享内存布局需实测）；
   - 加密/online-mode（如果目标包含正版登录；当前加密仅 Windows BCrypt/WinHTTP，ARM64 Linux 需
     换 OpenSSL/mbedTLS 等实现）；
   - 性能基线（TPS/内存/启动时间）与长稳，不能拿 x64 数据代替。
3. **明确未承诺项**：本环境不能提供"ARM64 真机"证据；在获得 ARM64 runner/真机前，该项保持
   **阻塞/未验证**，不以文档或只加 preset 充数。

## 4. 当前可复核事实
- B5 已实测（x64 Windows）：100 模组 + 20 并发回环客户端（1 GiB/4 核）TPS 20.1、峰值 693 MiB
  （round54）；heavy_join 13 目标 11 绿 + 2 真实缺口（round55）。
- online-mode：本轮所有重型/规模测试均为离线模式；跨平台/正版端到端仍为已知验证边界。
