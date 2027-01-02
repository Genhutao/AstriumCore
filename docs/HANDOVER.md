# AstriumCore 开发交接

## 2027-01-02 生存、多人同步与兼容

默认运行时为 1.21.11，协议 774。当前分支为 `protocol-393-play-verifier`。先阅读[可玩性和复核方法](audits/2027-01-02-play-status.md)和[生存路线证据](audits/2027-01-01-survival-route.md)。空背包角色已完成分段击龙、取回经验和返回主世界，续档完成收蛋与自制箱子检查。此前只验证过独立战斗场地的记录保留在下方。

- [直连版本矩阵](../tools/minecraft-versions/README.md)逐项区分发行版和协议。适配器需要相应的注册表与显式启动参数。已覆盖 Java 1.17 至 26.4 的 35 个发行版，涉及 24 个协议。
- [药水与存档](audits/2027-01-01-potions.md)记录了四种物品形态、喷溅与滞留效果的范围。跨版本更新前请备份各维度的生物档案。另见[生物药效与兼容读取](audits/2027-01-02-mob-effects.md)。
- [交易菜单与结算](audits/2027-01-02-merchant.md)覆盖插件商人、带组件的商品、自动扣料、事件取消、争用、死亡与重连。另用 1.21.11 原版编解码器复核双向报文。
- [方块掉落与工具](audits/2027-01-02-block-drops.md)涵盖玩家采矿、插件读取掉落、七种自然破坏调用、耐久与经验、双格方块和空间不足时的回滚。
- [多人负载记录](audits/2027-01-02-multiplayer.md)列出不同缓存策略、128 人与 256 人实测数据和慢刻判别方法。
- 增量发送区块时，实体追踪继续覆盖新旧视野的交集。传送回执测试与四客户端位置重建均已纳入发布检查。需要观察慢帧时，使用 `MCCHAJIAN_NET_PROFILE=1`，或直接运行 `tools/server-bench/bench_play_load.py`。
- 在中文 MSVC 环境下通过项目预设或构建脚本启用 Ninja 依赖检测。已有缓存若显示 `#deps 0`，应先确认编译器的头文件输出前缀和 Ninja 一致，再使用增量结果。

在独立检出的 `557c1cb` 上，`run_rel.sh --with-worldgen --with-screen` 完成 108 组检查，无跳过。大型模组另用 `heavy_join_probe.py --all --strict` 检查。此前 Artifacts 退出超时、Graveyard 观察者超出战斗区，分别复测成功后在 `d532c72` 整批通过 13 项。该快照上的完整发布脚本也已通过 109 组，零失败、零跳过。范围包括初始化、进入世界和每个模组的探针检查，完整玩法另行验证。

## 2027-01-01 生存玩法增量（历史）

在 `b248a35` 后接续，目标为协议 774。以下记录列出测试配置、结果及未实现的行为。

- `0d95927` [13 种动物的繁殖及下界与末地刷怪](audits/2027-01-01-animal-life.md)
- `6d4a84d` [末影龙、多人血条、死亡和返回](audits/2027-01-01-dragon.md)
- [主世界夜间末影人、末影之眼和飞行存档](audits/2027-01-01-ender-eyes.md)

升级前备份世界，尤其是各维度的 `mobs.dat`。主机、桥接库和 JVM 类应来自同一构建。下方基线的性能和全套回归数字只适用于当时的版本。本轮使用预置物品和受控场地分段验证，后续仍需从空背包开始测试资源收集、寻路和通关。

## 2027-01-01 可复核基线

本轮从 `6f4ab24` 接续，代码到 `b20e0cf`，分支为 `protocol-393-play-verifier`。运行时目标为 1.21.11（协议 774）。C++ 负责世界、区块、网络和实时模拟，嵌入式 JVM 负责插件、命令和部分规则。共享内存布局保持兼容。当前验证环境为 Windows x64、MSVC RelWithDebInfo 和 JDK 21。26.x 的原版解码核对另用 JDK 25。

| 代码提交 | 主要内容 | 详细记录 |
| --- | --- | --- |
| `81e4120` | 世界生成、结构定位、维度隔离、区块缓存、实时规则、玩家数据、命令、协议适配 | [世界与存储](audits/2026-12-29-world-storage.md) · [PLAY 性能](audits/2026-12-30-play-performance.md) · [游戏规则](audits/2026-12-30-live-rules.md) · [检查点](audits/2026-12-30-checkpoints-and-geometry.md) |
| `ce41e41` | 批量合成、余物、死亡与掉落、存档与恢复 | [合成](audits/2026-12-30-crafting.md) · [玩家生存](audits/2026-12-29-player-death.md) |
| `d02040b` | Paper 背包与窗口、查看者、物品组件、兼容接入 | [区块和物品](audits/2026-12-30-chunk-and-item-api.md) · [菜单与存储](audits/2027-01-01-menu-storage.md) |
| `94adfa3` | 烹饪配方索引、计时器和物品分开同步、投射物、跨协议工作台与箱子 | [投射物](audits/2026-12-30-projectiles.md) · [版本覆盖](audits/2026-12-29-version-coverage.md) |
| `b20e0cf` | 1.20.2 接入、熔炉经验与速度、酿造、漏斗、发射器、战利品、生成事件 | [容器和性能](audits/2027-01-01-cooking.md) · [独立插件验证](audits/2027-01-01-oven-api.md) · [生成事件](audits/2027-01-01-mob-spawn.md) · [命令](audits/2026-12-29-command-execution.md) |

### 运行与复核

- 先看[本轮验收与已知边界](audits/2027-01-01-release.md)。工作区的 `build/`、外部 JAR、测试世界、依赖类与模组目录由本机构建环境提供，审计中的本地证据路径不会随 Git 克隆自动出现。
- 原版直连默认只启用 774。兼容参数需要显式指定对应版本的映射表，测试范围限本机离线回环。23 个可写世界测试版本与 ViaProxy 的 53 个版本有重叠，不能相加。详见[逐版构建、实服与重放](../tools/minecraft-versions/README.md)。
- 生成的原生影子分发表与 Java 影子类需成对。无表模式能够编译并运行基础检查，分发表长度为 0 时无法据此验证重型模组。完整模组测试使用 38,190 项映射，映射条目数包含尚无实现的签名。
- 编译入口为 `scripts/build-java-rt.ps1` 和 `scripts/build-native.ps1 -Preset msvc-x64-rel`。原生容器测试可在 `native` 中运行 `cmake --build --preset msvc-x64-rel --target check_container_cooking`。集成测试使用 `bash tools/server-bench/run_rel.sh --with-worldgen --with-screen`，逐项检查 FAIL 和 SKIP。重型模组进服另跑 `tools/server-bench/heavy_join_probe.py --strict --all`，还需配置本地宿主、类目录和影子目录。
- 重点复核 ARM64 设备上的启动、内存、稳定帧时间与磁盘延时，人工核验实际客户端的界面和交互，继续验证各模组专属玩法。已覆盖的版本仍有缺失的物品、组件、互动与地形映射，未知值需要安全拒绝并保留原数据。

---

## 历史交接原文

以下记录写于 2026-12-29。旧的 HEAD、目标状态、轮次、测试计数和后续计划均为当时的快照。原第 7 节列出的 8 类结构定位已实现，当前范围见上方世界与存储记录。

> 更新时间：2026-12-29 21:35 +08:00（round 147 已完成、round 148 仅调研未写码）
> 接手对象：接下来的 Agent（新会话 / 换模型 / 换人）
> 工作分支：`protocol-393-play-verifier`；当前 HEAD：`5bdacbb`（B4-127，round 147）
> 本文档与 `docs/audits/2026-12-28-final-gap-report.md`（差距总表）、`docs/audits/2026-12-28-round147-locate-structure.md`（最新一轮审计）配合阅读。

---

## 0. 30 秒速览

- **项目**：AstriumCore —— C++ 宿主的 Minecraft 1.21.11 服务端内核 + 嵌入式 JVM 插件宿主（Bukkit/Paper 插件 + Fabric 重型模组兼容；面向 ARM64 机顶盒，同时有 x64 开发/测试构建）。逻辑主要 C++，Java 负责类型壳/转发、命令与插件兼容层；读/写/事件主路径 0 JNI。Lite 模式（`ASTRIUM_LITE=0` 关闭）与重型模组模式并存；共享内存 ABI（`BridgeLayout`/`ShmLayout`）冻结，不能随意改。
- **当前进展**：objective 未全量达成，goal **paused/disarmed**（见 §1），不要标记 complete；已完成 86/86 命令执行器、13 群系 + 27 项结构/特征、下界/末地、红石 155 断言、容器扩展（附魔/铁砧/酿造/切石/锻造/堆肥/漏斗/发射器…）、重型模组 95/95 init + 13/13 join 全绿、13 条 live gamerule 中 10 条持久化 + `advance_time`、`/locate biome` + `/locate structure`（13 类主世界结构）。
- **最新基线（round 147 / B4-127）**：自测 **633/633**、`command_probe` **816/816**、`worldgen_probe` **226/226**、`dimension_probe` **21/21**；统一回归 `run_rel` r236 **33/33**（20:36:22–20:55:20，exit 0）；重型 `--all` r237 **13/13 首跑全绿**（20:55:39–21:25:46，`failed=[]`，无重试）。
- **下一步**：round 148 原计划把 `/locate structure` 扩到地下/下界/末地 8 类（调研已做，见 §7）；或直接按 §6 缺口清单挑项继续。每轮要求：实现 → 探针/自测 → 更新审计与最终报告 → 归档证据 → 提交并**只推 `protocol-393-play-verifier`**。

---

## 1. 工作区、分支、Goal 状态（先确认）

| 项 | 值 |
| --- | --- |
| 主仓库 | `J:\AstriumCore`（`main` 在 `9a2ea73`，**不要往 main 推**） |
| 开发 worktree | `J:\AstriumCore\.agents\worktrees\protocol-393-play-verifier`（`git worktree list` 可见；**所有工作在此目录**） |
| 分支 | `protocol-393-play-verifier`（与 origin 同步，HEAD `5bdacbb`） |
| 推送命令 | `git push origin HEAD:refs/heads/protocol-393-play-verifier` |
| 工作树状态 | 干净，唯一常驻脏文件：`java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`（**永不暂存、不回滚**；每次提交前 `git diff --cached --name-only | grep -c FabricApiClassLoader` 应为 0） |
| Goal | id `goal-9d6e30d1-9998-4064-9ec5-b9eb154e8f0d`，revision 3，objective 见下，**phase=paused，activation=disarmed**，roundsStarted=123 / maxGoalRounds=256 |
| 会话约定 | 每轮自动 `<goal_round>` 提示；**只有用户明确说“继续/恢复/complete”时才 `update_goal resume/complete`**；不得在 objective 未达成时标 complete；无法达成要留真实阻塞证据与差距清单 |
| 环境 | Windows + Git Bash（`/j/...` 路径可用；调 Windows 程序用 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File ...` 或 `J:/...` 路径）；JDK 21；Python 3（统一 `python -B -X utf8`）；时区 Asia/Shanghai |
| 外部依赖 | fixtures/参考数据仍在 `J:/MC-chajian/...`（见 §3） |

**Objective 原文（保持有效）**：
> 继续全面补齐 AstriumCore 主玩法缺口并把重型模组兼容推进到可玩：1) 补齐剩余主要玩法——动态世界生成、流体、生物/刷怪/战斗与 /summon、物理/重力/随机刻/火、剩余原版命令（48 个占位）、容器扩展（漏斗/发射器/酿造/附魔台/铁砧/切石机/锻造等）、红石剩余项（moving_piston 动画/火把烧毁/压力板/绊线/阳光传感器/事件/analog 源）、多维度/下界末地；2) 重型模组从“19/19 load、strict 0/19 init”推进到真实 onInitialize 完成、注册方块/物品/命令/事件进入真实运行时、可进服并在世界中实际使用（严格真实语义，不以 init-safe 冒充）；3) 每项以协议/无客户端/真实模组实测为准，归档证据、回归 45/36/9 与既有探针/自测、持续提交推送到 protocol-393-play-verifier；无法达成的部分必须给出真实阻塞证据与差距清单。

> 注：goal 当前是 **paused/disarmed**。新会话若用户说“继续/接手”，可按 goal 工具政策 `update_goal action=resume`（需 `goal_id` + `revision`，先 `get_goal` 取最新 revision）；若用户只是让写代码/接手，也可在 goal 未激活下继续做项目工作，但不要伪称 goal 达成。

---

## 2. 一轮工作的标准流程（照做即可）

1. **读现状**：`git log --oneline -5`、`git status --short`；读 `docs/audits/2026-12-28-final-gap-report.md` 相关章节 + 最近 1–2 份 round 审计。
2. **选一个明确缺口**（见 §6；小步、可验证、能写进探针/自测）。
3. **实现**：native（`native/src/...`）或 Java（`java/rt/src/com/mcchajian/rt/...`）或探针（`tools/server-bench/*.py`）；保持既有行为/输出/协议兼容。
4. **构建**：先 Java 后 native（或只改一端）；详见 §4。**原生改动必须重新部署到 `build/lite-host/heavy-r5/final/`**。
5. **独立验证**（快速）：相关 selftest / 探针单跑（§5.2），全部 PASS 后再进全量。
6. **全量回归**（约 50 分钟，串行）：`run_rel.sh`（~19 分钟）→ 完成后**单独**跑 `heavy_join_probe.py --all`（~30 分钟）；不要并发。收集：
   - runner：`build/tmp/lead17/rNNN-evidence/`（`runrel-full-rNNN.log`、`rel-rNNN/*.log`、`rel-rNNN-results/`、相关独立探针日志）
   - heavy：`build/tmp/lead17/rNNN-evidence/join-rNNN-final.log` + `slugs/<slug>.json`（用 `result.json` mtime ≥ 启动时间筛出本次运行；不要复制旧结果）
7. **文档**：新增 `docs/audits/2026-12-28-roundNNN-<slug>.md`（结构参考 round 145/146/147 审计）；更新 `docs/audits/2026-12-28-final-gap-report.md`（状态表、命令/世界生成计数、新闭合项、剩余缺口、§6 回归、§7 结论）；把 rNNN 回归结果回填审计的 §5/§6。
8. **清理与提交**：`rm -f data/command_storage_*.dat` 等残留；`git status --short` 仅预期文件 + Fabric 脏文件；`git add <明确文件列表>`；确认 Fabric 未暂存；写详细 commit message（`B4-NNN round NNN: ...`，正文列实现/测试/证据/边界）；`git push origin HEAD:refs/heads/protocol-393-play-verifier`。
9. **汇报**：中文简洁总结：commit hash、push 范围、验证表、诚实边界、证据/文档路径、下一轮优先项。

---

## 3. 仓库与文件位置地图

### 3.1 顶层目录

| 路径 | 内容 |
| --- | --- |
| `native/src/host/` | 宿主入口 `main.cpp`（启动/世界装载/初始化顺序/tick/关停 worldsave）、`jvm_host.cpp`（JNI 实现 + `JNINativeMethod` 表）、`tickctl`、`store`/`storeview`、`entitypool`、`blockentity`、`attrs`、`light` |
| `native/src/net/` | 网络/协议/连接线程：`acceptor.cpp`（最大文件，~21k 行：登录/配置/PLAY 包、移动/传送/重生/死亡、gamerule 运行期门控、连接循环）、`acceptor.h`（CRLF）、`chunk_packet.cpp`、`dimension_bridge.h`、`play_*` 等 |
| `native/src/world/` | 世界：`worldgen.cpp`（~5k 行：群系/地形/结构/下界/末地/特征/`locate_biome`/`locate_structure`）、`worldsave.cpp`（level.dat/region/mobs 写回事务）、`leveldat.cpp`、`worldtime.cpp`、`worldplay.cpp`（流体/重力/随机刻/火）、`mobs.cpp`、`redstone.cpp`、`wire_replay.cpp`、`light.cpp`、`blocks/items/tags` 数据表等 |
| `native/src/bridge/` | 共享内存桥：`store.cpp`（`mc_store_*`）、`chunk*.cpp`、`item*.cpp`、`blockentity.cpp`、`nbt.cpp`、`gzip` 等（49 文件；ABI 冻结区，改动需极度谨慎） |
| `native/src/astrium/`、`datapack/`、`plugin/` | Lite/插件/数据包子系统 |
| `java/rt/src/com/mcchajian/rt/` | Java 运行时：`Bootstrap.java`（启动/事件环/桥绑定/首 tick）、`NativeBridge.java`（CRLF，全部 native 方法声明）、`BridgeLayout`/`ShmLayout`（ABI 常量）、`bukkit/`（`McWorld.java` 等 Bukkit 类型壳，~4000 行）、`command/`（`CommandRegistry`、`builtin/` 93 个命令实现 + `CommandExecutionSelfTest.java`）、`player/`（`PlayerDeathHandler` 等）、`loot/`、`inventory/`、`mixin/`（`RealShadowRuntime.java` 等）、`mod/`（Fabric 模组加载/注册；`FabricApiClassLoader.java` 常驻脏文件勿动）、`event/`、`scoreboard/`、`store/`、`recipe/`、`entity/` 等 |
| `java/demo/` | 演示插件（构建 classpath 用） |
| `tools/server-bench/` | 全部探针/回归脚本（见 §5）；`heavy_join_probe.py`、`worldgen_probe.py`、`command_probe.py`、`dimension_probe.py`、`run_rel.sh`、`screen_heavy.py`、`functional_probe.py`、`common` 辅助等 |
| `tools/codegen/` | 代码生成器；`deps-cp.txt` 是 Java 依赖 classpath（测试/构建都读它） |
| `scripts/` | `build-native.ps1`、`build-java-rt.ps1`、`build-all.ps1`、`run-server.ps1`、`build-codegen.ps1` 等 |
| `docs/` | 架构设计文档（`C++宿主与Java转接口-架构反转.md`、`C++计算核心与生态兼容架构.md`、`C++优先准则与搬运度矩阵.md`、`C++核心全量工作分解WBS.md`、P0–P6 交付记录）、`docs/audits/`（314 份审计/证据，**最新总表 = `2026-12-28-final-gap-report.md`**） |
| `fixtures/` | 仓内 fixture 副本（`fixtures/world-20261209`）；运行时主要用 `J:/MC-chajian/fixtures/world-20261209` |
| `build/` | 构建产物与证据（见下）；**不要提交 build 产物**（已在 .gitignore） |
| `tests/` | 外部模组/插件测试工程（astrium-fabric/forge/neoforge/mods/...） |
| `plugins/`、`_templates/`、`layout/` | 插件工程与模板（历史工具链遗留，日常不碰） |
| `hs_err_pid*.log`、`data/`、`world/` | 历史崩溃日志/运行时残留（`data/command_storage_*.dat` 等未跟踪残留提交前删掉；`world/` 不要提交） |

### 3.2 关键文件（改功能时最常碰）

| 功能 | 主要文件 |
| --- | --- |
| 宿主启动/关停/初始化顺序/level.dat 读写 | `native/src/host/main.cpp`（worldtime ~2558、mobs/worldplay init ~2752–2766、关停 patch ~3060）、`native/src/world/leveldat.*`、`worldsave.*` |
| JNI 桥（`NativeBridge` 对应实现） | `native/src/host/jvm_host.cpp`（函数 + 表项 ~3570+）、`java/rt/src/com/mcchajian/rt/NativeBridge.java` |
| PLAY 包/连接线程/重生/死亡/传送/gamerule 门控 | `native/src/net/acceptor.cpp`、`acceptor.h`、`dimension_bridge.h` |
| 命令 | `java/rt/src/com/mcchajian/rt/command/builtin/*.java`（`LocateCommand`、`ExecuteCommand`、`FillCommand`、`GameRuleCommand`、`DataCommand`、`PlaceCommand`、`LootCommand`、`SummonCommand`、`WorldTimeCommand` 等）；自测 `command/CommandExecutionSelfTest.java` |
| Bukkit 世界/死亡/规则 | `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`、`player/PlayerDeathHandler.java` |
| 世界生成 | `native/src/world/worldgen.cpp/.h`（结构常量/hash/生成规划；`generate_chunk` 在 ~1005 行；`locate_biome_impl` / `locate_structure_impl` 在文件尾部；C ABI 在末尾） |
| 重型模组加载/注册 | `java/rt/src/com/mcchajian/rt/mod/`、`mixin/RealShadowRuntime.java`、`native/src/host/jvm_host.cpp`、`native/src/bridge/registry*`；探针 `heavy_join_probe.py`、`screen_heavy.py` |
| 命令结果传递（`/execute store`） | `java/rt/src/com/mcchajian/rt/command/CommandResults.java`；命令成功时 `CommandResults.report(n)` |
| 桥/ABI（冻结） | `java/rt/src/com/mcchajian/rt/{BridgeLayout,ShmLayout,Layout}.java`、`native/src/bridge/store.h`、`native/src/bridge/store.cpp` |

### 3.3 构建产物与外部路径（都在 `J:/MC-chajian` 或 `build/`）

| 路径 | 说明 |
| --- | --- |
| `build/native/msvc-x64-rel/mcchajian_host.exe`、`mcchajian_bridge.dll` | 最新原生构建（runner 的 `HOST`/`BRIDGE` 默认路径）。当前 12-29 20:34 构建：host 5,155,328B、bridge 17,440,256B |
| `build/lite-host/heavy-r5/final/` | **重型模组用最终二进制**；每次原生改动后手动 `cp` 两个文件过去（runner 不读这里，heavy 读这里） |
| `build/rel-rNNN/`、`build/tmp/lead17/rel-rNNN/` | runner 输出目录与日志目录（`run_rel.sh --out/--log` 指定） |
| `build/tmp/lead17/rNNN-evidence/` | 每轮归档证据（当前到 `r237-evidence`；round 147 为 `r236-evidence`/`r237-evidence`） |
| `build/tmp/lead17/roundNNN_*_patch.py` | 历史补丁脚本（可参考写法；不是运行依赖） |
| `build/heavy-join/<slug>/` | heavy 探针每次运行结果（`result.json`/`host.log`/`wire.json`）；**同 slug 历史上多次运行，取 mtime ≥ 本轮启动时间的** |
| `build/heavy-pack/screened.json`、`build/heavy-pack/jars/` | 重模筛选表（13 个 slug 的依赖闭包）与 jar 包 |
| `build/fabric-r12z/classes-real-intermediary` | 重型模组用影子类树（`--shadow` 参数） |
| `J:/MC-chajian/fixtures/world-20261209` | 真实 Paper 1.21.11 存档 fixture（`region/`、`level.dat`、`data/`；DIM-1/DIM1 由探针/宿主生成）；**只读**，探针都复制到临时目录 |
| `J:/MC-chajian/_testserver/libraries`、`J:/MC-chajian/reference/mcdata`、`J:/MC-chajian/build/tmp/server-1.21.11.jar` | 插件依赖库、参考数据、vanilla server jar（切石/锻造等探针用；缺失时 SKIP） |

---

## 4. 构建与部署

```bash
cd /j/AstriumCore/.agents/worktrees/protocol-393-play-verifier

# Java 运行时（成功结尾 [java-build] ok）
timeout 900 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1

# 原生（成功 grep 无 error C/LNK，产物 build/native/msvc-x64-rel/）
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300

# 原生改动后必须部署到重型最终目录（否则 heavy 用旧二进制）
cp build/native/msvc-x64-rel/mcchajian_host.exe build/native/msvc-x64-rel/mcchajian_bridge.dll build/lite-host/heavy-r5/final/
```

- 构建前/后看日志：`build/tmp/lead17/java-*.log`、`native-*.log`（临时日志放 `build/tmp/lead17/`）。
- 只改 Java 时不必重编 native/部署；只改 native 时不必重编 Java（但若同时改了 JNI 表/NativeBridge 两边都要编）。
- **EOL 注意**：`native/src/net/acceptor.h`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`DataCommand.java` 等为 CRLF；其余多数 LF。批量改文件用 Python 脚本时先 `git show HEAD:<file>` 探测 EOL 并保持（历史补丁脚本 `build/tmp/lead17/round145..147_*_patch.py` 有模板）。改完看 `git diff --numstat`/`git diff` 确认没有整文件 EOL 翻转。
- 编译坑：C++ 函数定义若落在匿名 `namespace {}` 内会变内部链接 → 其他 TU/C ABI 链接 LNK2019（round 144 踩过）；新 C ABI 放 `mc::worldgen`/`mc::net` 等命名空间并在头文件声明。

---

## 5. 验证体系（命令 + 当前计数 + 耗时）

### 5.1 全量回归（每轮最终门禁）

```bash
# 1) 统一回归 33 项：A 22 + B 9 + C 2；约 19 分钟；exit 0 且尾行 TOTAL: 33 PASS: 33 FAIL: 0 SKIP: 0
timeout 2200 bash tools/server-bench/run_rel.sh --with-worldgen --with-screen \
  --out build/rel-rNNN --log build/tmp/lead17/rel-rNNN > build/tmp/lead17/runrel-full-rNNN.log 2>&1

# 2) 重型 13 slug（runner 结束后单独跑；约 30 分钟；独立运行，不要与其它负载并发）
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-rNNN-final.log 2>&1
```

- runner 33 项：A 22（item/block tags、block items、selftest 三项、mixin、end-portal 17、managed-early 9、红石 cprobe r2/r3/animoff + rel-redstone 26、worldsim、fluids2、worldtime 24、worldspawn、anvil 10、enchanting 16、brewing、stonecutter、smithing）；B 9（`CommandExecutionSelfTest`、crafting 15、container 71、`command_probe`、func-op 45、func-nonop 36、harvest 61、mob 16、`dimension_probe`）；C 2（`worldgen_probe`、`screen-heavy`）。
- heavy 13 slug：`artifacts`、`big-globe`、`cc-tweaked`、`decocraft`、`farmers-delight-refabricated`、`fish-of-thieves`、`friends-and-foes`、`magic-vibe-decorations`、`prefab`、`roadweaver`、`roguelikedungeons`、`streams-reflowing`、`the-graveyard-fabric`（`roadweaver`/`streams-reflowing` 为 wire_only；`the-graveyard-fabric` 掉落 id 每次运行可能不同：`[1549]`/`[1114]`/`[1114,1549]` 均成功，断言只看 `failed_checks=[]` 等）。单 slug：`--slug <slug>`。
- 最新基线：**runner r236 33/33**（`20:36:22–20:55:20`）；**heavy r237 13/13**（`20:55:39–21:25:46`，`failed=[]`，无重试）。

### 5.2 独立探针（改哪块跑哪块；全部当前 PASS）

| 探针 | 命令（工作目录=repo 根） | 当前 | 耗时 |
| --- | --- | --- | --- |
| 自测 | `CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"; timeout 120 java -cp "$CP" com.mcchajian.rt.command.CommandExecutionSelfTest` | **633/633** | ~2s |
| `command_probe`（真实 host+bot；注意其世界为 **flat/no-worldgen**） | `python -B -X utf8 tools/server-bench/command_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --world-dir J:/MC-chajian/fixtures/world-20261209 --plugins build/cmd-probe/plugins --out build/tmp/lead17/cmd-test --seconds 120` | **816/816**（尾行 JSON `{"pass": true, "checks": 816, ...}`） | ~105s |
| `worldgen_probe`（纯 C ABI + 真实 host+bot；会 stage 出 `patch_noise=True` 的 **非 flat** 世界） | `python -B -X utf8 tools/server-bench/worldgen_probe.py --out build/tmp/lead17/worldgen-test` | **226/226**（`--no-bot` 时纯 C 部分） | ~35s（bot-hold 24s） |
| `dimension_probe`（真实 host 两次启动 + 同存档重启；换维度/传送门 + gamerule 持久化 + nether locate） | `python -B -X utf8 tools/server-bench/dimension_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/tmp/lead17/dim-test --seconds 24` | **21/21** | ~80s |
| `end_portal_probe` | 见 `run_rel.sh`；独立：`python -B -X utf8 tools/server-bench/end_portal_probe.py --host ... --bridge ... --region ... --out ... --seconds 38` | 17/17 | ~40s |
| 其它 | `functional_probe.py`（op 45 / nonop 36）、`harvest_probe.py`（61）、`container_round2_probe.py`（71）、`mob_probe.py`（16）、`screen_heavy.py`、`analog_sources_probe.py` 等；参数见各脚本 `--help` 或 `run_rel.sh` | — | — |

> **重要差异**：`command_probe` 的 host 世界来自未改 `level.dat` 的 fixture → 被识别为 **flat**（`worldgen disabled for flat world`），所以那里的 `/locate structure` 只能测 flat 语义；真正 worldgen 的 `/locate` 命令测试在 `worldgen_probe.py` 的 bot 段（`stage_world(..., patch_noise=True)`）。`dimension_probe` 的 overworld store 也是 flat，但 nether/end 是 worldgen；它用于测玩家真实维度下的 nether locate。

### 5.3 证据归档约定

- runner：`build/tmp/lead17/rNNN-evidence/{runrel-full-rNNN.log, rel-rNNN/*.log, rel-rNNN-results/, 独立探针日志}`。
- heavy：`build/tmp/lead17/rNNN-evidence/join-rNNN-final.log` + `slugs/<slug>.json`（筛 mtime ≥ 本轮启动时间的最新 `build/heavy-join/*/result.json`）。
- 每轮审计必须写明：命令、时间窗口、exit code、各探针计数、失败项、调试记录、证据路径、诚实边界、改动文件清单。
- 汇总到 `docs/audits/2026-12-28-final-gap-report.md`（状态表、计数、§6 最终回归、§7 结论）。**不要只写“预计”**——填真实运行结果。

---

## 6. 当前功能状态与缺口（接手选活看这里）

> 详细版：`docs/audits/2026-12-28-final-gap-report.md`（§2 各模块已实现/缺口、§3 重型模组、§6 回归）。以下为截至 round 147 的摘要。

### 6.1 已闭合（最近几轮，含关键文件/测试）

- **round 142–144**：玩家死亡掉落（`PlayerDeathHandler` + native 物品实体/`0x42`）、`/gamerule keepInventory` 实时生效、`/gamerule doImmediateRespawn`（死亡处理后请求 → 0x42 写出后连接线程合成 `PERFORM_RESPAWN` → 0x50/0x46/0x66/0x65/0x3E；`keepInventory` 组合/可重复/回退手动 0x0B）。
- **round 143**：Java `/tp` 服务端位置持久化（JNI `serverTeleport` → `g_java_tp_pending` → acceptor tick 采纳 → PlaySlot/PlayRuntime 同步；日志前缀 `Java /tp adopted: server position -> ...`）。
- **round 145**：9 条 live gamerule 持久化到 level.dat：`pvp`、`doTileDrops/block_drops`、`doMobLoot/mob_drops`、`doMobSpawning/spawn_mobs`、`randomTickSpeed`、`doFireTick`（`fire_spread_radius_around_player` 投影：true 保留正半径否则 128、false=0）、`doWeatherCycle/advance_weather`、`keepInventory`、`doImmediateRespawn`（`leveldat.*` 解析兼容旧 `GameRules` 字符串；`worldsave.*` 写回 11 个受管字段；`main.cpp` 启动加载、**必须注意 `mc_worldplay_init` 会重置默认值，故在 worldplay/mobs init 之后还要再 apply 一次**；Java `PlayerDeathHandler` 镜像到 native；`McWorld.initRuntimeGamerulesFromLevelDat` 在 `Bootstrap.start` 调用）。
- **round 146**：`max_block_modifications` 持久化（最后一条 live gamerule；`NativeBridge.mirrorMaxBlockModifications`、`acceptor` 镜像、`worldsave` Int 写回；重启后 `/fill` 上限真实生效：9 格拒/4 格过）。
- **round 147**：`/locate structure` 支持 13 类**主世界**结构（`village_plains`、`desert_pyramid`、`swamp_hut`、`jungle_temple`、`pillager_outpost`、`shipwreck_beached`、`igloo`、`woodland_mansion`、`trail_ruins`、`ruined_portal`、`ocean_monument`、`ocean_ruin_cold`、`buried_treasure`；`#village` 别名；`/execute store result` 存距离；13 类返回锚点生成区块的结构标记一致性测试；`worldgen_probe` 226 项、`command_probe` 816 项、`dimension_probe` 21 项、selftest 633 项）。
- 更早（round 104–141，见 final report）：86/86 命令执行器；`/fillbiome`（68 群系 tag）；`/execute`（`align`、`store score|bossbar|storage`、`if data/loaded/function/items`）；`/loot insert`、`/data block` 容器 NBT 读写；多维度/下界 5 群系/末地；27 项世界生成结构/特征；附魔/铁砧/酿造/切石/锻造/堆肥/漏斗/发射器/容器游标；红石 155 断言（含 moving_piston 中间态/火把烧毁/压力板/绊线/阳光/陷阱箱 analog）；重型模组 95/95 init + 13/13 join。

### 6.2 主要剩余缺口（优先级参考）

1. **`/locate structure` 仍只有 13 类主世界地表/固定结构**：地下（`mineshaft`、`stronghold`、`trial_chambers`、`ancient_city`）、下界（`fortress`/`nether_fortress`、`bastion_remnant`、`nether_fossil`）、末地（`end_city`）目前 `known but not indexed`。**round 148 原计划做这个**（调研笔记见 §7）。
2. **`/place feature`** 未实现（`PlaceCommand` 仅 template/jigsaw/structure）。
3. **`/execute store ... if <condition>`**（无 `run` 的条件式 store）与 **`store block` / `store entity`**（容器 `Items` 数值路径；当前明确不支持，`store` 仍要求最终 `run`）。
4. **XP 经验球 / `PlayerDeathEvent` / 掉落归属**：死亡不掉落 XP 球、不派发 `PlayerDeathEvent`、无掉落物归属（round 142/144 边界）。
5. **`fire_spread_radius_around_player` 整数半径语义**（目前 `doFireTick` 布尔投影；半径不可配/不查询）。
6. **无执行器 gamerule**：`naturalRegeneration`、`doEntityDrops`、`doPatrolSpawning`、`doTraderSpawning` 等仍 `No live executor`（写报错）。
7. **命令子缺口**：`/loot replace`、`/loot fish`、`/debug function`、`/data` 玩家仅只读子集、`/execute in`（非 tp 用）、`if predicate`、`/give`/`/item`/`/summon` 组件/NBT、`/place` 仅 jigsaw `start_pool` 旧基线等。
8. **容器扩展未做**：砂轮、织布机、制图台、信标、讲台、合成器（crafter）、末影箱、命令方块、jigsaw/结构方块、vault、decorated_pot 等（可对照 vanilla jar 做协议/行为）。
9. **红石剩余**：moving_piston 仅方块状态动画（无碰撞/光照/实体推动/移动 BE、无 DESTROY 掉落、活塞不推方块实体/掉落物、无音效/事件）；火把烧毁等局部近似。
10. **世界生成简化**：13 群系（非 vanilla 64）；结构为固定站点/静态简化（试炼密室无流程、海底废墟/宝藏/雪屋地下室/化石无 loot+BE、无原版模板/群系 tag 全集）；模组内容不驱动自然世界生成。
11. **重型模组边界**：13 个受测 slug 全绿；其它模组/更复杂注册（自定义维度/世界生成/网络包/渲染/客户端类）未覆盖；`FabricApiClassLoader.java` 是历史脏文件，改动前先搞清状态。
12. **平台/客户端**：无真实客户端渲染/输入验证；ARM64 真机性能/兼容验证仍受环境限制（Lite 模式/`arm64_lite.py` 等有部分覆盖）。

---

## 7. Round 148 调研笔记（未写码，可直接接手）

> 状态：**只读了代码，没有改任何文件**；工作树除 `FabricApiClassLoader.java` 外干净。若继续做，建议按下面方案；若改做别的，本节仅作参考。

**目标**：把 `/locate structure` 从 13 类扩到 21 类，新增 8 类（overworld 地下 4 + nether 3 + end 1），并引入**维度匹配语义**。

**新增 kind 表（接在 0..12 之后）**：

| kind | id | 维度 | 生成条件（`worldgen.cpp` 内对应块） | 锚点（块坐标） |
| --- | --- | --- | --- | --- |
| 13 | `mineshaft` | 0 | `hash3(s,cx,930,cz,434)%8==0`；走廊 3×16（`along_x=((mh>>3)&1)==0`、`off=4+((mh>>16)%6)`）全部列 `height>=kSeaLevel(63)`（约 1578–1608 行） | 区块中心 `(cx*16+8, cz*16+8)` |
| 14 | `stronghold` | 0 | `hash3(s,cx,950,cz,438)%8==0`；足迹 `x0..12,z4..12` 所有 `height>=0`（~1640 行） | 房间中心 `(cx*16+8, cz*16+8)` |
| 15 | `trial_chambers` | 0 | `hash3(s,cx,960,cz,439)%10==0`；足迹 `x1..13,z1..13` 所有 `height>=0`（~1740 行） | 厅中心 `(cx*16+7, cz*16+7)` |
| 16 | `ancient_city` | 0 | `hash3(s,cx,970,cz,447)%10==0`；足迹 `x1..13,z1..13` 所有 `height>=0`（~1818 行） | 厅中心 `(cx*16+7, cz*16+7)` |
| 17 | `fortress`（别名 `nether_fortress`） | 1 | 下界要塞桥：x∈[-96,96], z∈[6,10], y=64（~3706 行）；nether 世界始终存在 | 桥中心 `(0, 8)` |
| 18 | `bastion_remnant` | 1 | 固定区块 `(5,5)`（~3757 行）；nether 始终存在（方块可用） | `(5*16+7, 5*16+7) = (87, 87)` |
| 19 | `nether_fossil` | 1 | 固定区块 `(14,8)`（~3655 行）；足迹 `x2..8,z2..8`：3×3 群系 cell 全 `SoulSandValley`（`nether_biome_at(s,(wx&~3)+2,(wz&~3)+2)==NetherBiome::SoulSandValley`）且 `ground_h2(wx,wz)∈[32,90]`（`ground_h2` 是生成内 lambda：`h=clamp(floor(31+fbm2(s,x/46,z/46,3,301)*26+fbm2(s,x/13,z/13,2,302)*6+0.5),22,70)`，可用 `fbm2` 复刻） | 足迹中心 `(14*16+5, 8*16+5) = (229, 133)` |
| 20 | `end_city` | 2 | 固定区块 `(6,6)`：`end_outer_island(s,6,6).city`（`r>=96` 恒真；~3899/3901 行） | `(6*16+8, 6*16+8) = (104, 104)` |

**实现要点**：
- `worldgen.cpp`：`locate_structure_impl` 现在开头 `dimension != 0` 直接 false、kind 0..12；改为按 kind 判定期望维度（0..9/13..16 → 0；17..19 → 1；20 → 2），不匹配返回 false；kind 0..12/17..20 分支已列；13..16 在环形扫描中改为评估地下条件（与现有 `StructTerrain` 复用，无需 ponds）；17..20 固定站点直接验证+锚点距离。C ABI 校验 kind 上限 12→20；建议新增 `int mc_worldgen_locate_structure_dim(int kind)`（返回 0/1/2，非法 -1）供 JNI 判维度匹配。
- **JNI `mc_jni_worldLocateStructure`**：kind 上限 20；`expected_dim = mc_worldgen_locate_structure_dim(kind)`；`dim_match = (player_dim == expected_dim)`；仅 `wg_enabled && dim_match` 时调用 locate；返回 `[found,x,z,flags]`，建议 flags：`bit0=worldgen启用`、`bit1=维度匹配`、`(expected_dim<<8)` 带期望维度。Java 传入的 `dimension` 已由 `NativeBridge.playerDimension` 取得（round 147 已修，勿退回 store 维度）。
- **Java `LocateCommand`**：`STRUCTURES` 增 8 项 + 别名 `nether_fortress→fortress`；`KNOWN_UNINDEXED` 移除 `mineshaft/stronghold/trial_chambers/ancient_city/bastion_remnant/nether_fortress/nether_fossil/end_city`（保留 `mineshaft_mesa`、村庄/传送门变体、`ocean_ruin_warm`、`shipwreck`）；不支持维度时返回清晰错误（建议：`Structure <id> does not generate in this dimension (current: minecraft:<cur>; expected: minecraft:<exp>)`，需同步改 round 147 的 `dimension_probe` 旧断言 `only minecraft:overworld structures are indexed`）；tab 13→21 个 id；`#village` 等不变。`end_ship` 非 vanilla 可 locate 结构（末地船在 (7,6)，随 `end_city` 邻近），不单独索引并在 javadoc 说明。
- **探针**：`worldgen_probe.py`（names/anchors 扩到 21；`STRUCTURE_MARKERS` 新增：mineshaft `rail`（y 30..45）、stronghold `end_portal_frame`（y -40..-27）、trial `trial_spawner`/`vault`（y -24..-8）、ancient `reinforced_deepslate`（y -52..-40）、fortress `nether_bricks`（y 64..65, z 6..10）、bastion `gilded_blackstone`/`gold_block`（y 30..100）、nether_fossil `bone_block`（y 32..90）、end_city `purpur_block`/`end_rod`（y 55..100）；marker 生成需分别建 dim1/dim2 的 scratch store：`mc_store_create` + `mc_store_set_dimension(1/2)` + `mc_store_load_region(..., DIM-1|DIM1/region, 0,0,1,1)`，参考 `run_dimension_checks` (~1689 行)；C ABI 维度测试改为“匹配维度找到/错维度 rc=1”；bot 段：overworld 17 类正常断言 `The nearest ...`，nether/end 4 类在 overworld 断言维度不匹配错误；unindexed 断言改用 `mineshaft_mesa`；execute store 距离断言保持 188）；`command_probe.py`（flat：`stronghold` unindexed→`mineshaft_mesa`；新增 `fortress` 在 overworld 维度不匹配、`trial_chambers` 在 flat 未找到）；`dimension_probe.py`（nether：`village_plains` 维度不匹配、`fortress` → `[0, ~, 8]` 8 blocks、`bastion_remnant` → `[87, ~, 87]` 123、`nether_fossil` → `[229, ~, 133]` 265、`nether_fortress` 别名同 `fortress`、`end_city` 维度不匹配；原 21 项中 `locate.structure_nether_overworld_only` 文案要改）；selftest（unindexed 改 `mineshaft_mesa`；tab 21；新增无世界 no-world 检查），预计 633→~637；worldgen 226→~260+；command 816→~819；dimension 21→26。
- 预计工作量：native ~250 行 + Java ~60 行 + 探针 ~150 行；全量回归 ~50 分钟。

---

## 8. 关键约定与雷区（务必遵守）

1. **只推 `protocol-393-play-verifier`，绝不推 `main`**；提交前 `git diff --cached --name-only` 里不能有 `FabricApiClassLoader.java`；不要 `git add -A`。
2. **不覆盖/回滚常驻脏文件** `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`；也不要管根目录 `hs_err_pid*.log`、`world/`、`data/` 残留。
3. **runner 与 heavy 不能并发**（heavy 需独立负载；先 runner 后 heavy）；heavy 跑之前确认已把最新原生二进制复制到 `build/lite-host/heavy-r5/final/`；runner 用 `build/native/msvc-x64-rel/` 默认路径。
4. **fixtures 只读**：`J:/MC-chajian/fixtures/world-20261209` 永不被探针直接写；所有探针复制到临时目录后再跑。fixture 在 `command_probe` 里是 flat；`worldgen_probe` 用 `patch_noise=True` 的副本才是非 flat。
5. **EOL**：`acceptor.h`、`NativeBridge.java`、`DataCommand.java` 等 CRLF；改完检查 diff 没有整文件换行翻转；用补丁脚本时探测 HEAD EOL。
6. **不能用 `init-safe`/仅注册/静态标记冒充完整玩法**：每项要有真实协议/无客户端/真实模组证据；做不到就写清边界/阻塞原因，并在 final report 留缺口。
7. **每次 native 构建/字段/日志改动都检查既有探针断言**：很多探针依赖精确日志/回包文本（如 `[gamerules] loaded from level.dat:`、`Java /tp adopted: server position ->`、`已写回 level.dat（...改写 11 个受管字段...）`、`The nearest minecraft:<id> is at [x, ~, z] (D blocks away)`、`Score for ProbeA on 'locstruct' is 188` 等）；改文案必须同步全部引用（`grep -rn` 全部探针/自测）。
8. **worldgen 结构规划有两处**：`generate_chunk()` 内联规划与 `locate_structure_impl()` 的镜像；改结构生成条件必须同步 locate，并用 `worldgen_probe` 的生成标记一致性用例验证（`patch_noise=True` + 生成返回区块 + 检查真实标记方块）。
9. **bot-hold**：`worldgen_probe.py --bot-hold` 默认 24s（round 147 从 8s 提高，13 类 locate 命令+store 超过 8s 会触发 host 正常退出 → `ConnectionAbortedError 10053`）；再加 bot 命令时注意时长或调大。
10. **heavy 结果筛选**：`build/heavy-join/<slug>/result.json` 是多轮历史累积，必须用 mtime ≥ 本轮启动时间筛选出 `slugs/<slug>.json`；不要直接全部复制。
11. **提交信息格式**：标题 `B4-NNN round NNN: <英文一句话>`；正文分点写实现/测试/证据/边界；历史 commit 可 `git show --stat 5bdacbb` 参考。
12. **文档命名**：审计 `docs/audits/2026-12-28-roundNNN-<slug>.md`（日期沿用系列 `2026-12-28` 前缀，便于排序）；本轮新审计 + 更新 final report；证据目录 `build/tmp/lead17/rNNN-evidence/`。
13. **goal 工具**：`update_goal complete` 仅在 objective 真正达成时；`resume` 需要用户明确“继续/恢复”；`blocked` 需连续 3 轮同样阻塞才可考虑（本 session 未使用）。报告阻塞时给具体证据/差距清单。
14. **web**：`web_search` 可能 402 不可用；`web_fetch` 抓 `https://minecraft.wiki/w/...?action=raw` 可用（查 vanilla 文案/ID 时有用）；vanilla 参考数据在 `J:/MC-chajian/reference/mcdata`、`J:/MC-chajian/_testserver`。
15. **时间**：一轮完整实现+双回归约 2–2.5 小时；若时间不够，优先保证“实现 + 独立探针/自测通过 + 提交”，但按本轮要求回归 33/33 与 heavy 13/13 是最终门禁，尽量跑完再提交；不要在未验证时宣称 PASS。

---

## 9. 常见故障排查

| 现象 | 原因/处理 |
| --- | --- |
| native 链接 `LNK2019` 未解析符号 | 函数误放匿名 `namespace {}`（内部链接）；移到目标命名空间（如 `mc::net`/`mc::worldgen`）并在头文件声明 |
| 原生重建后 heavy 行为不对/旧逻辑 | 忘了 `cp` 到 `build/lite-host/heavy-r5/final/`；runner 用 `build/native/msvc-x64-rel/`（不同路径） |
| `worldgen_probe` bot 段末尾 `ConnectionAbortedError 10053` | bot 命令超时/超过 `--bot-hold`（默认 24s）；检查新增命令耗时或调大 `--bot-hold` |
| Java 编译后探针仍跑旧代码 | 忘了 `scripts/build-java-rt.ps1`；运行时 classpath 用 `java/rt/build/classes`（不是 `src`） |
| 探针字符串断言失败 | 回包/日志文本改了；`grep -rn "<旧文案>" tools/server-bench java/rt/src` 全量同步；`\x08\x00\x04text` 是 NBT 前缀，截断比较用子串 |
| `dimension_probe` nether 报 flat/worldgen | 玩家维度取自 `NativeBridge.playerDimension`（round 147 修正）；不要把 JNI 改回用 store 维度 |
| `git diff` 整文件红绿 | EOL 被改；恢复 CRLF 或按 HEAD EOL 重写 |
| 工作树出现 `data/command_storage_*.dat` | 探针残留；`rm -f data/command_storage_*.dat`，不要提交 |
| `/locate` 搜索很慢 | round 147 环形扫描只对 hash 通过者计算地形；若加地下结构，`hash%8/%10` 候选少、性能应可；`radius` 上限 1024（命令）/4096（JNI）/8192（C ABI） |
| 测试世界没有 worldgen | `command_probe` 的路径是 flat；用 `worldgen_probe` 或 `dimension_probe` 的 nether/end 或自己 `stage_world(..., patch_noise=True)` |

---

## 10. 推荐接手顺序（下一步）

1. **恢复工作**：读 `docs/audits/2026-12-28-final-gap-report.md` §2/§6/§7 + 本文件 §7；确认 goal 是否被用户 resume。
2. **round 148 候选 A（连续性强）**：按 §7 扩 `/locate structure` 到 21 类（地下 4 + 下界 3 + 末地 1）+ 维度语义；探针改动见 §7。完成后更新 final report 和审计 `round148-locate-structure-deep.md`。
3. **候选 B（命令闭环）**：`/execute store ... if <condition>` + `store block` 容器 `Items` 数值路径；更新 `command_probe`/`ExecuteCommand`/`DataCommand`/`LocateCommand` 相关自测。
4. **候选 C（玩法）**：XP 经验球/`PlayerDeathEvent` 或 `/place feature` 或容器扩展（砂轮/织布机/制图台/信标/讲台/合成器等）。
5. 每轮照 §2 流程：实现 → 独立验证 → runner（rNNN）→ heavy（rNNN）→ 审计+final report → 提交推送 → 汇报。
6. 若遇到无法达成的项（如 ARM64 真机/真实客户端/完整原版世界模板）：记录真实阻塞证据、在 final report 标 gap，不要标 complete。

---

## 11. 快速索引（接手时先打开这些）

- 差距总表：`docs/audits/2026-12-28-final-gap-report.md`
- 最近审计：`docs/audits/2026-12-28-round147-locate-structure.md`、`round146-maxblock-persistence.md`、`round145-gamerule-persistence.md`、`round144-immediate-respawn.md`、`round143-tp-server-persistence.md`、`round142-death-drops-keepinventory.md`
- 更早基线：`docs/audits/2026-12-28-round123-gap-inventory-v2.md`、`docs/audits/2026-12-18-complete-gap-inventory.md`
- 架构/准则：`README.md`、`docs/C++宿主与Java转接口-架构反转.md`、`docs/C++计算核心与生态兼容架构.md`、`docs/C++优先准则与搬运度矩阵.md`、`docs/31条缺口跟踪表.md`
- 回归/探针说明：`tools/server-bench/run_rel.sh` 头部注释、`tools/server-bench/PLAY.md`、`tools/server-bench/README.md`、`tools/server-bench/heavy_join_probe.py` 头部 docstring
- 最近证据：`build/tmp/lead17/r236-evidence/`（runner 33/33）、`r237-evidence/`（heavy 13/13）、`r234/r235`（round 146）
- 当前二进制：`build/native/msvc-x64-rel/{mcchajian_host.exe,mcchajian_bridge.dll}`（12-29 20:34）与 `build/lite-host/heavy-r5/final/` 同步
- 当前分支/HEAD：`protocol-393-play-verifier` @ `5bdacbb`；远程 `origin = git@github.com:Genhutao/AstriumCore.git`
