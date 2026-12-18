# 第 54 轮（B5-1）审计：100 个重型模组 + 20 并发回环客户端（1 GiB / 4 核）

日期：2026-12-19
基线：`10ffd24`（B4-1 Mixin TAIL）。B5 缺口清单：
- 规模：**100 模组未验证**（重型合并包此前 95 loaded）；**20 真人/重型模组组合未验证**
  （既有 20 并发仅 Lite、无重模组、4×4 flat、300 s）；"20 个回环协议 bot"已验证但非重型包。
本轮新增 `tools/server-bench/heavy_scale_probe.py`，把本地重型包扩到 **100 loaded/100 initialized**
并在 **1 GiB / 4 核 Job Object** 限制下跑 **20 个真实协议客户端**（真实 Fabric 加载、无 init stubs），
实测 TPS、tick 间隔、RSS/峰值提交与干净关停。

## 1. 100 模组包构成
- 基础：`screen_heavy --only large` 的 19 个根闭包（31 个顶层 jar；含 Fabric API 嵌套模块共
  110 discovered / 95 loaded）。
- 扩展：从 `build/heavy-pack/jars`（156 个本地 jar 池）选 12 个新顶层模组（含依赖闭包）：
  `takesapillage`、`ubesdelight`、`variantsandventures`、`toughasnails`、`sereneseasons`、
  `rocks`、`villagerapi`、`puzzleslib`、`forgeconfigapiport`、`resourcefullib` +
  `farmersdelight`、`glitchcore`（后两者已在基础闭包，列出便于核对）。
- 最终：**41 个顶层 jar → discovered=115（含 Fabric API 嵌套模块）、skipped=15、loaded=100、
  initialized=100、failed=0、jar-errors=0、mixin-targets=260**。
- 选包过程（如实记录失败候选，均已从默认集合排除）：
  - `arts_and_crafts`：`ClassNotFoundException com.kekecreations.jinxedlib...`（缺依赖）
  - `bygonenether`：`VerifyError: Inconsistent stackmap frames at branch target 23`
  - `ecologics`：`ClassNotFoundException oshi.util.tuples.Pair`（运行库缺失）
  - `livingthings` / `untitledduckmod` / `eternalnether`：`UnsupportedOperationException:
    shadow: C++ dispatch cannot carry ...`（shadow 引用返回/静态分派限制）
  - `mutantmonsters`：`NoSuchMethodError class_1299$class_1300.alwaysUpdateVelocity(boolean)`
  - `mynethersdelight`：`NullPointerException ... class_4719.comp_1301() ... woodType is null`
  - `nyctophobia` / `armoroftheages`：各自 `onInitialize()` 失败（详见构建日志）
  - 这些是后续重型模组兼容的真实缺口清单，本轮不伪造加载。

## 2. 探针（`heavy_scale_probe.py`）
- 自动组包：读取 `screened.json` 根闭包 + 扩展模组 + 递归 `fabric.mod.json` 依赖；缺依赖会记录
  `missing_deps`；复制夹具世界、生成 ops（`Scale0` OP4）、补 `deps-cp` 运行库路径。
- 启动：`--fast --no-probe --store-attach <world/region> --store-area 4 --max-players 20
  --mods <pack> --mc-version 1.21.11`，`ASTRIUM_LITE=1`，`LimitedHost(memory=1024, cores=4)` Job
  Object（真实 1 GiB/4 核上限，非仅记录）；`--hold-seconds` 足够长，结束用 OP bot `/stop` 走正常
  关停/世界写回。
- 20 个 `HeavyBot`（`functional_probe.Bot` 子类：真实 Login/Config(SelectKnownPacks)/Registry
  Data/Update Tags/Play、0x2C 区块/KeepAlive）顺序连接；登录阶段遇到"服务器正在启动"自动重试。
- 采样：每 2 s 读进程 RSS；`/list` 取在线人数；OP bot `/perf start` → 等待 `--perf-seconds`（60 s）
  → `/perf stop` 解析回复与 `debug/perf-*.txt`（tick 数、TPS、inter-tick avg/p50/p95/max）；
  20 人在线时 `/setblock 0 -59 0 stone` + `/execute if block ... run say heavy100-smoke` 冒烟；
  记录 host summary/FAILED 模组/崩溃标记/峰值提交/退出码。
- 输出 `result.json`（本轮归档到 `docs/audits/heavy-scale-100m-20b-result.json`）。

## 3. 实测（两次 20-bot 正式运行一致；以下为复跑值）
- **加载**：`discovered=115 skipped=15 loaded=100 initialized=100 failed=0 jar-errors=0
  mixin-targets=260`；`failed_mods=[]`。
- **并发**：20/20 `HeavyBot` 全部进 PLAY，**顺序加入总耗时 1.0 s**（单个 46–63 ms；含首登）；
  `/list` → `There are 20 of a max of 20 players online: Scale0..Scale19`。
- **60 s 性能窗口**（20 人在线、100 模组、flat 夹具、空闲 bot）：
  - `/perf stop`：**1211 ticks / 60.4 s → TPS 20.11**；
  - `debug/perf-20261219-014613-149.txt`：tick wall-clock interval
    **avg=49.72 ms, p50=46.82 ms, p95=62.58 ms, max=64.74 ms**（samples=1211；目标 50 ms/tick，
    无掉 tick；JFR 同步录制）；
  - 进程 RSS：join0 时 556.9 MiB → join20 时约 640 MiB → 60 s 窗口内 638.5–641.4 MiB
    （**无明显持续增长**）；
  - Job Object 峰值提交 **693 MiB / 1024 MiB（67.7%）**。
- **玩法冒烟**：`/setblock` 返回 Changed the block；`/execute if block 0 -59 0 minecraft:stone
  run say heavy100-smoke` 回执含 `heavy100-smoke`（20 人在线时真实命令/世界路径可用）。
- **关停**：`/stop` → `exit_code=0, killed=False`，`host.clean_exit`、`no_crash_markers` 通过；
  总耗时 81.8 s；**14/14 checks 全过**。
- 归档：`docs/audits/heavy-scale-100m-20b-result.json`（含 joins、RSS 采样、perf、checks、log tail）。

## 4. 边界与未覆盖（如实）
- **20 个回环协议客户端，不是 20 个真人图形客户端**：未验证真实客户端渲染/输入/网络抖动/
  TCP 重传/登录鉴权（online-mode 加密）；真实 20 人仍需真机/真客户端环境。
- **负载形态**：flat 夹具、bot 空闲（仅 KeepAlive/区块批次 ack）、60 s 窗口；没有 20 人跑图/
  战斗/红石/大量实体/爆炸/频繁容器交互的压测；不含 20 人同时跨维度/传送门。
- **100 模组是"可初始化集合"**：115 discovered 中跳过 15（Fabric API 客户端模块/重复等），
  本地池中 9+ 候选因 §1 的缺依赖/shadow 限制/VerifyError 等未纳入；100 个模组并非全部
  世界内容都被逐一玩法验证（各根已有单独 heavy_join 探针覆盖 big-globe/graveyard/fish 等）。
- **内存余量**：峰值 693 MiB/1024 MiB（~68%），RSS 641 MiB；继续加模组/区块视距/实体/掉落物
  或真实玩家跑图可能逼近 1 GiB 上限；本轮未做长期（小时级）或反复重启泄漏测试。
- **ARM64**：本环境无 aarch64 交叉编译器/qemu/docker/真机（`aarch64-linux-gnu-g++`、`qemu-aarch64`、
  `docker`、`zig` 均不存在），ARM64 构建与真机运行仍为真实阻塞项（待专门环境）。
- **平台**：Windows x64 + Job Object 限额；Linux/macOS 未验证；online-mode 未纳入本轮。
- **性能口径**：TPS 来自宿主 `Bootstrap.onTick` inter-tick wall-clock（含 native tick、Java
  tick/插件/模组回调与 host pacing），不是 native-only CPU 直方图；空载 20 TPS 不代表满载余量。
