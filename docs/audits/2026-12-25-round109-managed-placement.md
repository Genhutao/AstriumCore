# 第 147 轮（round 109）：托管容器放置稳健性加固（就绪延迟/commit 重试/诊断日志）+ `managed_early_probe` 9/9；一体 runner 20/20

- 日期：2026-12-25（12:13–13:20 +08:00）
- 目标：承接 round 108 两个实证发现——① 首跑 runner 中 `rel-container` `hopper.placed state=None`；② `managed placement` 失败时**静默回滚**（只发 correction，无 applied/rejected/日志）。本轮在 **host 侧**（Java + native）加固托管放置路径：玩家/背包未就绪时延迟重试（≤40 tick，不派发事件）、事件通过但 commit 失败时延迟重试一次（不重复派发事件）、所有失败阶段诊断日志；新增可确定性验证的测试钩子与 `managed_early_probe.py`（9 项）；并完成一体全量回归。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 109/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 108 基线（`5b29971`） | **round 109（本轮，B4-89）** |
| --- | --- | --- |
| managed 放置失败行为 | 任一步失败 → 仅 `correct_managed_placement`（0x08 纠正）；**无日志、applied/rejected 不计数**；未就绪/commit 瞬态直接丢块 | **未就绪（PlayerRegistry / InventoryBridge）→ 延迟重试**（≤40 tick，不派发事件、不先发 correction；`wait=1` 及每 10 次日志）；**事件已通过但 commit 失败 → 延迟重试一次**（不重复派发事件）；仍失败才 correction + `managed placement FAILED ... stage=stale|cancelled-or-not-ready|commit` |
| 诊断 | 无 | Java `[managed] allow rejected: ...`（player/spectator/interact-cancelled/bukkit-forge cancelled）、`[managed] commit rejected: ...`（inventory/player/mode、slot/held、stack、apply false）、native `managed apply_block rejected: ... status=...`、`managed placement FAILED ...`（含 pos/before/after/entity/item/face/count/seq/stage/state_ok/event_ok/closed/ready_waits/commit_retried） |
| 可验证性 | r148 的失败仅能靠“探针等待 + 0x52 解码”绕过；host 侧无确定性路径 | 测试钩子（仅显式 env）：`MCCHAJIAN_TEST_MANAGED_READY_FALSE=N`（前 N 次就绪检查强制 false）、`MCCHAJIAN_TEST_MANAGED_COMMIT_FALSE_ONCE=1`（首次 commit 强制失败一次）；正常 host 不设 env 时零影响 |
| 新探针 | — | **`managed_early_probe.py` 9/9 PASS**（`12:22:36–12:23:04`）：① 连接后**立即**放 HOPPER → 更新 (0,-59,0)=11111 + hopper GUI(16)；② 就绪延迟 3 次 → `deferred (wait=1/40)`×1 → 落地+GUI、无 FAILED；③ commit 首失败 → `commit returned false` + `commit deferred (retry once)` → 落地+GUI、无 FAILED |
| 回归 | 一体 runner 19/19；heavy 11/13+2 瞬态重试 | **一体 runner 20/20 PASS**（A 9 含 `managed-early` + B 9 REL + worldgen 101 + screen 19，`12:23:17–12:33:23`）；`rel-container` 66/66；heavy **13/13 首跑全清洁**（roguelike diff 25,004、36/36） |

**诚实结论**：round 108 首跑 `hopper.placed state=None` 的**确切失败阶段未能复现**（诊断版 host 上：立即/1.35s 时序各 4 次 + 4 并发×3 批 + 10 CPU 忙循环下 4 并发×3 批均成功；总计 20+ 次全过）；r148 日志证据只表明：`place packets=2 applied=1 rejected=0`、无放置/拒绝日志、`equipment initial_sync` 晚于 bot 早期放置。因此本轮不是“修一个已复现的点”，而是对托管放置**全部失败阶段**做防御性加固（就绪延迟 + commit 重试 + 全阶段日志）并用测试钩子**确定性验证**每条新路径；正常路径行为/事件语义未变（见 §4）。真实失败若再发生，`managed placement FAILED ... stage=...` 与 Java `[managed] ... rejected` 将直接定位。

## 1. 背景：managed placement 路径与 r148 证据

- 容器方块（hopper/chest/barrel/dispenser/brewing stand 等）放置且 `managed_placement_enabled`：`handle_play_use_item_on` 走
  `previewManagedPlacement`（不扣物品预览）→ `enqueue_managed_placement(request)` → **立即 return true（无日志）**；tick 线程 `JvmHost::tick` → `managed_placement_drain`：`state_ok` 检查（store/位置/代次/箱子邻格）→ `decide`=`Bootstrap.allowManagedPlacement`（Bukkit/Forge 事件）→ `commit_managed_item` → Java `InventoryBridge.commitManagedPlacement`（背包锁内复核槽/物品/数量/模式）→ native `applyManagedPlacement` → `mc::containers::apply_block` → 成功才 `publish_managed_block` + Ack +（生存）同步槽；失败仅 `correct_managed_placement`（回 0x08 纠正）。
- r148 首跑失败证据（`build/rel-r148/container/host1.log`）：`place packets=2 applied=1 rejected=0`、`[place] events=2 dispatched=2 cancelled=0`、无 `Use Item On ... place=(0,-59,0) (HOPPER)`、无 `REJECTED`；bot 的 HOPPER creative 与首次 Use 早于 `equipment initial_sync`；随后 `open_window` 因 (0,-59,0) 为空气，把 STONE 放到 (0,-58,0)。同 run 的 `[container-r2] hopper.placed FAIL state=None`。
- 复现尝试（诊断版 host）：
  - 立即放置（connect 后 0.002s）：4/4 成功；
  - r148 时序（connect→sleep1.0→creative→sleep0.35→use）：4/4 成功；
  - 4 并发 × 3 批：12/12 成功；
  - 10 CPU 忙循环 + 4 并发 × 3 批：12/12 成功；
  - 结论：竞态窗口极窄/依赖特定调度；未捕获 `stage`。故加固覆盖所有可能阶段（未就绪、commit 瞬态、真取消/过期）并保留诊断。

## 2. Host 侧改动

### 2.1 Java（`java/rt/src/com/mcchajian/rt/`）

- `Bootstrap.java`：
  - 新增 `private static boolean managedPlacementReady(int entityId)`：`PlayerRegistry.get(entityId) != null && InventoryBridge.inventoryOf(entityId) != null`。
  - `allowManagedPlacement` 拒绝分支加 stdout 诊断：`[managed] allow rejected: player=null|present mode=... entity=...`、`... interact-event-cancelled ...`、`... bukkit/forge cancelled (cancelled=... canBuild=... forge=...) ...`。正常通过路径无输出。
- `InventoryBridge.java`：
  - `commitManagedPlacement` 各拒绝分支加 `[managed] commit rejected: ...`（inventory/player/token/mode；slot/held 变化；stack 数量/itemId 不匹配；`applyManagedPlacement false`）。
  - 测试钩子：`MCCHAJIAN_TEST_MANAGED_COMMIT_FALSE_ONCE=1` 时首次 commit 在 stack 校验后、apply 前打印 `[managed] test hook: simulated commit failure once` 并返回 false（静态 used 标记仅生效一次）。
- 无行为变化：`managedPlacementReady` 只读；诊断只在拒绝路径；测试钩子默认关。

### 2.2 Native（`native/src/net/acceptor.{h,cpp}`、`native/src/host/jvm_host.{h,cpp}`）

- `ManagedPlacement` 新增 `int ready_waits = 0; bool commit_retried = false;`。
- 新回调类型 `using ManagedReadyDecision = bool (*)(void*, int);`；`managed_placement_drain(decide, decide_break, after_break, ready, context)`（唯一调用点 `JvmHost::tick`）。
- `managed_placement_drain` 放置请求（`after != 0`）：
  1. **就绪门**（仅当 `ready != nullptr`）：`!ready(entity)` → `ready_waits < 40` 时重新入队（`managed_placements` 尾部，`managed_placement_queued=true`；不派发事件、不写 store、不发 correction）；`wait=1` 及每 10 次 `log_net_hot("managed placement deferred: player/inventory not ready (wait=%d/40) ...")`；队列已满/被禁用或 40 次耗尽 → `managed placement FAILED: ...` + correction。
  2. 原 `state_ok`/`decide`/`commit` 流程不变；新增 **commit 重试一次**：`event_ok && !committed && !commit_retried` → 置 `commit_retried=true`、重新入队（不重复 `decide`/事件），日志 `managed placement commit deferred (retry once)`；第二次仍失败 → 原 correction。
  3. 最终失败日志（诊断）：
     `managed placement FAILED: pos=(x,y,z) before=.. after=.. entity=.. item=.. face=.. count=.. seq=.. stage=stale|cancelled-or-not-ready|commit (state_ok=.. event_ok=.. closed=.. ready_waits=.. commit_retried=..)`。
- `commit_managed_item`：Java commit 返回 false 时 `log_net_hot("managed placement Java commit returned false: entity=.. item=.. slot=.. remaining=.. creative=..")`。
- `apply_managed_placement`：`apply_block` 非 ok 时 `log_net_hot("managed apply_block rejected: pos=(..) before=.. after=.. status=..")`。
- `JvmHost`：
  - `managed_ready_method_` = `Bootstrap.managedPlacementReady(I)Z`（缺失/异常 → 按就绪处理，走原路径诊断）。
  - `tick` 传 ready lambda：测试钩子 `MCCHAJIAN_TEST_MANAGED_READY_FALSE=N` 时前 N 次就绪检查返回 false（进程内一次性）；随后调用 Java `managedPlacementReady`。
  - 设置点与 `allowManagedPlacement`/`decideManagedBreak` 同处（bootstrap 就绪时 `managed_placement_enable` 前后），无新增初始化依赖。
- 熔断/容量不变：队列上限 64；`managed_placement_enable(false)` 清空队列；`publish_managed_block`/Ack/生存槽同步仅在最终 commit 成功后执行（重试期间不提前 Ack/广播）。

## 3. 新探针（`tools/server-bench/managed_early_probe.py`，9 项）

真实 host + 协议 774 bot + 真实 disposable 世界（fixture 复制）；每例独立 host/world/log；`--hold-seconds 8`。

| 用例 | 触发 | 断言（9/9 PASS，`12:22:36–12:23:04`） |
| --- | --- | --- |
| `early_normal` | connect 后**立即**（不等 join-settle）`creative_slot(36,1,HOPPER)` + `use_item_on(0,-60,0,face=1,seq=1)` | `hopper_placed`=更新 (0,-59,0)=11111；`gui_opened`=type16 hopper；`log_clean`=无 deferred/FAILED、exit 0 |
| `ready_deferral` | host env `MCCHAJIAN_TEST_MANAGED_READY_FALSE=3`；join-settle 后正常放置 | `hopper_placed_after_wait`；`gui_opened`；`log_deferred_no_failed`=含 `managed placement deferred: player/inventory not ready` 且无 FAILED、exit 0（实测 `defer_count=1`，`wait=1/40` 日志） |
| `commit_retry` | host env `MCCHAJIAN_TEST_MANAGED_COMMIT_FALSE_ONCE=1`；join-settle 后正常放置 | `hopper_placed_after_retry`；`gui_opened`；`log_retry_no_failed`=含 `managed placement Java commit returned false` + `managed placement commit deferred (retry once)` 且无 FAILED、exit 0 |
| 汇总 | — | **RESULT PASS (9 checks, 0 failed)**；证据 `build/managed-early-r149/result.json` + 三例 host.log |

- 测试钩子隔离：`managed_early_probe` 自建 env（只对显式用例加 `MCCHAJIAN_TEST_*`），其余探针/runner 正常路径不设；host 正常路径无额外日志（三例的 `early_normal` 断言无 deferred/failed/commit_false）。
- 纳入 `run_rel.sh` A 段：`managed-early`（timeout 120，host/fixture）；A 项 8→**9**。

## 4. 语义与边界（诚实）

1. **r148 精确失败阶段未复现**：20+ 次（含压力）全成功；本轮为防御性加固 + 诊断，未证明 r148 就是“未就绪”或“commit 瞬态”（若为 stale/事件取消，仍会立即 FAILED+correction，日志会给出 stage）。
2. **延迟重试语义**：就绪等待 ≤40 tick（host tick 约 20/s → ≤2s）；commit 重试仅一次（下一 tick 排到）；重试期间不 Ack/不广播/不扣物品；最终失败才 correction + FAILED 日志。`decide` 返回 false（玩家 spectator / interact 取消 / Bukkit-Forge 取消）**不重试**（避免同一事件重复派发副作用）；测试钩子只覆盖 ready 与 commit 阶段，事件取消路径未做新注入测试（原 `[managed] allow rejected` 日志为诊断）。
3. **事件计数不变**：正常路径事件仍恰一次；commit 重试不重复 `decide`/Bukkit/Forge 事件（代码结构保证；探针未直接断言事件计数，靠 `[place]/[bukkit]` 旧统计不变观察）。
4. **测试钩子仅测试**：`MCCHAJIAN_TEST_MANAGED_READY_FALSE` / `MCCHAJIAN_TEST_MANAGED_COMMIT_FALSE_ONCE` 未设时零行为差异；探针 env 过滤 `MCCHAJIAN_*` 继承，仅显式设置。
5. **既有边界不变**：容器/酿造/漏斗/发行器/桶/潜影盒等交互与持久化语义（round 100–105 审计）不变；女巫小屋/世界生成（round 108）不变；heavy 覆盖不变；`FabricApiClassLoader.java` 仍未暂存。
6. **未改**：真实 Bukkit/Forge 事件取消原因不做重试；`managed break` 路径仅原有日志；`correct_managed_placement` 仍只回 0x08（未改 0x52 聚合——探针侧已能解码两种）；host `play stats` 的 `place applied/rejected` 计数对托管路径仍不细分（失败阶段看 `managed placement FAILED` 日志）。

## 5. 回归与重型 `--all`

- **`run_rel.sh --with-worldgen --with-screen` 一体全量**：**20/20 PASS（0 FAIL / 0 SKIP）**（`build/rel-r149`，`12:23:17–12:33:23`，exit 0）——
  - A 9：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、**managed-early 9**；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container **66/66**、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14；
  - C：worldgen **101/101**、screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**。
- `managed_early_probe` 单跑 **9/9**；`container_round2_probe` 单跑 **66/66**（repro3，round 108 已修 0x08/0x52 解码 + join-settle）。
- heavy `--all`：见 §5.1。

### 5.1 重型 `--all`（round 109）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`12:33:33–13:02:24`，exit 0；归档 `r149-evidence/join-r149-final.log` + roguelike 结果）。

- **13/13 首跑全清洁（`failed=[]`，0 瞬态、0 重试）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe、fish-of-thieves。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,004`、changed_chunks=12、36/36 断言**。
- 结论：round 109 host 侧 managed placement 加固（就绪延迟/commit 重试/诊断）与 round 108 探针加固无回归；上轮两例 `client.command_tree_received` 瞬态本轮未再出现（12:34–13:02 单跑 heavy；探针侧 6s 轮询保留）；heavy 覆盖 13/13 首跑。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `5b29971` B4-88）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`java/rt/src/com/mcchajian/rt/Bootstrap.java`、`java/rt/src/com/mcchajian/rt/inventory/InventoryBridge.java`、`native/src/net/acceptor.h`、`native/src/net/acceptor.cpp`、`native/src/host/jvm_host.h`、`native/src/host/jvm_host.cpp`、`tools/server-bench/managed_early_probe.py`（新增）、`tools/server-bench/run_rel.sh`（A +managed-early）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构（船难/海底神殿/掠夺者前哨/丛林神庙/雪屋/林地府邸/堡垒遗迹）或新一轮主玩法（末地龙/出口传送门等）；② 若 r148 类失败再现，按 `managed placement FAILED stage=...` + `[managed] ... rejected` 日志定位并针对性修复；③ 事件取消/过期路径的注入测试、`managed placement` 失败计数进 `play stats`；④ 旧边界 + round 95 清理。
