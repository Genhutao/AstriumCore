# 第 171 轮（round 121）：重型探针稳定性加固（fish 重启预重试/1536MiB、`mr_click` 轮询、烟熏炉喂料重试）+ 新结构重生成确定性断言（worldgen 118→120）

- 日期：2026-12-28 00:48–01:50 +08:00
- 目标：objective 第 2 项（重型模组实测稳定性）与第 1/3 项（世界生成每项实测）。本轮针对 round 168 暴露的 `fish-of-thieves` 两类偶发（重启 host2 秒退；烟熏炉喂养点击状态竞态）做探针侧加固；并给 round 115–119 新增结构补重生成/重载确定性断言（`(5,5)` 堡垒、`(22,8)` 古迹、`(-17,-27)` 神殿、`(6,6)/(7,6)` 末地城/末地船）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 121/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 120 基线（`03f2bb3`） | **round 121（本轮，B4-101）** |
| --- | --- | --- |
| `fish-of-thieves` 烟熏炉喂养 | `after_feed` 偶发：物品留在玩家槽 30/31、或鱼/煤只进其一、鱼在光标缺失 → `server.mod_recipes` FAIL（r166 首跑、r168 第 1 次重试） | `mr_click` 改为**轮询本次点击后的新 `Window Items(0x12)`（≤4s）**再取新 `stateId`；烟熏炉喂料最多 **3 次尝试**（识别光标上的鱼→点输入槽、重找鱼/煤源槽、校验槽 0=鱼且槽 1=煤）；熔炼等待 10→**15s**；记录 `feed_attempts` |
| `fish-of-thieves` 重启持久化 | r168 首跑 `restart_persist.joined=false、exit_code=1`：`host2.log` 在 `[registry-sync] done` 后无 summary/G1-OK 即退出（限速 1024 MiB 宿主）→ 6 项 `*_persist` FAIL | 重启宿主**预重试 1 次**（新端口；等 summary/存活 ≤75s；中途退出则重起）+ 重启宿主内存 **1536 MiB**；记录 `restart['attempts']` |
| 加固验证（单 slug） | r168 fish 3 次尝试才过 | **`fish-of-thieves` 单 slug PASS**（225.8s；`restart.attempts=1、joined=true、exit_code=0`；`feed_attempts=1`；smoker 5 检查全 True；`failed=[]`） |
| 新结构确定性 | 仅 `(0,0)` 下界、`(16,0)` 地表重载比对 | `dimensions.nether_deterministic` 扩为 `(0,0)+(5,5)` 堡垒；新增 `dimensions.end_deterministic`（`(6,6)` 城 + `(7,6)` 船）；新增 `determinism.new_structures_regenerate`（`(22,8)` 古迹 + `(-17,-27)` 神殿）；**worldgen no-bot 112/112、full 120/120 PASS** |
| 回归 | r168 31/31；heavy 12/13 首跑 + fish 第 3 次 | **r171 31/31 PASS**（`00:54:27–01:11:19`；worldgen **120/120**、selftest 505、红石 155、screen 19/19 RSS 667）；**heavy 独立运行 13/13 首跑全绿**（`01:11:26–01:42:28`；fish 229.9s 一次通过、restart attempts=1/joined/exit 0、feed_attempts=1、烟熏炉 5 项全 True） |

**诚实结论**：加固后 fish 单 slug 一次通过，但该次 `restart.attempts=1`、`feed_attempts=1`，**重试分支本身未被实际触发**（仅作防御）；是否根治 r168 的两类偶发需后续多轮 heavy 观察。确定性断言证明新结构在“同 seed 重载/重生成”下 section digest 一致，不等价于全量世界存档/客户端一致性。

## 1. 失败证据（round 168，供对照）

1. **重启 host2 秒退**（r168 首跑，fish 307.9s）：`restart_persist = {joined:false, exit_code:1, second_save_clean:true, second_region_ok:false, ...}`；`host2.log`（329,547 B）止于 `[mod] content total=485...` / `[registry-sync] done: ...`，无 `[mod] summary`、无 `G1-OK`；首跑自身 `server.fillbiome/data/recipe/place/entity/modblock_persistence` 6 项因重启未完成而全 FAIL。首跑 host 本身正常（`host.log` 965,011 B；所有内容检查通过）。
2. **烟熏炉点击竞态**（r166 首跑 / r168 第 1 次重试）：`server_mod_recipes.checks` 中 `learned_smelt_ids/smoker_opened=true`，`smoker_fed_input_fuel/smoker_output_cooked/smoker_taken_cooked=false`；`smelt.after_feed` 分别出现 `{'30':[1505,1],'31':[896,2]}`（完全未移动）与 `{'1':[896,2]}`（煤进槽 1、鱼不在槽 0，疑似停在光标）→ `output=null`。`mr_click` 原实现固定 `sleep(settle)` 后读 `win_latest(st)`（无新 0x12 时回退旧窗口），慢主机下点击回执未到即读旧 stateId，下一次点击被服务端按过期状态静默拒绝。

## 2. 加固实现（`tools/server-bench/heavy_join_probe.py`）

1. **`mr_click(wid, state, slot, button=0, mode=0, settle=0.6, wait=4.0)`**：
   - 发点击后轮询 `bot.packets[st:]` 中的新 `0x12`（Window Items），最多 `wait` 秒；命中后 `sleep(0.10)` 稳定；未命中才回退旧窗口并 `sleep(min(settle,0.5))`；返回新 `state` 与 `slots`。慢主机等待变长，正常路径仍快速返回。
2. **fish 烟熏炉喂养（最多 3 次尝试）**：
   - 每次取 `win_latest(0)` 当前槽位；鱼不在任何窗口槽位（在光标上）→ 点击槽 0 放下；槽 0 非鱼且能找到鱼源 → 光标拾取→放槽 0；槽 1 非煤且能找到煤源 → shift-click 入燃料槽；校验 `slots[0]==鱼 && slots[1]==煤` 才 break，否则 0.3s 后重试；记录 `smelt['feed_attempts']`。
   - 熔炼等待 10s→**15s**（100 tick 配方 + 慢主机余量）；取货仍 3 次重试（受益于新 `mr_click` 轮询）。
3. **重启 host2 预重试 + 内存**：
   - 在 `HostProc(cmd2, out, env, host2_log, limit=..., memory=1536)` 前加 `for _h2_try in range(2)`：每轮新端口、启动后等 summary 或存活 ≤75s；若进程在 summary 前退出 → `wait_exit(5)` 后重起一次；记录 `restart['attempts']`。之后沿用原 await summary ≤60s + 8 次 join 循环。
   - 重启宿主内存 1024→**1536 MiB**（仅重启阶段；首跑宿主仍 1024 MiB），针对 `host2.log` 无报错秒退的疑似内存上限问题。
4. 未改 native/Java 运行时、未改其它 slug 的行为逻辑。

## 3. 加固实测（fish 单 slug，当前构建）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug fish-of-thieves --shadow build/fabric-r12z/classes-real-intermediary`（`00:49:54–00:53:40`，225.8s，exit 0）。

- **PASS、`failed=[]`**：`restart.attempts=1`、`joined=true`、`exit_code=0`；`feed_attempts=1`；`smelt.checks = {learned_smelt_ids:true, smoker_opened:true, smoker_fed_input_fuel:true, smoker_output_cooked:true, smoker_taken_cooked:true}`；`server.fillbiome/data/recipe/place/entity/modblock_persistence` 全过。
- 边界：`restart.second_region_ok` 仍为 `false`（host2 关闭日志无 `region 写回：` 行；但 `second_save_clean=true`、`modblock_observed/vanilla_observed` 均 true、`server.modblock_persistence` 通过——该字段仅证据、不参与判定；fish 通过态亦如此，非本轮引入）。
- 防御性分支（restart 第 2 次尝试、feed 第 2/3 次尝试）本轮未触发；需后续 heavy 轮次观察。

## 4. 新结构确定性（`tools/server-bench/worldgen_probe.py`，+2 项）

- `dimensions.nether_deterministic`（既有项扩展）：freshtore 载入/重生成 `(0,0)` 与 **`(5,5)` 堡垒**，与主 store 的 section digest 比对；`PASS fresh store chunk(0,0)+(5,5) digest equal`。
- `dimensions.end_deterministic`（**新增**）：新建 DIM1 store 重载 `(6,6)` 末地城 + `(7,6)` 末地船，digest 与主 store 一致；`PASS fresh store chunks (6,6)+(7,6) digest equal`。
- `determinism.new_structures_regenerate`（**新增**）：对 **`(22,8)` 古迹废墟** 与 **`(-17,-27)` 海底神殿** 各建新鲜 store 载入/重生成该区块，digest 与主 store 一致；`PASS {'chunks': [[22, 8], [-17, -27]], 'bad': []}`。
- worldgen：**no-bot 112/112（110+2）、full 120/120（118+2）PASS**（`build/worldgen-r171`；`r171-evidence/worldgen-*.log`）。

## 5. 回归与重型 `--all`

- **runner r171（低负载，31 项）**：见 §5.2；**heavy `--all`（独立运行）**：见 §5.1。

### 5.1 重型 `--all`（round 121）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`01:11:26–01:42:28`，exit 0；独立运行、无并发；归档 `r171-evidence/join-r171-final.log` 与各 slug result）。

- **13/13 首跑全绿（`failed=[]`）**：
  - 10 个命令/世界内容模组：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves（`root init; at least one world command succeeded`）；
  - streams-reflowing、roadweaver：`MOD WIRE DATA ONLY`（wire_only）；
  - roguelikedungeons：`MOD WORLD CONTENT VERIFIED`、**diff 25,007、y −60..116、changed 12、36/36、112.8s**。
- **`fish-of-thieves` 加固后一次通过**（229.9s）：`restart.attempts=1、joined=true、exit_code=0`；`feed_attempts=1`；`smelt.checks` 全 True；`failed=[]`。r168 的两种偶发（host2 registry-sync 后 exit 1；烟熏炉 `after_feed` 未进槽）本轮均未复现；重试分支（restart 第 2 次 / feed 第 2-3 次）仍未实际触发，属防御性。
- 结论：heavy 13/13 首跑全绿；r171 无回归；`fish` 稳定性仍需后续多轮观察（本轮加固后连续 2 次单/全量运行均一次通过）。

### 5.2 runner r171（低负载，31 项）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r171 --log build/tmp/lead17/rel-r171`（`00:54:27–01:11:19`，exit 0，**31/31 PASS，0 FAIL / 0 SKIP**）：

- **A 20**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石 155）、cprobe-worldsim PASS（0 failure）、cprobe-fluids2 12/12、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **505/505**、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **120/120**（新增/扩展 3 项确定性：`determinism.new_structures_regenerate` `(22,8)+(-17,-27)`、`dimensions.nether_deterministic` `(0,0)+(5,5)`、`dimensions.end_deterministic` `(6,6)+(7,6)`；全部结构/地形/下界/末地断言保持）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 667）。
- 证据：`build/tmp/lead17/r171-evidence/`（`runrel-full-r171.log`、`rel-r171/*.log`、`rel-r171-results/`、`worldgen-r171/`、`fish-r171-hardened.log`）。

## 6. 边界（诚实）

1. 加固为**探针侧防御**（较长轮询/预重试/额外内存），未定位 `host2` 秒退的确切根因（无 JVM 报错；疑似限速宿主内存/启动竞态）；`fish` 通过态 `restart.attempts=1` 未验证重试路径。
2. 确定性断言为 store section digest 级（同 seed 重载/重生成一致）；不覆盖客户端渲染/光照/实体，也不等于全量世界（所有区块）确定性。
3. 其它 `mr_click` 调用点（各模组容器/合成/铁砧等界面）因轮询等待理论上会略增正常路径耗时；本轮 heavy/runner 实际耗时见 §5。
4. 旧边界不变：13 群系；缺失结构（海底废墟/埋藏宝藏/雪屋地下室/试炼密室玩法等）；红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；命令子语法未全量；`CommandBridge` >7s、transfer 槽窗口、managed placement r148、round 95 清理；`FabricApiClassLoader.java` 未暂存。

## 7. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `03f2bb3` B4-100）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`tools/server-bench/heavy_join_probe.py`（重启预重试/1536MiB、`mr_click` 轮询、烟熏炉喂料重试）、`tools/server-bench/worldgen_probe.py`（+2 确定性断言、nether 扩展）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 世界生成继续补缺（海底废墟/埋藏宝藏/雪屋地下室）；② 红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；③ 观察 fish 加固在后续 heavy 的稳定性（restart attempts/feed attempts）；④ 接近 round 128 时统一差距/阻塞清单审计（各子系统已实现/缺口/阻塞证据）。
