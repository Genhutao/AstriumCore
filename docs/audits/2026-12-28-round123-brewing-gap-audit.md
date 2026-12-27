# 第 174 轮（round 123）：酿造台 GUI 探针入库（`rel-brewing`）+ 统一差距/阻塞清单 v2 + `connect`/`managed-early` 时序修复

- 日期：2026-12-28 02:36–03:25 +08:00
- 目标：objective 第 1/3 项——把已存在的**酿造台 GUI 协议探针**（`brewing_menu_probe.py`，0x39/0x37/0x11/0x12/0x13 + 药水组件 49）复验并纳入统一回归；同时产出**全量真实缺口/阻塞清单 v2**（对照 objective 逐项证据与差距）；顺带修复复验中发现的 `connect`/`managed-early` 时序问题。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 123/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 122 基线（`8017d5a`） | **round 123（本轮，B4-103）** |
| --- | --- | --- |
| 酿造台 GUI | 仅 `container_round2` 的 BE/槽位侧（3 槽模型）；GUI 协议探针 `brewing_menu_probe.py` 存在但**未入 runner 且当前构建跑不通** | 修复探针两处时序（见 §1）；**单独 PASS（34 条 PASS，约 58s）**；**纳入 runner A 段 `rel-brewing`**（runner 31→**32 项**，A 20→21）；r175 中 PASS（约 53s） |
| `connect()`/`managed-early` | r173 managed-early 9/9（时序恰好通过） | r175 首次运行暴露 `managed-early` 2/3 用例撞关服（10053）；定位为 `connect` 8s 空等 + 首个连接被 host 启动瞬间关闭；改为**短间隔轮询 + 立即重试**；`managed-early` 单独复验 **9/9 PASS**（`deferred_ready=True`、`deferred_commit=True`、`commit_false=True` 全触发）；r176 全量重跑见 §4 |
| 差距清单 | 旧版 `2026-12-18-complete-gap-inventory.md`（round 42 时代，多条已过时） | **新版 [`2026-12-28-round123-gap-inventory-v2.md`](2026-12-28-round123-gap-inventory-v2.md)**：纠正 4 条过时陈述；逐项对照 objective（世界生成/流体/生物/物理/命令/容器/红石/多维/重型）；按“真缺/简化/验证边界”列出真实缺口与阻塞证据 |
| 回归 | r173 31/31；heavy 13/13 首跑 | r175 **31/32**（仅 managed-early 因上述时序失败；其余含 rel-brewing/rel-container/worldgen 124 全过）→ 修复后 `managed-early` 9/9 → **r176 32/32 PASS**（`03:01:34–03:19:05`；worldgen **124/124**、selftest 505、红石 155、container 66、brewing PASS、screen 19/19 95/95 469 RSS 664）；heavy 本轮未重跑（native/Java 二进制与 r173 相同，r173 **13/13 首跑**仍为当前构建证据） |

**诚实结论**：酿造台 GUI 探针本次是真实验证（34 条 PASS：放置/41 槽/Data 0,1/药水组件/过时 state/燃料与时间/重启持久化/满背包掉落/生存挖掉掉落）；本轮未改酿造台/容器运行时代码，仅**探针与 runner 入库 + 时序修复 + 文档**。`connect` 修改影响所有用 `container_round2_probe.connect` 的探针，已由 `managed-early` 9/9、`rel-brewing`、`rel-container`（r175/r176）回归验证。差距清单 v2 明确：objective 仍未全量达成（详见该文档 §3/§4）。

## 1. 酿造台 GUI 探针修复与实测

### 1.1 原始失败（当前构建）
1. `join failed: login disconnect: 5{"text":"该用户名已在线，请更换用户名"}`：`connect()` 仅等 `ready` 3s；酿造 host 初始序列（含 Update Recipes）>3s，bot 提前关闭 → 服务端 PLAY 注册未清理 → 重试命中 duplicate name 被当致命错误。
2. `AssertionError: failed to place brewing stand`：连接后未等 `wait_join_settled`（Chunk Batch Finished/0x12/0x64 就绪），`use_item_on` 被丢弃；且无 managed placement 竞态重试。

### 1.2 修复（探针侧）
- `tools/server-bench/container_round2_probe.py` `connect()`：ready 等待 3s→**短间隔轮询最多 8s**（0.15s 步进）；连接静默断开（Bot 线程结束且无 error）立即重试；`正在启动`/`该用户名已在线`/`duplicate` 视为瞬态重试（0.25s）；`bot.state=='play'` 且无 error 才返回；非瞬态错误抛出。
- `tools/server-bench/brewing_menu_probe.py`：导入并调用 `wait_join_settled(bot)`；`place_block` 最多 2 次尝试（seq 1/3，间隔 0.6s）。
- 未改 host/native/Java 运行时。

### 1.3 实测
- 单独：`python -B -X utf8 tools/server-bench/brewing_menu_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/brewing-menu-r175`（`02:40:44–02:41:42`，约 58s，exit 0）→ **RESULT PASS，34 条 `[brewing] PASS`**：
  - 放置/打开：`type=11 title=container.brewing count=41`（0x39）、Data `{0:0,1:0}`、槽位 0..4 空；
  - 药水组件：`potion_contents`（组件 49）水/粗制/无效注册号 99；过时 stateId 点击被拒；水→瓶/快捷移动/热键交换/拒绝石换瓶/拒绝瓶入原料/燃料；
  - 酿造成果：地狱疣+烈焰粉→粗制药水（Data 1 时间/燃料推进）、完成后取出/再放入；重启后结果/燃料/时间持久化（`return a result to the stand after restart`、`stage a second result`）；满背包关窗按组件 49 掉落 awkward potion 实体；生存挖掉掉落组件 49 awkward potion 实体。
- runner：`rel-brewing` 加入 A 段（`run_rel.sh`；A 21、总 32）；r175 中 **PASS**（`02:49:03–02:49:56`）。

## 2. `managed-early` 失败定位与修复

- **现象（r175）**：`early_normal` 3/3 PASS；`ready_deferral`、`commit_retry` 各 3 项 FAIL；`result.json`：`error=ConnectionAbortedError(10053)`、`host_exit=0`、`log_flags` 全 False（`deferred_ready/deferred_commit/commit_false/defer_count=0`）。
- **根因**：`connect()` 8s ready 等待期间，启动瞬间的首个连接（conn=1）在 handshake 阶段被 host 关闭；`Bot` 线程结束时未置 `ready`/`error`，`ready.wait(8)` 空等满 8s 才重试 → 第二个连接（conn=2）在 host 8s hold 的 ~tick 190 才被 accept；`wait_join=True` 用例等 0x12+0x64 到 ~tick 199，恰逢 host 结束 hold 关服 → 10053，且放置未发生（defer 钩子未触发）。
- **修复**：`connect()` 改为 0.15s 步进轮询；`not bot.is_alive() or bot.error is not None` 立即 break 并重试（8s 总预算不变）；`play` + 无错才返回；保留 duplicate/启动中瞬态重试。这样启动瞬间被关闭的首连接在 ~0.2s 内触发重试，第二连接在 tick ~40 前进入。
- **复验**：`python -B -X utf8 tools/server-bench/managed_early_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --fixture J:/MC-chajian/fixtures/world-20261209 --out build/managed-early-r175b`（`03:00:52–03:01:21`）→ **RESULT: PASS (9 checks, 0 failed)**：
  - `early_normal`（3/3）：defer 全 False、clean；
  - `ready_deferral`（3/3）：`deferred_ready=True, defer_count=1`；
  - `commit_retry`（3/3）：`deferred_commit=True, commit_false=True`。
- 说明：r173 通过属时序侥幸（旧 3s 等待恰好更快重试）；本轮修复把该竞态收窄，并保留 r148 的 ready-deferral/commit-retry 真实路径验证。

## 3. 统一差距/阻塞清单 v2

完整文档：**[`2026-12-28-round123-gap-inventory-v2.md`](2026-12-28-round123-gap-inventory-v2.md)**。要点：

- **纠正过时陈述**：86/86 命令真实执行器（非“48 占位”）；19/19 root-init + 95/95 init + heavy 13/13（非“0/19 init”）；13 群系 + 25 结构 + 下界/末地（非“无世界生成/无多维度”）；附魔台/铁砧/酿造/切石/锻造已实测。
- **仍为真缺/简化（未全量达成）**：世界生成（化石、雪屋地下室、试炼密室玩法、海底废墟/埋藏宝藏战利品与 BlockEntity、固定站点/非 vanilla 模板）；红石（`BlockRedstoneEvent`/活塞事件、探测铁轨/标靶/避雷针/唱片机等 analog、moving_piston 碰撞/光照/实体推动、铜灯氧化、比较器缓存持久化）；命令子语法（`/data block` 无 BE NBT、`/fillbiome` tags、`/gamerule` 仅 4 条写规则、`/place feature` 等旧基线）；容器长尾（砂轮/织布机/制图台/信标/讲台/合成器/末影箱等）与 cursor 关窗丢失/creative 不掉/组件 stripped 边界；生物 AI/战斗/流体/物理/随机刻简化；重型 2 个 wire-only、100 模组长尾未全跑、无真实客户端、无 ARM64 真机；fish 偶发根因未定位。
- **验证边界**：全部 x64 Windows + 协议 bot / 影子树 / ctypes；无 ARM64 与真实客户端证据。

## 4. 回归

### 4.1 runner r176（低负载，32 项）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r176 --log build/tmp/lead17/rel-r176`（`03:01:34–03:19:05`，exit 0，**32/32 PASS，0 FAIL / 0 SKIP**）：

- **A 21**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、**managed-early 9/9**、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、**rel-brewing PASS（约 55s；34 条 [brewing] PASS）**、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **505/505**、rel-crafting 15、rel-container **66/66**、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **124/124**（含 4 项确定性）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 664）。
- 证据：`build/tmp/lead17/r176-evidence/`（`runrel-full-r176.log`、`rel-r176/`、`rel-r176-results/`）。

### 4.2 r175（首跑，时序失败）与 r173（前一轮基线）

- r175：**31/32**（唯一 FAIL=`managed-early`，原因见 §2；`rel-brewing`、`rel-container`、`worldgen` 124 等全过）；证据 `r175-evidence/`。
- r173（上一轮）：**31/31**；heavy r173 **13/13 首跑**（`02:05:09–02:35:48`，fish 293.0s 一次过）；本轮未重跑 heavy——`native/` 与 `java/` 自 r173 后未改动（本轮仅探针脚本 + 文档），`mcchajian_host.exe`/`mcchajian_bridge.dll` 与 r173 相同。
- 世界生成：124/124（r173/r175 均过；本轮无 worldgen 改动）。

## 5. 边界（诚实）

1. 本轮是**验证入库 + 文档 + 探针时序修复**，没有新增玩法/运行时功能；`rel-brewing` 证明的是既有酿造台 GUI 协议与持久化路径在当前构建可用（34 条断言），不改变 `container_round2` 的既有边界（3 槽 BE 模型 vs vanilla 5 槽；20gt/次；组件掉落 stripped 等，见 `2026-12-16-containers-round2.md` §5 / `2026-12-16-brewing-menu.md`）。
2. `connect()` 改动影响所有引用它的探针；已由 managed-early 9/9、rel-brewing PASS、rel-container 66/66（r175/r176）及本轮的 end-portal/anvil/enchanting/stonecutter/smithing/worldspawn 等（独立 connect 或复用）回归覆盖；旧的 duplicate/启动中重试语义保留。
3. 差距清单 v2 中标注“旧基线，未逐项复测”的条目来自 `2026-12-18-complete-gap-inventory.md`；本轮直接核对了 `GAMERULE_IMPLEMENTED`（4 条）与 fish 日志中的 `/data block`、`/fillbiome` tags 两条真实拒绝；其余未逐条重测，不冒充新证据。
4. 重型未重跑：如 §4.2 所述二进制未变；若后续轮改动 native/Java，将重新跑 heavy。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `8017d5a` B4-102）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`tools/server-bench/container_round2_probe.py`（connect 轮询/立即重试/瞬态）、`tools/server-bench/brewing_menu_probe.py`（wait_join_settled + 放置重试）、`tools/server-bench/run_rel.sh`（+rel-brewing，32 项）、`docs/audits/2026-12-28-round123-gap-inventory-v2.md`、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 世界生成（化石/雪屋地下室/试炼密室玩法/结构 loot+BE）；② 红石（事件/analog 源/moving_piston 碰撞光照/铜灯氧化）；③ 命令（`/data block`、`/fillbiome` tags、`/gamerule` 扩展、`/place feature`、`/execute in`）；④ 容器长尾/边界；⑤ 重型长尾与 ARM64/真实客户端环境验证；⑥ 临近 round 128 做最终回归与结项报告（objective 未全量达成，保持 goal active）。
