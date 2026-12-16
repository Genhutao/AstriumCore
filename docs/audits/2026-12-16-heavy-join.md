# 重型模组真实进服探针（heavy_join_probe）· 2026-12-16

承接 `2026-12-16-heavy-init-round4.md`（全量 strict 根 init 6/19；单模组隔离下 `friends-and-foes`
曾可 init）与任务 183/191 的"进服/世界内可用"目标。本轮新增
[`tools/server-bench/heavy_join_probe.py`](../../tools/server-bench/heavy_join_probe.py)：
用 `--mods <单根模组闭包>` 以**真实服务端模式**启动重型宿主（监听端口 + 一次性世界副本 +
可选 1 GiB/4 核 Job Object），通过现有纯 Python 协议-774 假客户端完成
离线登录 → CONFIGURATION → PLAY，并逐项验证"目标根 init / 进服 / 模组注册内容是否进入运行时"。

**一句话结论**：**进服链路已打通**（7/7 进服成功：Login Success → Config → Join Game →
SyncPosition → 49 区块；原版 `/setblock`+0x08、`/give`、`/summon`+0x01、`/stop` 优雅停服均可用）；
**根 init 6/7**（`friends-and-foes` 在当前快照未完成 init，出现新的上游阻断）；**模组注册内容
0 进入运行时**——所有被测 mod 方块/物品/实体 id 均被 `/setblock`/`/give`/`/summon` 以原版
"Unknown …" 拒绝，4 个注册命令的 mod 全部 `Unknown command`，`0x07` 注册表数据、`0x0D` Update Tags、
`0x10` 命令树中均无任何 mod 命名空间/条目。**不具备"可玩"条件**，真实缺口见 §5。

> **round2 增补（task-197，2026-12-16 续）**：heavy-content 的 `ModContentBridge` + 真实
> `CommandRegistrationCallback` 派发 + Java 内容/命令语义桥已合入（未 commit，工作树在 HEAD `9d27576` 之上）。
> §0–§8 是 **round1（无桥）** 的基线与真实缺口记录；**round2 的复跑结果、三态回执、`/mod-content`、
> 命令闭环、与 round1 的对比、streams/prefab/decocraft/friends 的如实解释与下一轮清单见 §9**。
> 一句话：round1 = "能进服、模组内容 0 可见"；round2 = "**命令/Java 注册表可见并可执行（`/roguelike config reload`
> → `Configurations reloaded`；`/mod-content` 列出真实注册条目；`/setblock|give|summon` 区分 Unknown 与
> Java-only）**，但**世界层仍仅原版**（无 mod 方块/物品/实体可放置/给予/生成；`0x07/0x0D` 无 mod 命名空间）"。

## 0. 结论速览（最终快照）

进服口径 = 离线登录成功 → CONFIGURATION（core known pack：23 个动态注册表 371 条 ID-only +
Update Tags + Finish Configuration）→ PLAY `Join Game(0x30)` → `SyncPosition(0x46)` 并回执 →
收到 ≥16 区块（实测首屏 49 区块）→ 原版 `/setblock`/`/give`/`/summon` 基线通过 → `/stop` 后
host `exit 0`、无崩溃标记。

| 根模组（slug） | mod id | 单根闭包 jar | 根 init | 进服 | 模组内容可见性（实测） | 结论 |
| --- | --- | --- | --- | --- | --- | --- |
| `the-graveyard-fabric` | `graveyard` | fabric-api、geckolib、graveyard、villagertradingplus | ✅ `init id=graveyard` | ✅ | 方块 0/2、物品 0/2、实体 0/2、命令 0/2 全 Unknown；0x07/0x0D/0x10 无 mod 条目 | 进服 OK；内容未进运行时 |
| `streams-reflowing` | `streamsreflowing` | fabric-api、streamsreflowing | ✅（onInitialize + onInitializeServer） | ✅ | 方块 0/1（`streamsreflowing:stream` Unknown）；`/streams reflow cancel` Unknown；0x07/0x0D/0x10 无 mod 条目 | 进服 OK；内容未进运行时 |
| `prefab` | `prefab` | fabric-api、cloth-config、prefab | ✅ `init id=prefab` | ✅ | 方块 0/2、物品 0/2 全 Unknown；无 mod 命令 | 进服 OK；内容未进运行时 |
| `decocraft` | `decocraft` | fabric-api、decocraft | ✅ `init id=decocraft` | ✅ | 方块 0/2、物品 0/2 全 Unknown；无 mod 命令 | 进服 OK；内容未进运行时 |
| `roadweaver` | `roadweaver` | fabric-api、roadweaver（jar 内嵌 architectury） | ✅ `init id=roadweaver` | ✅ | `/roadweaver mapaccess info` Unknown；0x10 无 `roadweaver` 令牌 | 进服 OK；命令未注册；内嵌 architectury FAILED |
| `roguelikedungeons` | `roguelike` | fabric-api、roguelike | ✅ `init id=roguelike`（首启/带已有 config + commons-io） | ✅ | `/roguelike config reload` Unknown；0x10 无 `roguelike` 令牌 | 进服 OK；命令未注册；已有 config 复跑需 commons-io |
| `friends-and-foes` | `friendsandfoes` | fabric-api、friendsandfoes | ❌ **FAILED** | ✅ | 方块 0/2、物品 0/2、实体 0/2 全 Unknown | 进服 OK；**根 init 当前快照失败**（`tracked_data_handler` 未注册） |

"内容可见性"判据：不是看 host 日志里有没有注册调用，而是看**客户端/服务端真实运行时能否按 mod id
使用**——`/setblock <mod>:<block>` 是否产生 `BlockUpdate(0x08)`、`/give <bot> <mod>:<item>` 是否入库、
`/summon <mod>:<entity>` 是否回 `Summoned new` 并伴随 `Add Entity(0x01)`、mod 命令是否进入
`declare_commands(0x10)` 并可执行、`0x07` 注册表数据/`0x0D` tags 是否携带 mod 命名空间。

**关键发现**

1. **进服本身已不是阻断**：6 个单根包（含 3 个必测根）在单根闭包下都能完成"登录→配置→PLAY"，
   首屏 20 种包 / 49 区块；`/stop` 优雅停服 `exit 0`；峰值内存 189–233 MiB（1 GiB Job 内）。
   进服耗时（host 起 → mod summary）4.2–6.7 s，加入 PLAY 4.8–7.3 s，单根总耗时 8.7–13.5 s（最终快照实测）。
2. **模组注册内容没有进入任何真实运行时表**：C++ 方块注册表（1,166 方块 / 29,671 state）、
   物品网络表（1,505）、实体类型表（157）与命令表（83 命令）全部是原版生成/内置数据；
   Java 侧 mod 的 `Registry.register`/`Blocks`/`Items`/`EntityType` 注册只落在影子注册表对象里，
   没有任何 Java→C++ 的注册桥（详见 §5.1–5.3）。
3. **命令通道整条未接**：`CommandRegistrationCallback` 没有被派发；`declare_commands(0x10)`
   与 `/help` 的数据源是 `CommandRegistry.commandMap()`（内置 83 + 插件命令），因此 mod 命令
   既不在客户端命令树里，也无法在服务端执行（`/chronicle`、`/horde`、`/streams reflow …`、
   `/roadweaver mapaccess …`、`/roguelike config reload` 全部 `Unknown command`）。
4. **`0x07` 注册表数据只覆盖原版动态注册表**：1.21.11 协议里 `block`/`item`/`entity_type` 等
   静态注册表**不走** `Registry Data(0x07)`（客户端用内置 core pack），`0x07` 只同步 23 个动态
   注册表（biome/chat_type/trim_*/dimension_type/damage_type/…，共 371 条）。本次实测 23 帧全部
   是 `minecraft:` 条目；`Update Tags(0x0D)` 29,649 字节、613 个 `minecraft:` 令牌、0 个 mod 令牌。
   因此"mod 内容可见性"不能只看 0x07，主要证据是 §4 的 `/setblock`/`/give`/`/summon`/命令树。
5. **`friends-and-foes` 当前快照根 init 失败**（与 round4 "单模组可 init"不一致）：
   `fabric-registry-sync-v0` 仍卡 `VarInt#getByteSize` 未实现 → `fabric-object-builder-api-v1`
   依赖失败 → friends 调 `FabricTrackedDataRegistry.register` 时
   `Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`。属真实阻断/快照回归，
   见 §5.4。
6. 每个单根包固定有 **7 个 `fabric-*` 模块 FAILED**（与根 init 无关，但意味着 Fabric API
   并非完整可用）：`fabric-convention-tags-v1`、`fabric-recipe-api-v1`、
   `fabric-data-generation-api-v1`、`fabric-registry-sync-v0`、`fabric-object-builder-api-v1`、
   `fabric-data-attachment-api-v1`、`fabric-screen-handler-api-v1`；`fabric-api surface=42 classes
   events=19 generated=22 lifecycle-fired=0`。见 §5.5。
7. 诚实边界：本探针验证的是**单根闭包**下的 init/进服/内容可见性，不等价于 19 根全量包；
   模组的**世界生成/玩法行为**（streams 河岸雕刻、roguelike/prefab/roadweaver 结构生成等）
   未在本轮验证（C++ 世界生成仍为原版，mod 的 worldgen 注册未接入），见 §7。

## 1. 被测快照与环境

共享工作树在任务期间被多个任务并发重建（`heavy-content`/task-183、`worldsim`/task-189、
`fabric-mapping`/task-178 等），shadow tree 与 `java/rt/build/classes` 多次变化。为保证 7 根结果
来自**同一构建快照**，`build/tmp/hj_batch.py` 会等待 shadow tree 与 classes 连续 8 s 不变，
对每根运行探针，并在每次运行结果里记录 `host.snapshot`（host/shadow/classes mtime）；快照变化
则等待下一稳定窗口重跑。最终结果均为同一快照：

| 项 | 值 |
| --- | --- |
| host | `build/lite-host/heavy-r5/final/mcchajian_host.exe`（mtime 2026-12-16 01:44:01；分发 38,065 项，指纹 `0x55807477F5213032`，layout `0x6BECA8462D450A65`） |
| 影子树 | `build/fabric-intermediary/classes-real-intermediary`（6,833 个 class；`generate.log` 显示 `entries=38065`、`fingerprint=0x55807477F5213032`） |
| named 影子 | `J:/MC-chajian/tools/codegen/gen-nms/classes-real-named` |
| Java 类 | `java/rt/build/classes` + `java/demo/build/classes` |
| 模组清单 | `build/heavy-pack/screened.json`（32 个真实制品；单根闭包 = 根 + `deps` + `depends` 可解析项，与 `screen_heavy.py` 同逻辑，逐个校验 sha512） |
| 世界 | `J:/MC-chajian/fixtures/world-20261209`（只读复制到 `build/heavy-join/<slug>/world/`；`--store-attach` + `--store-area 4`） |
| 资源限制 | `limited_host.LimitedHost`：Job Object 1 GiB / 4 核（`[limit] JobMemoryLimit=1024 MiB affinity=[0,1,2,3]`） |
| 玩家 | 离线名 `HeavyProbe`（`ops.json` level 4，UUID 由 `OfflinePlayer:` MD5 生成） |
| 最终快照（`final`） | shadow tree mtime **2026-12-16 02:42:08**（round5p：`throwables.txt` 22 异常类、枚举桥 320、fish/biomeswevegone/EntityType 规则；与 lead 的 `final6` 全量 strict 同一快照：`build/heavy-init/final6-strict.log` 02:43、`screen-wgi_nxwe/large` raw `initialized=73 failed=22`）；`java/rt/build/classes` mtime **2026-12-16 02:40:16**（worldsim mixin 健壮性 + lead 异常类 Throwable 化/unmanaged registry；heavy-content 的 +1720 行 `RealShadowRuntime` 运行时桥 WIP 已回退并存于 `build/tmp/heavy-content-wip/`，本轮不纳入；当前共享 rt 只保留 lead/worldsim 的小改动 `RealShadowRuntime +16` / `RealShadowSemantics +71` / `ShadowClassLoader +60` / `MixinTransformer +101` / `AccessorSupport +16` / `ModLoader +7`） |
| 快照元数据 | 每根 `result.json` 的 `host.snapshot`；`build/heavy-join/_snapshots/final.json`；`build/heavy-join/snapshot.json` |
| 归档快照 | `_snapshots/final/`（最终：tree 02:42:08 / classes 02:40:16）、`_snapshots/final-0235/`（tree 02:29:42 / classes 02:35:57）、`_snapshots/pre-bridge/`（tree 02:29:42 / classes 02:28:45，含 heavy-content WIP 编译态） |

> 快照说明：共享工作树在任务期间被并发重建多次（shadow tree 02:18 / 02:21 / 02:29 / 02:39 / 02:41 / 02:42…），
> 为得到一致结果，`build/tmp/hj_batch.py` 等待 shadow tree + classes 连续 8 s 不变后才跑，且每次结果
> 记录 `host.snapshot`；快照变化即重跑。最终 7 根结果全部来自 **tree 02:42:08 / classes 02:40:16**。
> 另保留三个历史一致快照：`pre-bridge`（02:29:42 / 02:28:45，含 heavy-content `RealShadowRuntime`
> WIP 编译态）、`final-0235`（02:29:42 / 02:35:57，WIP 回退后）、`final`（02:42:08 / 02:40:16，round5p）。
> **所有快照的模组内容可见性结论一致：均为 Unknown / 不可见**（见 §6 前后对比）。
> 未提交的 `java/rt/**`、`tools/codegen/**` 改动属于并行任务（task-183/189/178/lead），不是本任务产物；
> 本任务只新增 `tools/server-bench/heavy_join_probe.py`、`docs/audits/2026-12-16-heavy-join.md` 与 `build/heavy-join/**`。

## 2. 探针实现（`tools/server-bench/heavy_join_probe.py`）

复用现有基础设施：`functional_probe.py` 的协议-774 `Bot`（离线登录/配置/PLAY 状态机、
读包循环、`SyncPosition` 回执、`Chunk Batch Finished` 回执、`Keep Alive`）与
`command_probe.py` 的 0x08/文本解析思路、`screen_heavy.py` 的闭包/prep/环境/Job 逻辑、
`limited_host.py` 的 1 GiB/4 核限制。

流程（`run_slug`）：

1. **准备单根 mods 闭包**：`prepare_mods` 从 `screened.json` 计算闭包，校验 sha512 后复制到
   `<out>/mods`（与 `screen_heavy.py` 完全同逻辑；复用已有且哈希一致的文件、清理多余文件）。
2. **准备依赖 classpath**：`<cwd>/tools/codegen/deps-cp.txt` = 仓库 `deps-cp.txt`（56 项）+
   真实服务器运行库（只读发现 `J:/MC-chajian/_testserver/libraries`，`ASTRIUM_MC_LIBRARIES` 可覆盖）。
   除 `screen_heavy.py` 的 9 组（DFU/logging/authlib/brigadier/netty/guava/gson/slf4j/fastutil）外，
   追加真实 Paper 1.21.11 自带、且模组会用到的 `commons-io`/`commons-codec`/`commons-lang`
   （原因见 §5.6：`roguelikedungeons` 已有 config 的读取路径用 `org.apache.commons.io.IOUtils`）。
3. **准备一次性世界 + 环境**：复制 `region/`、`level.dat`、`data/` 到 `<out>/world`；
   `TEMP/TMP/USERPROFILE/APPDATA/LOCALAPPDATA` 指向 `<out>`，使模组写出的 `config/`、
   `mcchajian-fabric-*` 缓存都留在该根运行目录；`ASTRIUM_LITE=1`、`MCCHAJIAN_SHADOW_CLASSES` /
   `MCCHAJIAN_SHADOW_DIR_INTERMEDIARY` / `MCCHAJIAN_SHADOW_DIR`、`MCCHAJIAN_OPS_JSON` 等环境变量
   与 `screen_heavy.py` 同形。
4. **启动真实服务端模式 host**（与 `functional_probe.py`/`command_probe.py` 相同的监听参数）：
   `mcchajian_host.exe 40 --fast --no-probe --net-port <free> --bind-ip 127.0.0.1
   --store-attach <out>/world/region --store-area 4 --hold-seconds 300 --classes <rt;demo>
   --max-players 8 --motd HeavyJoin --world-time 6000 --mods <out>/mods --mc-version 1.21.11`。
   `--hold-seconds` 取大值，探针结束时用 OP `/stop` 优雅停服；超时未退出则由 Job Object `kill`
   （结果里记录 `killed_by_probe`）。
5. **客户端**：`HeavyBot(fp.Bot)` 子类在父类基础上捕获 login/config/PLAY 全部帧并解析协议：
   - login：`Set Compression(0x03)` → `Login Success(0x02)` → 回 `Login Acknowledged(0x03)`；
   - config：对 `Select Known Packs(0x0E)` 回 **`minecraft:core:1.21.11`**（与真实 1.21.11 客户端
     一致，服务端走 ID-only `Registry Data`；`--known-packs none` 可切到 full-NBT 路径对照）；
     捕获全部 `Registry Data(0x07)`、`Update Tags(0x0D)`、`Finish Configuration(0x03)`；
   - PLAY：`Join Game(0x30)`、`Sync Position(0x46)`（回执并记坐标）、区块 `0x2C`、
     `Chunk Batch Finished(0x0B)`、`Keep Alive(0x2B)`、`declare_commands(0x10)`、`Add Entity(0x01)`、
     `Block Update(0x08)`、`Disconnect(0x20)`。
   - host 监听在 JVM/mod init **之前**绑定，`login_ready=false` 时登录会收到
     `服务器正在启动，请稍后重试。`；探针按 `login_attempts` 自动重试直到 `SyncPosition` 成功
     （实测 1–3 次；mod summary 后约 0.5–1.3 s 可进 PLAY）。
6. **内容探针**（`TARGETS` 表，id 来自每个 mod jar 的 `assets/<modid>/lang/en_us.json` 的
   `block.*`/`item.*`/`entity.*` 键与 `CommandRegistrationCallback` 注册的根 literal，用 `javap`
   核对过命令树）：
   - 先跑 **bogus 对照**（`bogus_control:block/item/entity`、`definitely-not-a-command`）与
     **原版基线**（`/setblock 10 100 10 stone`、`/give HeavyProbe stone 1`、
     `/summon zombie 20 100 16`、`/help`），证明同一命令通道对原版内容有效、对不存在的
     namespaced id 给出固定的 Unknown 文案；
   - 再对每根跑：`/setblock 12/13 100 11 <mod>:<block>`、`/give HeavyProbe <mod>:<item>`、
     `/summon <mod>:<entity> 22 100 18`、`/chronicle reset`、`/horde trigger`、
     `/streams reflow cancel`、`/roadweaver mapaccess info`、`/roguelike config reload`。
   - 判定：方块看回执 `Changed the block at` + 坐标匹配的 `0x08`；物品看 `Gave …`；
     实体**只看回执 `Summoned new`**（并等待匹配 `network entity id` 的 `0x01`），不把上一窗口
     迟到的 `Add Entity` 误归因；命令按回执分类（`unknown_command` / `permission_denied` /
     `registered_syntax_or_arg_error` / `responded`）。
7. **断言与输出**：逐项 `PASS/FAIL` 写入 `checks`/`failed_checks`；证据写
   `build/heavy-join/<slug>/result.json`、`host.log`、`wire.json`（全帧 `state/pid/bytes`）；
   探针 stdout 重定向到 `build/heavy-join/<slug>-probe.log`。
8. **退出码**：`0` = 目标根 init 且进服链路全部通过（即使内容不可见——内容缺口写入
   `verdict.content_not_visible_reasons` 与 `failed_checks`）；`1` = 进服或根 init 失败。
   `verdict.summary` 三态：`JOIN_OK; root init; mod content NOT in runtime (real gaps)` /
   `JOIN_OK; root init; some mod content visible` / `JOIN_OR_ROOT_FAILED`。

**复现命令**（仓库根）：

```bash
# 单个根（默认 3 个必测根：the-graveyard-fabric / streams-reflowing / prefab）
python -B tools/server-bench/heavy_join_probe.py --slug the-graveyard-fabric
python -B tools/server-bench/heavy_join_probe.py --slug prefab
# 全部 7 根（建议在一段构建稳定窗口内跑；脚本本身会记录快照 mtime）
python -B tools/server-bench/heavy_join_probe.py --all
# 全量 NBT 注册表路径对照（非真实客户端默认；真实客户端走 core known pack）
python -B tools/server-bench/heavy_join_probe.py --slug prefab --known-packs none --out-name prefab-knownpacks-none
# 强制首启（清掉 <out>/config，测试 mod 的首次写配置路径）
python -B tools/server-bench/heavy_join_probe.py --slug roguelikedungeons --clean-config
```

常用参数：`--host/--shadow/--named-shadow/--intermediary-shadow`、`--world-dir`、`--mods-dir`
（显式指定已有 mods 目录，跳过闭包准备）、`--manifest`（用 `manifest.json` 替代 `screened.json`）、
`--startup-timeout`（默认 240 s）、`--login-timeout`、`--chunk-timeout`、`--min-chunks`（默认 16）、
`--hold-seconds`、`--shutdown-timeout`、`--known-packs core|none`、`--no-limit`、`--clean-config`。

## 3. 进服链路证据（7 根公共）

以 `the-graveyard-fabric` 为例（其余 6 根同形；各根 `host.log` 关键行可直接检索）：

- **host 启动**：`[host] slp listening port=<port> protocol=774` 在 0.6 s 内出现；`[mod] summary`
  （mod init 完成）在 4.5–8.7 s；随后 `login_ready` 放开。
- **登录**：`[net] login success name="HeavyProbe" uuid=ba8f7773-… client_uuid=yes(774) online=1
  encrypted=off compression_threshold=256`；`[net] playerdata new player (no .dat)`（新玩家档，
  退服时写回）。
- **配置阶段**：`[net] config: Login Acknowledged -> CONFIGURATION, sent Update Enabled Features(0x0C)
  + Select Known Packs(0x0E, minecraft:core:1.21.11)`；
  `[net] config: client Select Known Packs: 1 pack(s), core=yes -> sent Registry Data
  (23 registries / 371 entries, ID-only, client core pack supplies NBT) + Update Tags(0xD)
  (14 registries / 602 tags / 7264 entry ids, 29653 bytes frame, …) + Finish Configuration(0x03)`。
- **PLAY 首屏**：`[net] config: client Finish Configuration ack -> PLAY` →
  `[net] play conn=3 initial sequence done: 20 packet kinds sent (declare_commands=1
  health/experience=1), 49 chunks, 2672029 bytes`。
  探针 `wire.json` 中 login 帧 `0x03, 0x02`；config 帧 `0x0C, 0x0E, (0x07)×23, 0x0D, 0x03`；
  PLAY 头部 `0x30 (Join Game), 0x0A, 0x3E, 0x54, 0x5F, 0x6D, 0x5D, 0x7D, 0x7E, 0x81, 0x6F,
  0x46 (Sync Position), 0x5C, 0x26, 0x0C, 0x2C (Chunk Data)×N …`。
- **Join Game**：112 字节，`entity_id=1`，body 中无任何 mod 命名空间令牌；
  `Sync Position` 为出生点 `(0.5, -59.0, 0.5)`，探针回执后 `ready`。
- **原版基线（证明命令/存储/网络通道可用）**：
  `/setblock 10 100 10 stone` → `Changed the block at 10, 100, 10` + `BlockUpdate(0x08)@(10,100,10)`；
  `/give HeavyProbe stone 1` → `Gave 1 stone to HeavyProbe`；
  `/summon zombie 20 100 16` → `Summoned new zombie at 20.0, 100.0, 16.0 (network entity id N)` +
  匹配的 `Add Entity(0x01)`（`type=150`，坐标≈(20.0, 99.9, 16.0)）；
  `/help` → `Available commands (83): advancement, attribute, ban, …`（83 个原版命令；无任何 mod 命令）。
- **停服**：`/stop` → `Stopping the server` → host 输出 `[mod] shutdown mods=<N>`、
  `[host] ticks=40 events_pushed=… commands_drained=…`、`[host] plugin-requested shutdown complete`，
  `exit 0`。**注意**：走 `/stop`（plugin-requested shutdown）路径时 host 打印
  `[host] plugin-requested shutdown complete` 而**不打印 `G1-OK`**（`G1-OK` 只在 `--hold-seconds`
  自然到期的默认路径出现）；探针以 `exit 0` + `[mod] shutdown`/`plugin-requested shutdown complete`
  作为优雅停服判据（`host.g1_ok_or_mod_shutdown`），`host.clean_exit` 要求 `exit_code==0` 且非探针 kill。
- **模组确实执行了初始化**：每个根的 `<out>/config/` 写出了 mod 配置（续跑时 `config_pre_existing` 可见）：
  `graveyard` + `villagertradingplus`、`streamsreflowing.properties`/`-client.properties` + `streamsreflowing/`、
  `Prefab.json`、`friendsandfoes.json`、`roadweaver/`、`roguelike-dungeons.json`、`decocraft` 首次运行未写配置。
  这些文件由模组 `onInitialize` 真实写出，是"init 真的跑了"的旁证。

各根运行指标（最终快照；`_snapshots/final/<slug>/result.json` 与 `host.log`）：

| 根 | 根 init 行 | discovered/skipped/loaded/initialized/failed（mixin-targets） | host→summary | 进 PLAY | 探针收包 chunks（host 首屏） | peak MiB | 单根总耗时 | 登录尝试 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| the-graveyard-fabric | `init id=graveyard entry=com.lion.graveyard.fabric.GraveyardFabric method=onInitialize()` | 47/7/40/33/7（80） | 6.7 s | 7.3 s | 49（49） | 242 | 13.5 s | 2 |
| streams-reflowing | `init id=streamsreflowing`（`StreamsReflowingFabric.onInitialize` + `StreamsReflowingFabricServer.onInitializeServer`） | 45/7/38/31/7（82） | 5.7 s | 6.3 s | 49（49） | 247 | 11.4 s | 2 |
| prefab | `init id=prefab entry=com.prefab.fabric.Prefab method=onInitialize()` | 47/7/40/33/7（71） | 5.7 s | 5.8 s | 28（49） | 213 | 10.5 s | 1 |
| decocraft | `init id=decocraft entry=com.razz.decocraft.Decocraft method=onInitialize()` | 45/7/38/31/7（72） | 5.3 s | 6.0 s | 49（49） | 219 | 10.7 s | 2 |
| roadweaver | `init id=roadweaver entry=net.shiroha233.roadweaver.RoadWeaver method=onInitialize()` | 48/7/41/33/8（76） | 4.5 s | 5.1 s | 49（49） | 199 | 8.7 s | 2 |
| roguelikedungeons | `init id=roguelike entry=com.greymerk.roguelike.Roguelike method=onInitialize()` | 45/7/38/31/7（71） | 4.2 s | 4.8 s | 49（49） | 197 | 8.8 s | 2 |
| friends-and-foes | ❌ 无 init 行；`FAILED id=friendsandfoes` | 45/7/38/30/8（93） | 5.0 s | 5.6 s | 49（49） | 208 | 11.2 s | 2 |

（数值为最终快照 `final` 实测：tree 02:42:08 / classes 02:40:16；`_snapshots/final/<slug>/result.json`。
`chunks` 为探针在检查点收到的区块数，host 日志 `initial sequence done` 显示每根首屏发送 49 区块；
`prefab` 检查点 28 个已 ≥ `--min-chunks 16`。`pre-bridge` 快照同形，差异在 ±2 s/±20 MiB 内。）

## 4. 模组内容可见性（逐根实测）

每个根的 bogus 对照文案：`Unknown command. Type "/help" for help.` /
`Unknown block type 'bogus_control:block'` / `Unknown item: bogus_control:item` /
`Unknown entity type: bogus_control:entity`。mod id 探测回执与对照**逐字同形**，仅 id 不同：

| 根 | 探测（mod 真实注册 id） | 回执 | 判定 |
| --- | --- | --- | --- |
| graveyard | `/setblock 12 100 11 graveyard:altar`、`graveyard:acacia_coffin` | `Unknown block type 'graveyard:altar'` 等；无 `0x08` | 不可见 |
| graveyard | `/give HeavyProbe graveyard:bone_dagger`、`graveyard:ghoul_spawn_egg` | `Unknown item: graveyard:bone_dagger` 等 | 不可见 |
| graveyard | `/summon graveyard:ghoul 22 100 18`、`graveyard:reaper` | `Unknown entity type: graveyard:ghoul` 等；无 `0x01` | 不可见 |
| graveyard | `/chronicle reset`、`/horde trigger`（`GraveyardFabric` 通过 `CommandRegistrationCallback` 注册；根 literal `chronicle`、`horde`+`trigger`） | `Unknown command. Type "/help" for help.` | 未注册 |
| streams | `/setblock 12 100 11 streamsreflowing:stream` | `Unknown block type 'streamsreflowing:stream'`；无 `0x08` | 不可见 |
| streams | `/streams reflow cancel`（命令根 literal `/streams`，见 jar 内文案 `/streams reflow cancel stops it`） | `Unknown command. Type "/help" for help.` | 未注册 |
| prefab | `/setblock` `prefab:block_boundary`、`prefab:block_compressed_stone` | `Unknown block type 'prefab:block_boundary'` 等 | 不可见 |
| prefab | `/give HeavyProbe prefab:item_basic_structure`、`prefab:item_bulldozer` | `Unknown item: prefab:item_basic_structure` 等 | 不可见 |
| decocraft | `/setblock`/`/give` `decocraft:000_dpop_razz`、`decocraft:001_dpop_profmobius` | `Unknown block type '…'` / `Unknown item: …` | 不可见 |
| roadweaver | `/roadweaver mapaccess info`（`MapAccessCommand` 根 literal `roadweaver` → `mapaccess` → `info`） | `Unknown command. Type "/help" for help.` | 未注册 |
| roguelike | `/roguelike config reload`（`RoguelikeCommand` 根 literal `roguelike` → `config` → `reload`） | `Unknown command. Type "/help" for help.` | 未注册 |
| friends-and-foes | `/setblock`/`/give`/`/summon`：`friendsandfoes:buttercup`、`copper_button`、`crab_claw`、`copper_golem_spawn_egg`、`copper_golem`、`penguin` | 全部 `Unknown block/item/entity …` | 不可见（且根未 init） |

线缆级证据（7 根一致）：

- `Registry Data(0x07)`：23 帧、23 个注册表、371 条 entry，`namespaces={'minecraft': 371}`，
  `non_minecraft_entry_count=0`、`mod_namespace_entry_count=0`（全部 ID-only 解析成功）。
  23 个注册表与原版动态注册表集合一致：`worldgen/biome(65)`、`chat_type(7)`、`trim_pattern(18)`、
  `trim_material(11)`、`wolf_variant(9)`、`wolf_sound_variant(7)`、`pig_variant(3)`、
  `frog_variant(3)`、`cat_variant(11)`、`cow_variant(3)`、`chicken_variant(3)`、
  `zombie_nautilus_variant(2)`、`painting_variant(51)`、`dimension_type(4)`、`damage_type(50)`、
  `banner_pattern(43)`、`enchantment(43)`、`jukebox_song(21)`、`instrument(8)`、
  `test_environment(1)`、`test_instance(1)`、`dialog(3)`、`timeline(4)`。
- `Update Tags(0x0D)`：1 帧 / 29,649 字节；命名空间计数 `{'minecraft': 613}`，mod 令牌 0。
- `declare_commands(0x10)`：2,660 字节；含原版 `gamemode`/`give`/`setblock`/`help`/`stop` 令牌；
  `chronicle`/`horde`/`roguelike`/`roadweaver`/`streams` 令牌全为 `False`。
- `/help`：`Available commands (83)`，全部原版，无 mod 命令。
- `Join Game(0x30)`：112 字节，无 mod 命名空间令牌。

> 解读：`0x07` 只同步动态注册表，因此"0x07 无 mod 条目"本身只证明 **mod 的动态注册表
> （如自定义 biome/dimension/trim 等）没有同步**；而静态注册表（block/item/entity_type）
> 按协议本就不经 0x07 传输，所以"mod 方块/物品/实体不可用"的直接证据是 §4 的
> `/setblock`/`/give`/`/summon` 全 Unknown、无 `0x08`/`0x01`，以及命令树/`/help` 无 mod 命令。

## 5. 真实阻断与缺口（分层）

### 5.1 静态注册表：C++ 侧只有原版生成数据，且没有 Java→C++ 注册桥

- `native/gen/block_registry.gen.cpp`：由 `tools/regigen/gen_registry.py` 从原版 `blocks.json`
  生成，**1,166 个方块 / 29,671 个 state**（`--reg-selftest` 基线）。
- `java/rt/src/com/mcchajian/rt/inventory/ItemRegistryIds.java`：**1,505 个原版物品**的
  网络 registry id（注释注明已与 Paper 1.21.11 的 `BuiltInRegistries.ITEM` 1,505/1,505 核对）。
- `native/gen/mob_types.gen.cpp`：**157 个原版实体类型**（来源 `entities.json`，`zombie` net id=150）。
- `/setblock` → `BlockStates.resolve`：`Material.matchMaterial` + `BlockRegistry.blockIndexOfDirect`
  （C++ 表镜像）；`/give` → `GiveCommand`：`Material.matchMaterial`；`/summon` →
  `SummonCommand`：`EntityType.fromName`（原版枚举）→ `NativeBridge.worldSummon` →
  C++ `mc_mob_type_find`（157 项表）。
- 模组 `onInitialize` 里对 `BuiltInRegistries.BLOCK/ITEM/ENTITY_TYPE` 的注册落在**影子注册表
  对象**（`RealShadowRuntime`/影子 `Registry`）；本轮快照没有任何把这些注册项写入 C++ 表
  或扩展 `Material`/`ItemRegistryIds`/`EntityType`/`mob_types` 的桥。因此 mod id 在命令解析
  第一步就被判 "Unknown …"，`0x08`/`0x01` 不会出现。
- 这属于**真实缺口**（不是探针写法问题）：同一命令、同一坐标对 `minecraft:stone`/`zombie`
  成功并产生 `0x08`/`0x01`，对 mod id 失败，且 bogus 对照文案逐字一致。

### 5.2 网络注册表同步：`0x07` 仅原版动态注册表

`native/src/net/config_state.cpp`：`append_config_registry_data` →
`append_known_pack_registry_data`（core 路径，entry 来自 `tags_generated_core_registries()`，
即生成文件 `tags_data.cpp`/`registries_774.json`，23 个动态注册表 / 371 条）或
`kFullRegistryData774`（full NBT 路径，`registry_774_data.inc` 预序列化原版数据）。
没有任何 Java 侧注册表 → 这 23 帧的桥。即使 Java 侧注册了自定义动态注册表/条目，也不会出现在
`0x07`；`Update Tags(0x0D)` 同样来自生成的原版 tag 数据（613 个 `minecraft:` 令牌）。
`streamsreflowing` 在 `onInitialize` 里调用 `DynamicRegistries.register(...)`（其 `StreamsReflowingFabric`
字符串可见）也未在 `0x07` 中体现。

### 5.3 命令：`CommandRegistrationCallback` 未派发，命令树/`/help` 无 mod 命令

- 命令树数据源：`NetworkCommandTree.networkTree(entityId)` 取
  `CommandRegistry.commandMap()`（`SimpleCommandMap.getKnownCommands()`）= 83 个内置命令 +
  插件 `plugin.yml` 命令；`/help` 同源（实测 83 个）。
- `CommandRegistrationCallback`（`net.fabricmc.fabric.api.command.v2`）目前只有
  `FabricApiSurface`/`FabricApiSurfaceData` 里的事件对象与 `register` 桩；
  `ModLoader` 的 `fireFabricLifecycle` 只在生命周期事件上调用 `FabricApiEvents.fire`，
  `FabricEventHooks` 绑定的是 join/quit/tick/chat/damage/block-break 等事件，**没有 fire
  `CommandRegistrationCallback`**，也没有把 mod 的 `LiteralArgumentBuilder` 注册进
  `CommandRegistry`/`NetworkCommandTree` 的路径。
- 实测：`graveyard` 的 `/chronicle`、`/horde`；`streamsreflowing` 的 `/streams`；`roadweaver` 的
  `/roadweaver`；`roguelike` 的 `/roguelike` 全部 `Unknown command`；`0x10` 与 `/help` 无对应令牌。
- 结果：即使某些根的 `onInitialize` 成功注册了命令（如 roadweaver/roguelike/graveyard/streams），
  客户端命令树里没有、服务端也不识别，属于真实缺口。

### 5.4 `friends-and-foes` 当前快照根 init 失败（与 round4 "单模组可 init"不一致）

- 失败链：`fabric-registry-sync-v0` 的 `onInitialize` 抛
  `UnsupportedOperationException: shadow: net/minecraft/network/VarInt#getByteSize(I)I …
  no curated handler`（`methodId=0x6F2D6BE8`）→ 依赖它的 `fabric-object-builder-api-v1` 加载失败
  → `FriendsAndFoesFabric.onInitialize` 调 `FabricTrackedDataRegistry.register(...)` 时
  `java.lang.IllegalArgumentException: Unsupported registry:
  fabric-object-builder-api-v1:tracked_data_handler`（`ListenableRegistry.get`）。
- 探针在 02:19、02:22、02:27、02:30、02:43 的多轮单根 `friends-and-foes` 中均复现该失败（`failed=8`，
  `mixin-targets=93`）；round4 文档称"单模组隔离下 friends-and-foes 也能完成 init"在当前
  shadow tree/classes 快照下**不成立**。worldsim 的 mixin 健壮性改动已解除 round4 的
  `class_7923`/`BuiltInRegistriesAccessor` 级联（旧报错 `getWRITABLE_REGISTRY` UOE 不再出现），
  当前阻断推进到下一层：`fabric-registry-sync-v0`/`fabric-object-builder-api-v1` 未完成注册
  → `tracked_data_handler` 未注册 → `ListenableRegistry.get` 抛 `Unsupported registry`。这可能是 02:18/02:21/02:29 影子树重建（worldsim 的
  @Accessor/@Inject 隔离 + 新规则）之后的下层阻断推进：把旧的 `BuiltInRegistriesAccessor.getWRITABLE_REGISTRY`
  UOE 换成了 `tracked_data_handler` 未注册；需要 `fabric-registry-sync-v0`/`fabric-object-builder-api-v1`
  至少完成注册（`VarInt#getByteSize` 等 curated 方法）才能让 friends 的 `tracked_data_handler`
  注册成功。**是否恢复由 heavy-content/worldsim 决定；本探针如实记录当前结果为 FAILED。**
- 注意 `friends` 进服仍成功（join=true），只是模组未初始化、内容也不可见。

### 5.5 单根包中固定失败的非根模块（Fabric API 不完整）

每个单根包稳定出现 7 个 `fabric-*` FAILED（`_snapshots/final/*/result.json` 的
`evidence.host_log.failed_fabric_api_modules`）：

| 模块 | 直接原因（host.log） |
| --- | --- |
| `fabric-registry-sync-v0` | `VarInt#getByteSize(I)I` 无 curated handler（UOE） |
| `fabric-object-builder-api-v1` | 依赖 `fabric-registry-sync-v0` 加载失败 |
| `fabric-data-attachment-api-v1` | 依赖 `fabric-object-builder-api-v1` 失败 |
| `fabric-recipe-api-v1` | `RecipeSyncImpl.onInitialize` 失败（`VerifyError: Bad type on operand stack`） |
| `fabric-data-generation-api-v1` | 依赖 `fabric-recipe-api-v1` 失败 |
| `fabric-screen-handler-api-v1` | `NoSuchMethodError: 'java.util.Iterator net.minecraft.class_2378.iterator()'` |
| `fabric-convention-tags-v1` | `ConventionLogWarnings.<clinit>`：`IllegalArgumentException: duplicate key: TagKey[null / null]`（`Map.ofEntries`） |

其它非根失败：`roadweaver` 闭包内嵌的 `architectury` 失败
（`dev.architectury.utils.fabric.GameInstanceImpl.init()`：`缺 net.minecraft.class_1132（Minecraft 类…）`），
但 `roadweaver` 根仍 init 成功。`fabric-api surface=42 classes events=19 generated=22
lifecycle-fired=0`（`lifecycle-fired=0` 表示没有生命周期监听器被实际调用到；不影响根 init 判据）。

### 5.6 `roguelikedungeons` 已有 config 复跑需要 `commons-io`（probe 环境缺口，已补）

- 首启（`--clean-config`，cwd 无 `config/roguelike-dungeons.json`）：根 init 成功，探针写出默认配置
  `config/roguelike-dungeons.json`（192 B）。
- 在同一 cwd 复跑（config 已存在）：`Roguelike.onInitialize` →
  `ConfigSettings.read → ConfigFile.getFileContents` 使用 `org.apache.commons.io.IOUtils`，
  而 `screen_heavy.py` 的 9 组附加库与仓库 `deps-cp.txt` 都不含 commons-io →
  `ClassNotFoundException: org.apache.commons.io.IOUtils`，根 init FAILED。
- 真实 Paper 1.21.11 服务器自带 `_testserver/libraries/commons-io/commons-io/2.20.0/commons-io-2.20.0.jar`
  （以及 commons-codec/commons-lang）；probe 的 `write_deps_cp` 已把这 3 组加入附加库（只读发现，
  与 `screen_heavy.py` 的 9 组同源）。补后复跑 `roguelikedungeons` 根 init 成功（`config_pre_existing`
  记录到已有 `roguelike-dungeons.json`），进服与内容探针结论不变。
- 结论：这是 probe/默认依赖集的缺口（真实服务器有 commons-io）；也提示 `roguelike` 的**二次启动**
  config 读取路径依赖它，默认重型包的 deps-cp 若不追加会在第二次启动失败。

### 5.7 其它已知/良性项与边界

- **停服路径**：`/stop` 优雅停服时 host 打印 `[host] plugin-requested shutdown complete` 与
  `[mod] shutdown mods=<N>`，**不打印 `G1-OK`**（`G1-OK` 仅默认 hold 到期路径）；`exit 0`、无崩溃标记。
- **嵌套 jar 缓存清理失败**：每次 shutdown 都有一条
  `[mod] ERROR 清理嵌套 jar 缓存失败: java.nio.file.FileSystemException: …\mcchajian-fabric-*/nested-*.jar:
  另一个程序正在使用此文件，进程无法访问。`——Windows 文件锁，出现在 `[mod] shutdown` 之后，
  不影响退出码/进服/内容（`screen_heavy.py` 历史日志同样有）；已记录在
  `evidence.host_log.mod_error_lines`，不当作崩溃。
- **世界生成/玩法未验证**：本轮只验证"init + 进服 + 静态/命令内容可用性"；`streams` 的河岸雕刻、
  `roguelike` 地牢生成、`prefab`/`roadweaver` 结构生成、`graveyard` 生物自然生成等依赖
  worldgen/feature/结构注册与 C++ 生成器，当前 C++ 世界仍是原版固定生成（`--store-area 4`
  读取原版 fixture），这些 mod 的玩法行为**未接入也未验证**，不能据此宣称"可玩"。
- **单根 vs 全量包**：本探针按任务要求用单根闭包（`--mods <单根 mods>`）。全量 19 根包中
  `friends`/`glitchcore`/`biomesoplenty` 等的失败链与单根可能不同（round4：全量 95 loaded / 68 init /
  27 failed）；全量 strict 结果仍以 `screen_heavy.py` 日志为准。`prefab`/`graveyard`/`streams`/
  `decocraft`/`roadweaver`/`roguelike` 在 round4 全量包中均为 INIT，单根复现一致。
- **已知探针修正**（避免误报）：
  - 早期版本把命令窗口内出现的任意 `Add Entity(0x01)` 当作 `/summon` 成功 → 上一窗口
    `/summon zombie` 的迟到 `0x01`（以及世界实体刷新）会被误归因；现已改为**只认回执
    `Summoned new`**，并在成功后等待匹配 `network entity id` 的 `0x01` 作为辅助证据。
  - 部分命令窗口会混入世界 tick 的无关 `BlockUpdate(0x08)@(51,-58,58)`（fixture 世界 tick 广播，
    与探测坐标无关）；方块判定只认探测坐标 `(12/13,100,11)` 与 `(10,100,10)` 的 `0x08`。
  - 早期把 `config.registry_data_has_vanilla_entries` 阈值设为 >1000 误判（动态注册表仅 371 条）；
    已改为 `registry_count>=20 且 total_entries>=300`，并明确 0x07 只含动态注册表。

## 6. 前后对比：heavy-content runtime bridge 是否让 mod 内容可见

任务期间共享工作树经历了多轮构建/重建（`classes` 02:11 → 02:17 → 02:20 → 02:26 → 02:28:45 →
02:35:57 → 02:40:16；shadow tree 02:18 → 02:21 → 02:29 → 02:39 → 02:41 → 02:42）。本探针保留了三份
**一致快照**（`build/heavy-join/_snapshots/<label>/`），每份 7 根结果同源：

| 快照 | shadow tree mtime | classes mtime | 内容 | mod 内容可见性（7 根） |
| --- | --- | --- | --- | --- |
| `pre-bridge` | 2026-12-16 02:29:42 | 2026-12-16 02:28:45 | 曾编译 heavy-content 的 `RealShadowRuntime`/`RealShadowSemantics` WIP（+1720 行 / +65 行，含 unmanaged registry 等）；该 WIP 随后被回退 | **全部 Unknown / 不可见**（0x07/0x0D/0x10 亦无 mod 条目；`friends` 根 FAILED；6/7 根 init+进服 OK） |
| `final-0235` | 2026-12-16 02:29:42 | 2026-12-16 02:35:57 | WIP 回退后、worldsim 反射桥接 + lead 异常类/unmanaged registry 的中间构建 | 同上（6/7 根 init+进服 OK；`friends` 根 FAILED；内容全 Unknown） |
| `final` | 2026-12-16 02:42:08 | 2026-12-16 02:40:16 | **最终**：shadow tree round5p（`throwables.txt` 22 异常类、枚举桥 320、fish/biomeswevegone/EntityType 规则）+ rt（worldsim mixin 健壮性 + lead 异常类 Throwable 化/unmanaged registry）；heavy-content WIP 已回退到 `build/tmp/heavy-content-wip/` | **同上：6/7 根 init+进服 OK；`friends` 根 FAILED；全部 mod 方块/物品/实体/命令 Unknown；0x07/0x0D/0x10 无 mod 条目** |

- `final` 快照的 shadow tree 与 lead 的 `final6` 全量 strict 同一份（`build/heavy-init/round5p-gen.log`
  02:42:22；`final6-strict.log` 02:43:05：`large discovered=110 skipped=15 loaded=95 initialized=73
  failed=22 mixin-targets=193`）；本探针 7 根运行时间 02:42:30–02:43:45，与 `final6` 并行、同源。
- **没有任何快照观测到模组内容进入运行时**：即使在 `pre-bridge`（含 heavy-content WIP 编译态）中，
  `graveyard:altar`/`bone_dagger`/`ghoul`、`prefab:*`、`streamsreflowing:stream`、`decocraft:*`、
  `friendsandfoes:*` 仍全部 Unknown；`/chronicle`、`/horde`、`/streams`、`/roadweaver`、`/roguelike`
  仍全部 Unknown command；`0x10` 无 mod 命令令牌。
- 与 heavy-content 的审计结论一致（其 02:41 同步）：当前构建 ModLoader 从未派发真实
  `CommandRegistrationCallback.EVENT`，且模组内容的 Java 注册表无协议/世界出口；其真实语义层 +
  命令桥 WIP 保存在 `build/tmp/heavy-content-wip/`（`HANDOVER-glue.md` 有合并步骤），**本轮未合入**。
- `friends-and-foes` 根 init 在上述所有快照（02:18 树之后）均 FAILED；02:19 之前旧树下的
  "单模组 friends init"未在本轮复现（当时 host 日志已被覆盖，无法作为本轮证据）。
- `--known-packs core` 与 `--known-packs none` 两条注册表路径均可进服：`prefab` 在 `none`
  （full-NBT Registry Data）下同样 `JOIN_OK`、根 init、`0x07` 23 帧（payload 携带 NBT，不走
  ID-only 解析；原始字节扫描 mod 令牌仍为 0）、`0x0D` 仅 minecraft、`0x10` 无 mod 令牌，内容同样
  Unknown。证据：`build/heavy-join/prefab-knownpacks-none/`。

### 6.1 后续合入 heavy-content WIP 后的预期断言（round1 时点；round2 实际结果见 §9.5）

heavy-content 给出的合入后期望（`build/tmp/heavy-content-wip/HANDOVER-glue.md`；本轮**未合入**，
当前构建全部 Unknown，不能据此断言通过）：

| 探针 | 合入后期望 | 当前（final） |
| --- | --- | --- |
| `roguelikedungeons` | `/roguelike config reload` 回执含 `Configurations reloaded`；`command_tree.mod_tokens.roguelike=true` | `Unknown command`；`false` |
| `graveyard` | 命令树出现 `chronicle`/`horde`；`/chronicle reset` 明确失败（无 ServerPlayer/Level，不伪造） | `Unknown command`；`false` |
| `roadweaver` | 命令树出现 `roadweaver`；执行需 `getServer()`，预期明确失败 | `Unknown command`；`false` |
| 新命令 `/mod-content [kind]` | 首行 `Mod content registered in Java registry`，按 kind 列出真实 `Registry.register` 条目（如 `minecraft:item`、`minecraft:block`） | 命令不存在（`Unknown command`；`0x10` 无该令牌） |
| `/setblock streamsreflowing:stream`、`/give prefab:item_bulldozer`、`/summon graveyard:ghoul` | 回执含 `registered by mod in the Java registry` 且 `cannot place/give/summon`（诚实边界：Java 已注册但世界层不可用） | `Unknown block/item/entity …`（C++/Material/EntityType 层无 mod 项） |

> 即：合入后"Java 注册表可见"与"世界/协议层可用"仍需分开断言；本探针的
> `evidence.controls`/`reply`/`classification`/`command_tree`/`registry_data` 已按此设计，合入后无需改探针
> 即可如实区分三种状态：Unknown（无接入）/ registered-but-cannot-use（仅 Java 注册）/ 真正可用。

## 7. 证据清单与复现

| 路径 | 内容 |
| --- | --- |
| `tools/server-bench/heavy_join_probe.py` | 探针（本任务唯一新增源码；未改 `java/**`、`native/**`、`tools/codegen/**`、`build/fabric-intermediary/**`） |
| `build/heavy-join/<slug>/result.json` | 最终快照逐根结论（checks / evidence / verdict / host.snapshot） |
| `build/heavy-join/<slug>/host.log` | 该根 host 全量 stdout（`[mod] init`/`FAILED`/`summary`、`[net]` 登录/配置/首屏/停服） |
| `build/heavy-join/<slug>/wire.json` | 该根全帧序列（state/pid/bytes） |
| `build/heavy-join/<slug>-probe.log` | 探针逐项 PASS/FAIL 控制台输出 |
| `build/heavy-join/batch-pre-bridge.log`、`batch-final.log` | 一致快照批量运行日志（等待稳定窗口/重试/归档） |
| `build/heavy-join/_snapshots/final/` | **最终一致快照**（tree 02:42:08 / classes 02:40:16）逐根 `result.json`/`host.log`/`wire.json`/`probe.log` |
| `build/heavy-join/_snapshots/final-0235/`、`_snapshots/pre-bridge/` | 历史一致快照（tree 02:29:42 / classes 02:35:57 与 02:28:45），用于前后对比 |
| `build/heavy-join/prefab-knownpacks-none/` | `--known-packs none`（full-NBT 注册表）对照运行（JOIN_OK；内容仍 Unknown） |
| `build/heavy-join/_snapshots/*.json`、`build/heavy-join/snapshot.json` | 快照元数据（host/shadow/classes mtime、git HEAD/status） |
| `build/tmp/hj_batch.py` | 快照一致性批量运行脚本（等待稳定窗口、按快照重跑、归档） |
| `build/tmp/hj-javap/` | 命令 literal 核对用 `javap` 临时产物（只读分析） |

复现（仓库根；host 需已构建、影子树存在）：

```bash
python -B tools/server-bench/heavy_join_probe.py --all
# 或逐根；证据写入 build/heavy-join/<slug>/
python -B tools/server-bench/heavy_join_probe.py --slug the-graveyard-fabric
python -B tools/server-bench/heavy_join_probe.py --slug streams-reflowing
python -B tools/server-bench/heavy_join_probe.py --slug prefab
# 可选：参照根
python -B tools/server-bench/heavy_join_probe.py --slug friends-and-foes
python -B tools/server-bench/heavy_join_probe.py --slug decocraft
python -B tools/server-bench/heavy_join_probe.py --slug roadweaver
python -B tools/server-bench/heavy_join_probe.py --slug roguelikedungeons
```

边界：`--mods` 单根闭包；`--store-area 4` 的 16 个 fixture 区块；1 GiB/4 核 Job；`--hold-seconds 300`
+ `/stop`；`--known-packs core` 为真实客户端路径。`build/heavy-join/<slug>/world/` 为一次性副本，
每次运行重建；`config/` 保留用于测试"已有 config 复跑"路径（`--clean-config` 可清）。

## 8. 后续建议（按优先级）

1. **注册桥（让内容真正可用）**：把 Java 影子注册表（`BuiltInRegistries.BLOCK/ITEM/ENTITY_TYPE` 等）
   的 mod 注册项在 `ModLoader` 初始化后导出到 C++/Java 运行时：扩展 C++ block/item/mob 表或提供
   动态追加接口；`/setblock`/`/give`/`/summon` 的解析层（`Material`/`BlockRegistry`/
   `ItemRegistryIds`/`EntityType`/`mob_types`）接入该表；chunk/实体/物品包按动态 id 编码。
   在此之前"mod 内容进入运行时"无从验证，也不可宣称可玩。
2. **命令桥**：在 `ModLoader` 发起 `CommandRegistrationCallback.EVENT`（构造真实
   `CommandDispatcher`/`CommandBuildContext`/`CommandSelection` 或提供等价适配），把 mod 注册的
   literal/argument 树合并进 `CommandRegistry` 与 `NetworkCommandTree`；`/help`/Tab/命令树同源。
3. **修 Fabric API 基础链**：`fabric-registry-sync-v0` 的 `VarInt#getByteSize`；`fabric-object-builder-api-v1`
   使 `tracked_data_handler` 可注册（解除 `friends-and-foes` 根阻断）；`fabric-recipe-api-v1`
   VerifyError；`class_2378.iterator()`；`TagKey[null/null]` 重复键。
4. **依赖集**：重型包默认附加库补 `commons-io`/`commons-codec`/`commons-lang`（或至少
   `roguelike` 闭包补 `commons-io`），避免二次启动 config 读取 CNFE；`roadweaver` 内嵌
   `architectury` 的 `class_1132` 缺失单独记录或补齐。
5. **世界生成**：`streams`/`roguelike`/`prefab`/`roadweaver` 的 worldgen/结构/地牢行为需要单独的
   生成器接入与验证脚本；当前进服证据不覆盖。
6. **0x07/0x0D 扩展**：若要让真实客户端看到 mod 动态注册表/tag，需要把 Java 动态注册表与 tag
   合并进 `config_state` 的生成数据或动态汇总路径；`0x0D` 目前仅原版 14 个注册表/602 tags。

---

# 9. round2（task-197）：内容/命令桥合入后的进服验证

> 本节是 **round2** 的最终记录（`tools/server-bench/heavy_join_probe.py` 的 `probe_version=round2` 断言）。
> §0–§8 的 round1 结论保留为"无桥基线"；本节所有"实际"均来自 `build/heavy-join/round2/bridge-final/`
> （7 根同一快照）的 `result.json` / `host.log` / `wire.json`，并与 heavy-content 的并行证据
> `build/heavy-join/r3f-*`、`r3final-graveyard` 及 `docs/audits/2026-12-15-heavy-content-round3.md` 交叉一致。

## 9.1 快照与构建

| 快照 | shadow tree | java/rt classes | 内容 | 用途 |
| --- | --- | --- | --- | --- |
| `round2/pre-merge` | 2026-12-16 02:45:38（round5q 树，`throwables=23`） | 2026-12-16 02:48:00（HEAD `9d27576`，**无桥**） | HEAVY-ROUND5 提交态；`ModContentBridge` 尚未落盘 | round2 断言基线：证明探针在"无桥"时全部按预期 fail |
| **`round2/bridge-final`** | **2026-12-16 03:43:19**（round6 树：`throwables=23`、枚举桥 320；`build/heavy-init/round6` 线） | **2026-12-16 13:03:19**（HEAD `9d27576` + 未提交：heavy-content 桥 + worldsim round6 + 并行任务改动） | **含 `ModContentBridge`/真实 `CommandRegistrationCallback` 派发/Java 内容语义** | **本节 7 根最终一致快照**（tree/classes 同一份，7 根运行于 13:03:3x–13:04:3x） |
| heavy-content 并行快照 | 03:14:28 / 03:23:14 | 03:19:01 / 03:23:37 / 03:24:21 | 桥合入过程中的中间构建（`r3f-*`、`r3final-graveyard`） | 交叉验证：逐根结论与 `bridge-final` 一致（见 §9.7） |

- **探针版本**：`probe_version=round2`（`heavy_join_probe.py` 增加 tri-state、`/mod-content`、命令期望、`bridge_ok/bridge_checks`；
  旧基线 checks 全部保留）。round2 期间还修正一处分类口径：回复同时含成功文本与 `Command failed:` 时优先判
  `registered_failure` 并记 `partial_success=true`（见 §9.5 的 `/horde trigger`）。
- **host**：`build/lite-host/heavy-r5/final/mcchajian_host.exe`（mtime 2026-12-16 01:44:01；分发 38,065 项，
  指纹 `0x55807477F5213032`，layout `0x6BECA8462D450A65`）。1 GiB/4 核 Job Object；`--store-area 4`；
  世界 `J:/MC-chajian/fixtures/world-20261209` 只读复制；`ops.json` 玩家 `HeavyProbe` level 4；`--known-packs core`。
- **桥落盘文件（heavy-content，未 commit）**：`java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java`（+2024）、
  `RealShadowSemantics.java`（+531）、`java/rt/src/com/mcchajian/rt/mod/ModLoader.java`（+39，`initializeAll` 末尾调桥）、
  新建 `java/rt/src/com/mcchajian/rt/mod/ModContentBridge.java`；文档 `2026-12-15-heavy-content-round3.md`。
- **快照噪声**：`bridge-final` 运行时共享工作树仍有其他任务未提交改动（`ParticleRegistryIds`/`StopsoundCommand`、
  `container_slots`、`worldplay`、gen-nms round6 等）；`bridge-final` 的 snapshot mtime 已逐根写入 `result.json`，
  且 classes 在 13:05 后仍被并行重建（不影响已归档的 13:03:19 快照）。未提交 `java/**`、`tools/codegen/**` 不是本任务产物。
- **快照后变动**：本快照运行于 **13:03:33–13:04:37**（HEAD 当时为 `9d27576`）；13:05–13:08 期间其他任务继续重建
  classes/tree（13:05:43/13:06:14/13:07:13/13:07:51），并新增提交 `6fdbcbe`（fluids-round2，与本快照无关）；
  `round2/bridge-final/` 保留 13:03:19 快照的 `result.json`/`host.log`/`wire.json`（元数据见
  `round2/snapshot-bridge-final.json` 的 `snapshot_at_run`）。13:05 后的强制重试日志在 `round2/late-rerun-logs/`，**未用于结论**。
- 归档：`build/heavy-join/round2/{pre-merge,bridge-final}/<slug>/`、`round2/{snapshot-pre-merge,snapshot-bridge-final}.json`、
  `round2/batch-*.log`、`round2/README.md`；`build/heavy-join/<slug>/` 为 `bridge-final` 的同一份结果。

## 9.2 round2 探针断言（保留旧基线 + 三态）

在 round1 全部断言（进服链路、根 init、host 退出/崩溃、旧 `content.mod_*_visible`、`0x07/0x0D/0x10`）之上新增：

| 维度 | 状态 | 判据（全部来自真实回执，不伪造） |
| --- | --- | --- |
| `/setblock <mod:block>` | `usable` / `java_only` / `unknown` / `other` | `Changed the block at`（+坐标匹配的 `0x08`）= usable；`registered by mod in the Java registry` / `cannot place` = java_only；`Unknown block type` = unknown |
| `/give <mod:item>` | 同上 | `Gave …` = usable；`registered by mod …` / `cannot give` = java_only；`Unknown item` = unknown |
| `/summon <mod:entity>` | 同上 | `Summoned new`（+匹配 `0x01`）= usable；`registered by mod …` / `cannot summon` = java_only；`Unknown entity type` = unknown |
| mod 命令 | `usable` / `registered_failure` / `registered_other` / `unknown` | `Unknown command` = unknown；回执含 `Command failed:` = `registered_failure`（同时含成功文本则 `partial_success=true`）；`Configurations reloaded` / `Spawned a graveyard horde.`（无失败）= usable；其余非 Unknown 为 `registered_other` |
| 命令期望 | 每命令 `expect`：`usable` / `registered` / `registered_failure` | `usable` 要求真成功；`registered` 要求非 Unknown；`registered_failure` 要求非 Unknown 且记录是否真出现明确失败 |
| `/mod-content [kind]` | `has_banner` / `sections` / `entries` / `unknown_command` | 首行 `Mod content registered in Java registry (real Registry.register data):`；分组 `<kind> (<N>):`（kind 可含 `/`，如 `worldgen/feature`）；条目 `    <id> [<registryId>] java-registry-only: …`；尾部 `tags (TagKey.create): N …`；`/mod-content block` 验证 kind 过滤 |
| `/help` | `available_count` / `mod_tokens` | 命令计数（round1=83）与 mod 命令名是否出现 |
| `0x10` 命令树 | `mod_tokens` | 目标命令根 literal 是否出现在 `declare_commands` 字节中（`chronicle/horde`、`streams`、`roadweaver`、`roguelike`） |
| 桥判定 | `bridge_expected` / `bridge_status` / `bridge_ok` / `bridge_checks` | `root_ok` 时要求：命令树令牌、全部目标命令非 Unknown、命令期望满足、`/mod-content` banner、各类探测 `recognized`（java_only 或 usable）全通过 → `bridge_ok=true`；根失败 → `root_failed` |
| 内容状态 | `content_state` ∈ `usable` / `java_only` / `none` | 有任一"真可用"（usable 命令/方块/物品/实体或 0x07/0x0D mod 条目）= `usable`；否则只要有任一 Java-only 识别（含命令注册/`/mod-content`/java_only 回执）= `java_only`；否则 `none`。`content_visible_in_runtime` 仍严格表示"真可用"；`content_java_only` 单独记录 |
| 旧基线 | 全部保留 | `content.mod_*_visible` = 真可用数（round2 里仍为 0，是诚实世界层缺口）；`content.registry_data_has_mod_namespace_entries`、`content.update_tags_has_mod_namespace` 仍为 false（native 未改） |

**命令期望表**（`TARGETS[*].command_expect`）：`chronicle reset`=`registered_failure`；`horde trigger`=`registered`；
`streams reflow cancel`=`registered`；`roadweaver mapaccess info`=`registered_failure`（允许明确失败或真实响应，只要非 Unknown）；
`roguelike config reload`=`usable`。

**pre-merge 基线复核**（`round2/pre-merge`，tree 02:45:38 / classes 02:48:00，无桥）：6/7 根 init+进服；`friends` 根 FAILED；
`content_state=none`、`bridge_status=incomplete`、`failed_checks` 含 `command_tree_has_mod_commands`、`mod_*_registered`、
`mod_content_command_works`、`mod_*_recognized`、`command_expectations_met` 等；`/help=83`；`/mod-content`→`Unknown command`；
确认 round2 断言在无桥时全部正确 fail（不会假阳性）。

## 9.3 7 根逐根 verdict（`round2/bridge-final`，同快照）

| 根 | 根 init | 进服 | 桥状态 | `content_state` | 世界层真可用 | 关键实测证据 | 非 native 失败项（`failed_checks` 除去 0x07/0x0D） |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `the-graveyard-fabric` | ✅ `init id=graveyard` | ✅ | **ok** | **`java_only`** | `false` | 0x10 `chronicle/horde=True`；`/help=86`（含 chronicle,horde,mod-content）；`/chronicle reset`→`Command failed: UnsupportedOperationException: … ServerPlayer#level() …`（registered_failure）；`/horde trigger`→`Spawned a graveyard horde.` + `Command failed: NullPointerException: … class_3218.method_8409() …`（**partial_success=true → registered_failure**）；6/6 探测 java_only；`/mod-content` 554 条 | `mod_blocks/items/entities_visible` |
| `streams-reflowing` | ✅ `init id=streamsreflowing` | ✅ | incomplete（`blocks_recognized=false`） | `java_only` | `false` | 0x10 `streams=True`；`/help=85`；`/streams reflow cancel`→`No reflow is running.`（registered_other，真实 handler）；`streamsreflowing:stream`→`Unknown block type`；`/mod-content` **8 条全部 `worldgen/feature`**（无 block 组） | `mod_blocks_visible`、`mod_blocks_recognized` |
| `prefab` | ✅ `init id=prefab` | ✅ | incomplete（`items_recognized=false`） | `java_only` | `false` | `/help=84`（仅 +mod-content，无 mod 命令）；`prefab:block_boundary`/`block_compressed_stone`/`item_bulldozer` → java-only；`prefab:item_basic_structure`→`Unknown item`；`/mod-content` 150 条（block 45、item 102、sound_event 1、block_entity_type 1、creative_mode_tab 1） | `mod_blocks_visible`、`mod_items_visible`、`mod_items_recognized` |
| `friends-and-foes` | ❌ `FAILED id=friendsandfoes` | ✅ | `root_failed` | `java_only` | `false` | 根 FAILED：`Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`（同 round1）；但 init 失败前已部分 `Registry.register`：`/mod-content` 39 条（activity 9、block 23、trigger_type 3、worldgen/structure_processor 4），`buttercup`/`copper_button`→java-only；items/entities→Unknown；`/help=84`；command-bridge 只注册 `mod-content` | `mod_blocks_visible`、`mod_items_visible`、`mod_entities_visible`、`mod_items_recognized`、`mod_entities_recognized`、`mod.root_initialized`、`mod.root_not_failed` |
| `decocraft` | ✅ `init id=decocraft` | ✅ | incomplete（`blocks/items_recognized=false`） | `java_only` | `false` | `/help=84`；`/mod-content` 39 条（block_entity_type 6、creative_mode_tab 21、entity_type 1、item 2、menu 3、particle_type 5、sound_event 1；**无 block 组**）；目标 `decocraft:000_dpop_razz`/`001_dpop_profmobius` 的 block/item 均 `Unknown` | `mod_blocks_visible`、`mod_items_visible`、`mod_blocks_recognized`、`mod_items_recognized` |
| `roadweaver` | ✅ `init id=roadweaver` | ✅ | **ok** | `java_only` | `false` | 0x10 `roadweaver=True`；`/help=85`；`/roadweaver mapaccess info`→`command.roadweaver.mapaccess.info.mode \| command.roadweaver.mapaccess.info.allowed.none`（真实 handler 执行、翻译键未加载 → registered_other；期望 registered_failure 的"非 Unknown"条件满足）；`/mod-content` 6 条（worldgen/feature 2、structure_piece 1、structure_type 3） | 仅 `content.registry_data_has_mod_namespace_entries`、`content.update_tags_has_mod_namespace`（native） |
| `roguelikedungeons` | ✅ `init id=roguelike` | ✅ | **ok** | **`usable`** | **`true`** | 0x10 `roguelike=True`；`/help=85`；**`/roguelike config reload` → `Configurations reloaded`**（真实 `ConfigSettings.read()` + sendSuccess，usable）；`/mod-content` 1 条（game_rule 1） | 仅 native：`0x07`/`0x0D` |

**汇总**：根 init **6/7**；进服 **7/7**；桥 **ok 3**（graveyard、roadweaver、roguelike）/ **incomplete 3**（streams、prefab、decocraft）/
**root_failed 1**（friends）；`content_state`：**usable 1**（roguelikedungeons）/ **java_only 5** / none 0；
**世界层 mod 方块/物品/实体真可用数 = 0**（`content_visible_in_runtime` 仅 roguelike 为 true，来自命令闭环）。
所有 7 根 `host.exit_code=0`、无崩溃标记、`[mod] shutdown` + `[host] plugin-requested shutdown complete`；
峰值 201–253 MiB；单根总耗时 7.5–11.2 s（host→summary 2.4–4.4 s，进 PLAY 2.4–5.0 s）。

## 9.4 命令闭环与 `/mod-content` 证据

### 9.4.1 桥的 host 证据行（每根 `host.log` 可检索）

```
[mod] command-bridge seeded policies levels=5 permissions=5
[mod] command-bridge status=fired callback=real-fabric levels-seeded=5 permissions-seeded=5 commands=N labels=...
[mod] content total=... <kind>=<count> ...
```

| 根 | command-bridge `commands=` / `labels=` | `[mod] content` |
| --- | --- | --- |
| the-graveyard-fabric | 3 / `horde,chronicle,mod-content` | total=554 `block=167 block_entity_type=7 creative_mode_tab=2 data_component_type=1 entity_type=19 item=219 loot_condition_type=1 menu=1 particle_type=5 recipe_serializer=1 recipe_type=1 sound_event=87 trigger_type=20 worldgen/structure_processor=5 worldgen/structure_type=18` |
| streams-reflowing | 2 / `streams,mod-content` | total=8 `worldgen/feature=8` |
| prefab | 1 / `mod-content` | total=150 `block=45 block_entity_type=1 creative_mode_tab=1 item=102 sound_event=1` |
| friends-and-foes | 1 / `mod-content` | total=39 `activity=9 block=23 trigger_type=3 worldgen/structure_processor=4` |
| decocraft | 1 / `mod-content` | total=39 `block_entity_type=6 creative_mode_tab=21 entity_type=1 item=2 menu=3 particle_type=5 sound_event=1` |
| roadweaver | 2 / `roadweaver,mod-content` | total=6 `worldgen/feature=2 worldgen/structure_piece=1 worldgen/structure_type=3` |
| roguelikedungeons | 2 / `roguelike,mod-content` | total=1 `game_rule=1` |

`callback=real-fabric` 表示 `ModContentBridge` 派发的是真实 Fabric `CommandRegistrationCallback.EVENT`
（`ArrayBackedEvent` invoker → 真实 Brigadier dispatcher）；`levels-seeded=5 permissions-seeded=5` 是命令 `requires`
权限播种（`Commands.LEVEL_*`/`Permissions.COMMANDS_*` 非 null 后命令根才会进树）。6 根 init 的 `command-bridge`
均为 `status=fired`；`friends` 也 fired（但只有 `mod-content`，因为根 init 失败没有注册 mod 命令）。

### 9.4.2 `/mod-content [kind]`（真实 Java 注册表清单）

- 首行：`Mod content registered in Java registry (real Registry.register data):`
- 分组：`  <kind> (<N>):`（kind 可以是 `worldgen/feature` 这类带 `/` 的）；每条：`    <ns:path> [<registryId>] java-registry-only: <world boundary>`；
  尾部 `  tags (TagKey.create): <n> (tag membership/loading is not implemented)`；每 kind 最多显示 24 条 + `... N more`。
- 各根实测（`/mod-content` 全量；显示条数受 24/kind 上限；完整计数见 §9.4.1 的 `[mod] content` 行）：

| 根 | banner | 显示分组（条数） | 例子 |
| --- | --- | --- | --- |
| graveyard | ✅ | block(167)、block_entity_type(7)、creative_mode_tab(2)、data_component_type(1)、entity_type(19)、item(219)、sound_event(87)、trigger_type(20)、…（完整 kind 见 `[mod] content`） | `graveyard:tg_rooted_dirt [minecraft:block] java-registry-only: C++ block registry (1166 vanilla blocks) not dynamically extended; world placement not available`；`graveyard:altar`、`graveyard:bone_dagger`、`graveyard:ghoul` 均在列 |
| streams-reflowing | ✅ | `worldgen/feature (8)` | `streamsreflowing:river_carver [minecraft:worldgen/feature] java-registry-only: no C++ world/client table for this registry`；**无 block 组** |
| prefab | ✅ | block(45)、block_entity_type(1)、creative_mode_tab(1)、item(102)、sound_event(1) | `prefab:block_compressed_stone [minecraft:block] …`；`prefab:item_*` 102 条 |
| friends-and-foes | ✅ | activity(9)、block(23)、trigger_type(3) | `friendsandfoes:barnacle_hide [minecraft:activity] …`；blocks 23 条（根 init 失败前已注册） |
| decocraft | ✅ | block_entity_type(6)、creative_mode_tab(21)、entity_type(1)、item(2)、menu(3)、particle_type(5)、sound_event(1) | `decocraft:decocraft [minecraft:block_entity_type] …`；**无 block 组、item 仅 2 条（非目标 id）** |
| roadweaver | ✅ | `worldgen/feature (2)`、`worldgen/structure_piece (1)`、`worldgen/structure_type (3)` | `roadweaver:road_feature [minecraft:worldgen/feature] …` |
| roguelikedungeons | ✅ | `game_rule (1)` | `roguelike:roguelike_dungeons_generate [minecraft:game_rule] …` |

- `kind` 过滤：`/mod-content block`（graveyard）→ 仅 `block (167)` 组 + 24 条示例 + `... 143 more` + tags 行；banner 同样出现。
- 对照组（bogus/原版）不变：`/setblock 11 100 11 bogus_control:block`→`Unknown block type 'bogus_control:block'`；
  `/give HeavyProbe bogus_control:item`→`Unknown item: bogus_control:item`；`/summon bogus_control:entity`→`Unknown entity type: bogus_control:entity`；
  `/setblock 10 100 10 stone`→`Changed the block at 10, 100, 10`+`0x08`；`/give HeavyProbe stone 1`→`Gave 1 stone to HeavyProbe`；
  `/summon zombie 20 100 16`→`Summoned new zombie … (network entity id N)`+`0x01`。

### 9.4.3 三态回执（`/setblock` / `/give` / `/summon`）

- **Java-only 回执（命中 Java 注册表，世界层拒绝）**：`The <setblock|give|summon> target '<id>' is registered by mod in
  the Java registry (<registryId>, kind=<kind>), but the world layer is vanilla-only (C++ static tables are not dynamically
  extended); cannot place/give/summon it. java-registry-only: .` —— 探针按 `registered by mod in the Java registry` +
  `cannot …` 判 `java_only`；**不产生** `0x08`/`0x01`。
  - graveyard：`graveyard:altar`/`acacia_coffin`、`bone_dagger`/`ghoul_spawn_egg`、`ghoul`/`reaper` → 6/6 `java_only`；
  - prefab：`block_boundary`/`block_compressed_stone`、`item_bulldozer` → `java_only`；
  - friends-and-foes：`buttercup`/`copper_button` → `java_only`（items/entities 未注册）。
- **Unknown 回执（不在 Java 注册表 / 未注册）**：`Unknown block type` / `Unknown item` / `Unknown entity type`：
  - `streamsreflowing:stream`（streams）；`prefab:item_basic_structure`（prefab）；`decocraft:000_dpop_razz`/`001_dpop_profmobius` 的 block 与 item（decocraft）；
  - `friendsandfoes:crab_claw`/`copper_golem_spawn_egg`、`friendsandfoes:copper_golem`/`penguin`（friends）。
- **usable 回执**：本轮**没有任何 mod 方块/物品/实体**达到 usable（0x08/0x01 为 0）；唯一 usable 是命令闭环
  （roguelike `/roguelike config reload`）。这与"世界层仅原版"一致，不宣称可玩。

### 9.4.4 命令表 / `0x10` / `/help`

| 根 | 0x10 字节 | 目标令牌（`expected_mod_token_visible`） | `/help` 计数 | `/help` 中出现的 mod 命令 |
| --- | --- | --- | --- | --- |
| graveyard | 2733 | `chronicle=True, horde=True` | 86 | chronicle, horde（+mod-content） |
| streams-reflowing | 2710 | `streams=True` | 85 | streams |
| prefab | 2687 | —（无 mod 命令） | 84 | —（仅 +mod-content） |
| friends-and-foes | 2687 | — | 84 | —（仅 +mod-content） |
| decocraft | 2687 | — | 84 | — |
| roadweaver | 2713 | `roadweaver=True` | 85 | roadweaver |
| roguelikedungeons | 2712 | `roguelike=True` | 85 | roguelike |

round1 基线 `/help=83`、0x10=2660B、无 mod 令牌；round2 = 83 + 已注册 mod 命令 + `mod-content`（graveyard 83+2+1=86；
streams/roadweaver/roguelike 83+1+1=85；prefab/friends/decocraft 83+1=84）。`0x10` 与 `/help` 同源（`SimpleCommandMap`），
说明命令既进树又可执行；`ModContentBridge` 在首名玩家进服前完成注册。

### 9.4.5 `0x07` / `0x0D`（native 未改，仍为原版）

7 根全部：`Registry Data(0x07)` = 23 个动态注册表 / 371 条，`namespaces={'minecraft':371}`、non_minecraft=0、
mod 条目=0；`Update Tags(0x0D)` = 29,649 字节、`minecraft` 令牌 613、mod 令牌 0。与 round1 完全一致——
这是**预期的真实缺口**（`native/src/net/config_state.cpp` 仍从 C++ 生成表编码，Java 注册表无注入点；需 native 扩展）。

## 9.5 期望 vs 实际（逐项）

| 期望（heavy-content round3 / round1 §6.1） | bridge-final 实际 | 结论 |
| --- | --- | --- |
| 真实 `CommandRegistrationCallback` 派发 | 6 根 init 的 `[mod] command-bridge status=fired callback=real-fabric …`（friends 也 fired，仅 mod-content） | ✅ |
| `roguelikedungeons`：`/roguelike config reload` → `Configurations reloaded`；0x10 `roguelike=True` | 回执 `Configurations reloaded`；令牌 `roguelike=True`；`/help` 含 roguelike | ✅ **usable**（本轮唯一真可用闭环） |
| `graveyard`：0x10 出现 `chronicle`/`horde`；`/chronicle reset` 明确失败、不伪造 | 令牌 `chronicle/horde=True`；`/chronicle reset`→`Command failed: UnsupportedOperationException: … ServerPlayer#level() …` | ✅ 已注册 + 明确失败（`registered_failure`） |
| `graveyard`：`/horde trigger` | 先 `Spawned a graveyard horde.` 再 `Command failed: NullPointerException: … class_3218.method_8409() …` | ⚠️ **部分成功 + 失败**：`registered_failure` + `partial_success=true`；不判 clean usable（探针已修正 round3 前口径） |
| `roadweaver`：树出现 `roadweaver`；执行需 server，预期明确失败 | 令牌 `roadweaver=True`；`/roadweaver mapaccess info`→`command.roadweaver.mapaccess.info.mode \| …allowed.none`（真实 handler 执行到 `sendSuccess(translatable)`；翻译表未加载 → 原始键；无失败标记） | ✅ 命令已注册并执行；探针归 `registered_other`（非 Unknown；`expect_met=True`） |
| `streams`：树出现 `streams`；`/streams reflow cancel` | 令牌 `streams=True`；回执 `No reflow is running.`（真实 handler 正常返回） | ✅ 命令已注册并执行（`registered_other`） |
| `/mod-content [kind]` → banner + 真实条目 | 7/7 根 banner + 分组/条目 + tags 行；graveyard 554、prefab 150、friends 39、decocraft 39、streams 8、roadweaver 6、roguelike 1；`/mod-content block` 过滤生效 | ✅ |
| `/setblock <modblock>` / `/give <moditem>` / `/summon <modentity>` → Java-only 回执（`registered by mod in the Java registry` + `cannot place/give/summon`） | graveyard 6/6、prefab blocks 2/2 + `item_bulldozer`、friends blocks 2/2 命中 java-only；`0x08`/`0x01` 均无 | ✅（世界层不可用，诚实边界） |
| `streamsreflowing:stream` Java-only | `Unknown block type`（Java 注册表无 `block` 条目） | ❌ 目标方块未注册（见 §9.7.1） |
| `prefab:item_basic_structure` Java-only | `Unknown item`（150 条里无该 id；`item_bulldozer` 命中） | ❌ 目标 id 不在 Java 注册表（§9.7.2） |
| `decocraft` block/item Java-only | 39 条里无 block 组、item 仅 2 条非目标 id；目标 block/item 均 `Unknown` | ❌ 目标 id 未注册（§9.7.3） |
| `friends-and-foes` 根 init + 命令/内容 | 根仍 FAILED（`tracked_data_handler`）；但 blocks 23 条已注册（`buttercup`/`copper_button` java-only），`/mod-content` 39 条；items/entities 未注册 | ⚠️ 根阻断未解；部分内容 Java 可见（§9.7.4） |
| 模组方块/物品/实体"真正可用" | 0 个；`0x07/0x0D` 无 mod 命名空间 | ❌ 真实缺口（native/协议/客户端；下一轮） |
| 旧基线不回归 | 进服 7/7、原版 `/setblock`+0x08、`/give`、`/summon`+0x01、`/stop` exit 0、无崩溃 | ✅ |

## 9.6 与 round1 基线对比

| 维度 | round1 final（tree 02:42:08 / classes 02:40:16，**无桥**） | round2 bridge-final（tree 03:43:19 / classes 13:03:19，**有桥**） |
| --- | --- | --- |
| 根 init | 6/7（friends FAILED） | 6/7（friends FAILED，同因） |
| 进服 | 7/7 | 7/7 |
| mod 命令注册 | 0/5，全部 `Unknown command`；`0x10` 无 mod 令牌；`/help=83` | **5/5 全部注册**（graveyard 2、streams 1、roadweaver 1、roguelike 1）并进 `0x10` + `/help`；`/help=84–86` |
| mod 命令执行 | 无 | 1 usable（`Configurations reloaded`）；2 明确失败（`/chronicle reset` UOE；`/horde trigger` 部分成功+NPE）；2 handler 正常返回（`/streams reflow cancel`、`/roadweaver mapaccess info`） |
| `/mod-content` | `Unknown command` | 7/7 可用；真实 Java 注册表清单（554/150/39/39/8/6/1 条） |
| `/setblock|/give|/summon` mod id | 全部 `Unknown …` | **三态**：java_only（graveyard 6/6、prefab 3/4、friends blocks 2/2）/ `Unknown`（streams block、prefab item_basic_structure、decocraft 目标 block/item、friends items/entities）/ usable 仍 0 |
| `content_state` | 7 根 `none` | usable 1（roguelike）、java_only 5、none 0；`bridge_ok` 3 ok / 3 incomplete / 1 root_failed |
| `0x07` Registry Data | 23/371 仅 minecraft | 同（23/371，0 mod 条目）——native 未改，预期缺口 |
| `0x0D` Update Tags | 29,649 B / 613 minecraft / 0 mod | 同 |
| 世界层 mod 方块/物品/实体 | 不可用 | **仍不可用**（无 `0x08`/`0x01`/物品入库；`content.mod_*_visible` 仍 false） |
| 进服/host | 7/7 exit 0；峰值 197–247 MiB | 7/7 exit 0；峰值 201–253 MiB；无回归 |

## 9.7 如实解释：streams / prefab / decocraft 的 `bridge incomplete` 与 friends 根失败

> 这三个根的 `bridge_ok=false` 都**不是**命令桥派发失败（`command-bridge status=fired`、`/mod-content` banner 均成立），
> 而是探针的"真实目标 id"在 Java 注册表里**不存在**（或注册路径未执行），因此 `*_recognized` 检查失败。探针保留
> 两种事实：`bridge_ok=false`（目标内容未全部识别）与 `content_state=java_only`（桥/注册表本身已生效）。

### 9.7.1 `streams-reflowing`：`streamsreflowing:stream` 不在 Java 注册表（无 block 组）

- `host.log`：`[mod] command-bridge status=fired … commands=2 labels=streams,mod-content`；`[mod] content total=8 worldgen/feature=8`。
- `/mod-content`：banner + `worldgen/feature (8):`（`streamsreflowing:river_carver`、`stream_vegetation`、`snow_cleanup` … 8 条）；
  **没有 `block` 组**。`/setblock 12 100 11 streamsreflowing:stream` → `Unknown block type 'streamsreflowing:stream'`。
- 解释：该方块由 streams 在运行期某路径（heavy-content round3 §4.1：`streamsreflowing:…SourceGivenToAuthorizedOnly_005` 的
  `Registry.register(BuiltInRegistries.BLOCK, …)`）动态注册；在本快照的 `onInitialize` 阶段只登记了 8 条 `worldgen/feature`，
  未执行到 block 注册，因此 Java 表无 `streamsreflowing:stream` → 按"未注册"处理正确（`blocks_recognized=false` → bridge incomplete）。
- 桥本身有效：命令树 `streams=True`、`/help` 含 `streams`、`/streams reflow cancel` → `No reflow is running.`、`/mod-content` 可用。

### 9.7.2 `prefab`：`prefab:item_basic_structure` 不在 150 条登记里（目标 id 不一致）

- `/mod-content`：`block (45)`、`block_entity_type (1)`、`creative_mode_tab (1)`、`item (102)`、`sound_event (1)`（total=150）。
- 目标探测：`prefab:block_boundary`、`prefab:block_compressed_stone`、`prefab:item_bulldozer` → java-only（命中）；
  `prefab:item_basic_structure` → `Unknown item`（102 条 item 里无此 id）。`bridge_ok=false` 仅因 `items_recognized` 1/2。
- 解释：目标 id 来自 jar 的 `item.prefab.item_basic_structure` 语言键；其真实注册名在本运行时注册路径下不同/未注册
  （`item_bulldozer` 证明了桥与 item 注册本身工作）。属"目标 id 选取 vs 实际注册表"差异，不是桥故障；下一轮可把探测 id
  换成 `/mod-content item` 实际列出的 id，或修 prefab 的该 item 注册路径。

### 9.7.3 `decocraft`：目标 block/item id 未注册（`ModuleBlocks` 动态注册未执行/失败）

- `/mod-content`：`block_entity_type (6)`、`creative_mode_tab (21)`、`entity_type (1)`、`item (2)`、`menu (3)`、`particle_type (5)`、
  `sound_event (1)`（total=39）；**无 `block` 组**，`item` 仅 2 条且不是目标 id。
- 目标探测：`decocraft:000_dpop_razz`、`decocraft:001_dpop_profmobius` 的 block 与 item 全部 `Unknown`。
- 解释：decocraft 的 3,502 个装饰方块由 `ModuleBlocks` 动态注册；在本快照的 init 路径中未执行/未成功（`[mod] content` 里
  block=0），因此目标 id 不在 Java 表 → 按"未注册"处理；`/mod-content` 与 `command-bridge` 正常（只注册了 `mod-content`），
  `content_state=java_only` 来自 banner/39 条注册内容；`bridge_ok=false` 因 `blocks_recognized`、`items_recognized` 均失败。

### 9.7.4 `friends-and-foes`：根仍 FAILED，但失败前已部分注册 39 条（blocks 23）

- 根失败链（与 round1 相同，未回归/未修复）：`fabric-registry-sync-v0` 的 `VarInt#getByteSize` UOE →
  `fabric-object-builder-api-v1` 依赖失败 → `FabricTrackedDataRegistry.register` 时
  `IllegalArgumentException: Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`；`failed=8`。
- 但 `onInitialize` 在抛异常前已完成部分 `Registry.register`：`/mod-content` 39 条（activity 9、block 23、trigger_type 3、
  worldgen/structure_processor 4）；`buttercup`/`copper_button` → java-only；items/entities 未注册 → Unknown；
  command-bridge 仍 fired（`commands=1 labels=mod-content`）；`/help=84`。`bridge_status=root_failed`、`content_state=java_only`。
- 结论：friends 的根阻断（`VarInt#getByteSize`/`tracked_data_handler`）仍是未解项；进服与 `/mod-content`/部分方块识别可用是
  "失败前已落表"的诚实结果，不当作 friends 可玩。

### 9.7.5 其它如实记录

- `content.mod_*_visible` 在 round2 仍全部 false（graveyard/prefab/friends 的 java-only 只让 `recognized` 通过）——这是
  "世界层仅原版"的诚实反映，不是探针把 java-only 当成功。
- `/roadweaver mapaccess info` 回执为翻译键原文（`command.roadweaver.mapaccess.info.*`），非失败；翻译表未加载是
  `Component.translatable` 的资源层缺口，不是命令桥故障。
- `/horde trigger` 部分成功 + NPE：`Spawned a graveyard horde.` 先发出（`sendSuccess` 真实），随后
  `Command failed: NullPointerException: Cannot invoke "net.minecraft.class_3218.method_8409()" because … class_2168.method_9225() is null`
  （无真实 `ServerLevel`）——如实暴露，不判 usable。
- 7 个 `fabric-*` 模块 FAILED（registry-sync-v0、object-builder-api-v1、data-attachment-api-v1、recipe-api-v1、
  data-generation-api-v1、screen-handler-api-v1、convention-tags-v1）与 `fabric-api surface=42 … lifecycle-fired=0` 同 round1 不变；
  `roadweaver` 内嵌 architectury 缺 `class_1132` 仍 FAILED（根仍 init）。
- shutdown 的良性 `[mod] ERROR 清理嵌套 jar 缓存失败`（Windows 锁）同 round1；exit 0、无崩溃标记。

## 9.8 诚实边界（round2 可宣称 / 不可宣称）

**可以宣称（实测）**
- 真实 Fabric `CommandRegistrationCallback` 已派发；已 init 根的模组命令进入进程命令表、`0x10` 命令树与 `/help`，并可经协议
  `/` 命令执行：`/roguelike config reload` 真实返回 `Configurations reloaded`；`/streams reflow cancel` → `No reflow is running.`；
  `/roadweaver mapaccess info` 真实进入 handler（翻译键未加载）；`/chronicle reset`、`/horde trigger` 真实进入 handler 后明确失败/部分失败。
- 模组 `Registry.register` 结果在 Java 注册表真实登记，`/mod-content [kind]` 可列出（graveyard 554、prefab 150、friends 39、
  decocraft 39、streams 8、roadweaver 6、roguelike 1；显示上限 24/kind）。
- `/setblock`/`/give`/`/summon` 能区分三态：未注册（`Unknown …`）/ Java 已注册但世界层不可用（`registered by mod in the Java registry … cannot place/give/summon`）/ 真可用（本轮 0 个 mod 方块/物品/实体）。

**不可宣称**
- 模组方块/物品/实体**可放置/给予/生成**：C++ 表（blocks 1166/29671、items 1505、mob types 157）与 0x07/0x0D 仍是原版；
  客户端也无模组内容定义；`content_visible_in_runtime` 仅 roguelike 因命令闭环为 true，不是世界层可用。
- `friends-and-foes` 可 init/可玩（根仍 FAILED）；`streamsreflowing:stream`、`decocraft` 方块/物品、`prefab:item_basic_structure` 已注册（它们仍 Unknown）。
- `/chronicle`、`/horde`、`/roadweaver` server 相关命令的完整业务（缺 `ServerPlayer`/`ServerLevel`/`MinecraftServer`；翻译表未加载）。
- 模组 worldgen/结构/地牢/生物 AI/客户端渲染（C++ 世界仍原版生成）；模组动态注册表/标签进 `0x07/0x0D`（native 未改）。

## 9.9 复现与证据索引（round2）

```bash
# 最终一致快照（tree 03:43:19 / classes 13:03:19）：需 host heavy-r5 + shadow tree + rt 含桥
python -B tools/server-bench/heavy_join_probe.py --all
# 单根（--out-name 用于并行/单独归档；不要与 --all 同用，否则 7 根写入同一目录）
python -B tools/server-bench/heavy_join_probe.py --slug roguelikedungeons --out-name r3f-roguelikedungeons
python -B tools/server-bench/heavy_join_probe.py --slug the-graveyard-fabric --out-name r3f-the-graveyard-fabric
# 快照一致性批量脚本（等待 tree/classes 连续 8s 不变；归档到 build/heavy-join/round2/<label>/）
python -u -B build/tmp/hj_batch.py bridge-final          # 可加 HJ_FORCE=1 强制重跑
python -u -B build/tmp/hj_batch.py pre-merge             # 无桥基线（需先把 rt/tree 回到无桥快照）
```

| 路径 | 内容 |
| --- | --- |
| `build/heavy-join/round2/bridge-final/<slug>/{result.json,host.log,wire.json}` | **round2 最终一致快照** 7 根完整证据（`probe_version=round2`；`host.snapshot`={host 01:44:01, tree 03:43:19, classes 13:03:19}）。**原始 console stdout 未归档**：13:05 后的强制重试覆盖了 `<slug>-probe.log` 并追新构建（被停止）；逐项 PASS/FAIL 与回执在 `result.json` 的 `checks`/`evidence`，汇总行在 `batch-bridge-final.log`；重试日志在 `round2/late-rerun-logs/`（**未用于任何结论**） |
| `build/heavy-join/round2/pre-merge/` + `pre-merge.json` | round2 无桥基线（tree 02:45:38 / classes 02:48:00），用于证明断言不假阳性 |
| `build/heavy-join/round2/{snapshot-pre-merge,snapshot-bridge-final,bridge-final,pre-merge}.json`、`round2/README.md` | 快照元数据（host/tree/classes mtime、HEAD/status/diffstat、probe sha256、归档说明） |
| `build/heavy-join/round2/late-rerun-logs/`、`_smoke-graveyard/` | 13:05–13:08 追新重试日志（未用于结论）；13:01:11 构建的 smoke 运行（桥可用性预检） |
| `build/heavy-join/round2/batch-{pre-merge,bridge-final}.log` | 批量运行/重试/归档日志 |
| `build/heavy-join/<slug>/` | 与 `bridge-final` 同一份（canonical 输出路径） |
| `build/heavy-join/r3f-*`、`r3final-graveyard`、`r3c-graveyard` | heavy-content 并行验证的中间快照（tree 03:14/03:23，classes 03:19/03:24）；结论与 `bridge-final` 一致（graveyard/roadweaver/roguelike bridge ok；streams/prefab/decocraft java_only+incomplete；rguelike `Configurations reloaded`） |
| `docs/audits/2026-12-15-heavy-content-round3.md` | 桥实现与并行证据（`[mod] command-bridge`/`/mod-content`/三态回执设计/已知现象） |
| `tools/server-bench/heavy_join_probe.py` | round2 断言实现（`probe_version=round2`；旧基线检查保留） |

## 9.10 结论与下一轮清单

**结论**：round2 验证了 heavy-content 的内容/命令桥在真实进服链路中**确实生效**：
- 命令：真实 Fabric `CommandRegistrationCallback` → 命令表/`0x10`/`/help` → 协议命令可执行；`roguelikedungeons`
  达成唯一完整闭环（`/roguelike config reload` → `Configurations reloaded`）；graveyard/roadweaver/streams 命令注册成功，
  进入 handler 后按真实能力明确失败或部分执行（不伪造）。
- 内容：Java 注册表可列举（`/mod-content`，7/7 根；554/150/39/39/8/6/1 条）；`/setblock|give|summon` 三态回执区分
  Unknown 与 Java-only；本轮 **0 个 mod 方块/物品/实体真可用**。
- `bridge_ok`：3 ok（graveyard、roadweaver、roguelike）/ 3 incomplete（streams、prefab、decocraft——目标 id 未进 Java 注册表，
  非桥派发失败）/ 1 root_failed（friends，`tracked_data_handler` 未解）。**世界层/协议层仍仅原版**（`0x07/0x0D` 无 mod 命名空间），
  这是下一轮 native 决策项，不是本轮桥能覆盖的范围。

**下一轮清单（按收益）**
1. **世界层最小真实扩展（需 lead/native 决策）**：C++ 动态 block state 分配/item/entity 表；`0x07`/`0x0D` 注入 mod 动态注册表/tag
   （客户端资源匹配另议）。在此之前保持三态回执为诚实终态，不宣称可玩。
2. **streams `streamsreflowing:stream`**：定位其动态 `Registry.register(BuiltInRegistries.BLOCK, …)` 路径为何未在 init 执行（本快照
   仅 8 条 worldgen/feature）；或把探针目标换成 `/mod-content` 实际列出的 id 并记录 block 组为 0 的根因。
3. **decocraft `ModuleBlocks`**：为何 init 后 Java 表无 block（0 条）/item 仅 2；prefab `item_basic_structure` 的真实注册名。
4. **friends-and-foes**：`fabric-registry-sync-v0` `VarInt#getByteSize` → `fabric-object-builder-api-v1` `tracked_data_handler`
   （根 init 恢复后才能谈 items/entities 与 mod 命令）；同时注意"失败前已注册 39 条"的清理/确定性。
5. **命令/世界对象**：为 `/chronicle`、`/horde`、`/roadweaver` 等需要 `ServerPlayer`/`ServerLevel`/`MinecraftServer` 的 handler
   提供真实世界壳（或明确记录不支持）；加载翻译表使 `Component.translatable` 回执可读。
6. **桥健壮性**（heavy-content round3 §4）：`SimpleCommandMap` 重建（`/reload`）后重新包装；`/mod-content` 上限/分页；
   事件桥（`ServerWorldEvents`/`UseBlockCallback` 等）与模组事件；`/help`/Tab 补全对 mod 命令的 UI 呈现。
7. **回归**：把 round2 的 `bridge_ok`/三态断言纳入后续轮次门禁；继续保留 round1 的 `0x07/0x0D`/世界层可见性检查，避免把
   "Java-only"误报为"可玩"。
