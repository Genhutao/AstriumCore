# round 136：`/execute if loaded`（真实区块加载查询）+ `/execute if function`（真实函数执行 + 返回值条件）

- 日期：2026-12-29 07:02–08:05 +08:00
- 目标：objective 第 1 项（剩余原版命令 / `/execute` 条件）。round 135 最终报告 §2.5 真缺：`if function/items/loaded/predicate` 报错。本轮补齐 `if loaded` 与 `if function`，复用既有权威 store 区块加载查询与 `CommandFunctions` 数据包函数执行/`/return` 机制；`if items`/`if predicate` 与 `execute store/align/in/on/summon` 保留为剩余缺口。
- 分支/提交：`protocol-393-play-verifier`（父提交 `3a6ee63` B4-115；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 136。

## 0. 结论（先看）

| 项 | 基线（`3a6ee63` B4-115） | **本轮（B4-116）** |
| --- | --- | --- |
| `if loaded` | 不支持（`Unsupported execute condition: loaded`） | **真实支持** `if|unless loaded <x> <y> <z>`：坐标支持绝对/`~` 相对/`^` 局部（需位置源，与 `if block/biome` 同规则）；按 `(x>>4, z>>4)` 查询权威 store 是否已加载（含出生/玩家视距/懒加载/forceload；**不触发加载**）；`y` 不参与判定；加载 → 真，未加载 → 假（`Condition failed: if loaded ...`）；无 store/非 tick 线程/native 未绑定 → 明确 `if loaded: chunk loaded query unavailable ...` 报错 |
| `if function` | 不支持 | **真实支持** `if|unless function <name>`：以当前 `as` 身份 + `at/positioned` 位置上下文（`positionedPlayer` 代理，与 `run` 一致）调用 `CommandFunctions.callFromCommand`；**函数真实 `/return` 成功为真**：`/return 0` → 真、`/return 7` → 真、`/return run function <child>` 透传子结果 → 真；`/return fail` → 假（`unless` 为真）；函数未 `/return`（如仅 `say`）→ 假；未知函数/非法 id/宏行/深度超限 → 明确 `ConditionError`（不伪装 false）；函数副作用真实发生，每个上下文各执行一次 |
| tab 补全 | `if` 条件表无 `loaded/function` | `if`/`unless` 增加 `loaded`、`function`；`if function <prefix>` → `CommandFunctions.listDatapackFunctions(prefix)`（真实数据包函数列表） |
| 原生 API | — | `jvm_host.cpp` 新增 JNI `worldChunkLoaded(II)Z`（**tick 线程**经 `world_data_for_java` 取 store → `mc_store_chunk_is_loaded`，与 `worldBlockData` 同线程/同数据源约定；不触发加载）；`NativeBridge.worldChunkLoaded(cx, cz)`；RegisterNatives 已登记 |
| 自测 | 551/551 | **561/561**（+10：`if function` return 0/return 7/chainer、fail、unless fail、no-return、unknown、usage；`if loaded` needs-position、usage） |
| 命令运行时 | command_probe 563 | **command_probe 571/571**（+8：`execute.if.loaded.*`：`~ ~ ~` 相对、绝对已加载、远区未加载、`unless` 远区、`/forceload add -8 -8`、`if loaded -120 100 -120` 命中、`/forceload remove`、usage）——真实 host + `/forceload` 联动 |
| 回归 | r205 33/33；heavy r206 13/13 | **runner r207 33/33 PASS**（`07:08–07:26:34`；worldgen 160/160、command 571、selftest 561、container 68/68、mob 16/16、worldsim PASS、redstone 26、worldtime 24、harvest 44、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 672）；**heavy r208 13/13 首跑全绿**（`07:26–07:56:33`，B4-116 二进制，`failed=[]`；graveyard `drops=[1114,1549]`；fillbiome/重启持久化全真） |

**诚实边界**：① `if loaded` 的“已加载”= 权威 store 中已装载（`mc_store_chunk_is_loaded`）；本运行时 store **无卸载机制**（已加载区块驻留至 4096 上限），因此 `/forceload remove` 后区块仍为已加载（`if loaded` 仍真）——与 forceload 文档一致，不伪造卸载；② `if function` 无 `store result/success`（整个 `execute store` 未支持），函数返回值不落变量，仅作条件；③ `return run <普通命令失败>` 在 `ReturnCommand` 中记为 `failed=false, value=0` → `if function` 为真（沿用运行时既有 `return run` 语义，如实记录）；④ `if function` 每上下文执行一次（多上下文时多次执行，副作用重复）；⑤ 函数仍仅来自数据包（`<world>/datapacks` 或 `mcchajian.datapacks.dir`），不支持宏参数/`with`；⑥ `if items`、`if predicate`、`execute store/align/in/on/summon` 仍未支持；⑦ `if loaded` 仅 overworld/单世界（与既有世界模型一致）；⑧ `if loaded` 任意 y 均按区块判定（不检查 y 范围）。

## 1. 实现

### 1.1 原生 / JNI / NativeBridge（`native/src/host/jvm_host.cpp`、`NativeBridge.java`）

- `jvm_host.cpp`：
  ```cpp
  jboolean JNICALL mc_jni_worldChunkLoaded(JNIEnv* env, jclass, jint cx, jint cz) {
      MC_JNI_GUARD_BEGIN
      HostWorldData* const wd = world_data_for_java(env, "worldChunkLoaded(int,int)");
      if (wd == nullptr || wd->store == nullptr) return JNI_FALSE;
      return mc_store_chunk_is_loaded(wd->store, static_cast<int>(cx), static_cast<int>(cz)) > 0
                 ? JNI_TRUE : JNI_FALSE;
      MC_JNI_GUARD_END(env, "mc_jni_worldChunkLoaded", JNI_FALSE)
  }
  ```
  `mc_store_chunk_is_loaded` 为既有 `store.h`/本地 extern 声明；与 `worldBlockData`（round 134）同用 `world_data_for_java`（tick 线程 + 权威 store）。RegisterNatives 主表新增 `worldChunkLoaded (II)Z`。
- `NativeBridge.worldChunkLoaded(int cx, int cz)`：`boolean`；不触发加载；无 store/非 tick 线程时由 `world_data_for_java` 抛错（Java 侧条件捕获转 `ConditionError`）。

### 1.2 `ExecuteCommand.java`

- 导入 `CommandFunctions`。
- `parseCondition` 新增：
  - `case "loaded"`：`p + 4` 检查（`<x> <y> <z>`）；`test`：`requireLocation(src, ctx, "if loaded")` → `resolvePosition`（绝对/`~`/`^`）→ `NativeBridge.worldChunkLoaded(pos.getBlockX() >> 4, pos.getBlockZ() >> 4)`；`LinkageError | RuntimeException` → `ConditionError("if loaded: chunk loaded query unavailable (requires a running host with store data): ...")`；`describe() = "loaded <x> <y> <z>"`。
  - `case "function"`：`p + 1` 检查（`<name>`）；`test`：按当前上下文选有效 sender（无 `as` 且无位置上下文 → 原 sender；有 `as` 无 `at/positioned` → `ctx.base`；否则 `positionedPlayer(ctx)` 代理），`CommandFunctions.callFromCommand(effective, fn)`；`IllegalArgumentException | IllegalStateException` → `ConditionError(ex.getMessage())`；返回 `result.returned() && !result.failed()`；`describe() = "function <name>"`。
- `tabComplete`：`if`/`unless` 条件列表补 `loaded`、`function`；`previous == "function"` → `CommandFunctions.listDatapackFunctions(args[args.length - 1])`。
- javadoc：条件列表、`loaded`/`function` 语义、诚实边界（无 store 返回值；`if function` 副作用；剩余 `if items/if predicate`、`store/...`）。

## 2. 验证

### 2.1 自测（独立 JVM，真实临时数据包 + 真实 CommandFunctions；`07:06`）
- `CommandExecutionSelfTest`：**561/561 PASS**（旧 551；+10）：
  - 新增测试函数（`data/r19test/function/`）：`cond_ok` = `return 0`；`cond_fail` = `return fail`；`cond_none` = `say r19test-if-func-none`（无 return）；
  - `execute.if function return 0 -> inner runs`（`/execute if function r19test:cond_ok run tps` → TPS；证明 return 0 亦为真）；
  - `execute.if function returner (return 7) -> inner runs`（既有 `returner`：`say` + `return 7` + 不可达 `say`）；
  - `execute.if function chainer (return run function) -> inner runs`（`return run function r19test:returner` 透传 7）；
  - `execute.if function fail -> condition failed`（`Condition failed: if function r19test:cond_fail`）；
  - `execute.unless function fail -> inner runs`；
  - `execute.if function no-return -> condition failed`（`Condition failed: if function r19test:cond_none`）；
  - `execute.if function unknown explicit`（`Unknown function: r19test:nope`）；
  - `execute.if function usage`（`Usage: if|unless function <name>`）；
  - `execute.if loaded needs position`（`/execute if loaded 0 100 0 run tps` → `requires a position source`）；
  - `execute.if loaded usage`（`Usage: if|unless loaded <x> <y> <z>`）。

### 2.2 命令运行时（`command_probe.py`，真实 host + `/forceload` 联动；`07:06:53–07:08:01`）
- **571/571 PASS**（旧 563；+8）：
  - `execute.if.loaded.relative`：`/execute if loaded ~ ~ ~ run data get block 20 100 20 x` → 玩家出生区块已加载，内层输出 `20, 100, 20 has the following block data: 20`；
  - `execute.if.loaded.abs_loaded`：`/execute if loaded 20 100 20 run ...` → chunk (1,0)（chest 放置处）已加载 → 内层执行；
  - `execute.if.loaded.far_unloaded`：`/execute if loaded 1000000 64 1000000 run ...` → chunk (62500,62500) 未加载 → `Condition failed: if loaded 1000000 64 1000000`；
  - `execute.unless.loaded.far`：`unless` 取反 → 内层执行；
  - `execute.if.loaded.forceload_add`：`/forceload add -8 -8` → `Force-loaded chunk (-8, -8)`；
  - `execute.if.loaded.forceload_hit`：`/execute if loaded -120 100 -120 run ...` → block (-120,-120) → chunk (-8,-8) 已由 forceload 加载 → 内层执行；
  - `execute.if.loaded.forceload_remove`：`/forceload remove -8 -8` → `Removed force-load for chunk (-8, -8)`；
  - `execute.if.loaded.usage`：`/execute if loaded 1 2` → `Usage: if|unless loaded <x> <y> <z>`。
  - 说明：`/forceload remove` 后 store 不卸载（既有边界，见 §0），故未断言 remove 后为假；`-8,-8` 在 4b 已证明初始未加载（`fill -120 100 -120` 被拒）。

### 2.3 调试记录
- 本轮一次通过：native 增量重建 `jvm_host.cpp`（host.exe `07:06`）、Java 构建、自测 561/561、command_probe 571/571；无返工。

## 3. 改动文件

- `native/src/host/jvm_host.cpp`（JNI `worldChunkLoaded` + 注册表）
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`（`worldChunkLoaded`）
- `java/rt/src/com/mcchajian/rt/command/builtin/ExecuteCommand.java`（`if loaded`/`if function` + tab + javadoc）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+10、3 个测试函数）
- `tools/server-bench/command_probe.py`（+8 `execute.if.loaded.*`）
- 本审计、最终报告
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。

## 4. 回归

- **runner r207（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r208**：见 §4.1。
- 部署：B4-116 native（host.exe `07:06` 重建；bridge 未变）已复制到 `build/lite-host/heavy-r5/final/` 后再跑 runner/heavy。

### 4.1 重型 `--all`（round 136）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-116 二进制已于 `07:08` 部署到 `build/lite-host/heavy-r5/final/`；`07:26–07:56:33`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r208-evidence/join-r208-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 112.1s、artifacts 125.0s、farmers-delight 111.4s、magic-vibe 108.9s、graveyard 159.3s（`dropped_item_ids=[1114,1549]`，未触发 `loot_retry`）、streams-reflowing 107.4s（wire_only）、prefab 109.4s、friends-and-foes 125.1s、decocraft 131.7s、roadweaver 112.6s（wire_only）、roguelikedungeons 112.5s、big-globe 240.2s（`forest_ok/pyramid_ok` 均 true）、fish-of-thieves 233.0s（`forest_ok/pyramid_ok` 均 true）；均 `root_init=true join=true`。
- 全部 slug 的 `server.fillbiome_command`、`server.data_command`、重启持久化（big-globe/decocraft/fish）保持全真；`tick_control`/`perf_report`/`jfr_recording` 均 PASS。

### 4.2 runner r207（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r207 --log build/tmp/lead17/rel-r207`（`07:08–07:26:34`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **561/561**、rel-crafting 15、rel-container 68/68、rel-command **571/571**（含 8 项 `execute.if.loaded.*` + 15 项 `execute.if.data.*`）、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 672**。
- 证据：`build/tmp/lead17/r207-evidence/`（`runrel-full-r207.log`、`rel-r207/` 日志、`rel-r207-results/`、`selftest-r207a.log`）。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `3a6ee63` B4-115）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `/execute if items`（复用 `/item` 槽位映射与物品标签，补 `if items entity|block <slot> <predicate>`）② `/locate structure`（结构站点）③ 容器长尾（grindstone/loom/cartography/beacon/crafter/ender chest）④ `keepInventory`（需死亡掉落/经验惩罚模型）⑤ `/place feature`；更新最终差距报告（`if loaded`/`if function` 闭合，剩余 `if items/if predicate` 与 `store/align/in/on/summon`）。
