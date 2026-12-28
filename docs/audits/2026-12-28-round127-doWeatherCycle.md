# round 127：`/gamerule doWeatherCycle` 真实天气周期门控（冻结/恢复雨雷晴倒计时）

- 日期：2026-12-28 14:48–15:55 +08:00
- 目标：objective 第 1 项（剩余原版命令）/ 第 4 项（随机刻/火/物理→世界 tick 规则）间的 `/gamerule` 写规则缺口。round 128 最终报告 §2.5 记录：`/gamerule` 仅 4 条写规则，`doWeatherCycle` 无自动天气推进执行器（`No live executor for game rule doWeatherCycle`）。本轮把 `doWeatherCycle` 接进真实 `mc_worldtime` 天气状态机（原生门控 + JNI + 命令/查询/补全 + 原生/运行时测试）。
- 分支/提交：`protocol-393-play-verifier`（父提交 `0bd279f` B4-106；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 127。

## 0. 结论（先看）

| 项 | 基线（`0bd279f` B4-106） | **本轮（B4-107）** |
| --- | --- | --- |
| `/gamerule` 写规则 | 4 条：`advance_time`、`doDaylightCycle`、`max_block_modifications`、`commandModificationBlockLimit` | **5 条**：新增 `doWeatherCycle` 真实写行为（`true/false`；非法值 → `Expected true or false`） |
| `doWeatherCycle` 语义 | 明确报 `No live executor for game rule doWeatherCycle` | 门控原生 `mc_worldtime` 天气周期：`false` 冻结 `rain_time`/`thunder_time`/`clear_weather_time` 倒计时与自然切换（雨/雷/晴保持当前状态）；`true` 恢复倒计时并自然切换；`advance_time`/`gameTime` 不受影响 |
| 查询 | level.dat 可读值 | 宿主存在时读真实 `mc_worldtime` 状态机（`Gamerule doWeatherCycle is currently set to: true/false`） |
| tab 补全 | 无 `doWeatherCycle` | `/gamerule doW` → `doWeatherCycle`；`/gamerule doWeatherCycle t` → `true` |
| 原生探针 | — | 新增 `worldtime_probe.py`：**24/24 PASS**（天气状态机门控/冻结/恢复/命令/空指针，ctypes 直调 bridge DLL） |
| 自测 | 511/511 | **515/515**（+4：查询/设置无世界、tab 规则、tab 值） |
| 运行时 | command_probe 485 | **command_probe 499/499 PASS**（+14；含真实 host+协议 bot 的 3 项效果断言：0x26 `RAIN_LEVEL_CHANGE` 斜坡 on 自动放晴 / off 雨持续 / 恢复后回落） |
| 回归 | r181 32/32；heavy 13/13 | **runner r183 33/33 PASS**（`14:58:02–15:16:41`，exit 0；A 22 含新增 cprobe-worldtime 24/24 + worldgen 130/130 + 红石 155 + selftest 515 + command 499 + container 66 + screen 19/19 95/95 469/RSS 678）；heavy r183 见 §4.1 |

**诚实边界**：`doWeatherCycle` 为运行期生效，不写回 level.dat（与 `max_block_modifications` 相同边界；停服/重启后原生状态回到默认 `true`，不读取 level.dat 的 `game_rules.doWeatherCycle`）；其余未接线的 gamerule 仍保持明确 `No live executor`（不伪造）。`true/false` 仅接受小写（与 `advance_time` 现有校验一致）。

## 1. 原生天气状态机（`native/src/world/worldtime.{h,cpp}`）

- `mc_worldtime` 新增字段 `int32_t weather_cycle; // 1=推进天气倒计时/自然切换（doWeatherCycle）；0=冻结`（默认 1；`mc_worldtime_init`/`reset` 置 1）。
- `mc_worldtime_tick`：在 `weather_known == 0` 早退之后新增门控：
  ```cpp
  if (wt->weather_cycle == 0) {
      return;  // doWeatherCycle=false：冻结天气倒计时与自然切换
  }
  ```
  → 冻结范围：`clear_weather_time` 倒计时、`rain_time`/`thunder_time` 倒计时、`toggle_rain`/`toggle_thunder` 自然切换；`ticks`/`game_time`/`day_time`（受 `doDaylightCycle` 控制）照常推进。`/weather` 命令设置天气与倒计时立即生效，但倒计时在门控关闭期间不走。
- API：`mc_worldtime_set_weather_cycle(wt, enable)`（变化时 `change_seq++`）、`mc_worldtime_weather_cycle(wt)`（空指针安全）；`mc_worldtime_command_weather` 语义不变。
- 与 vanilla 对照：`ServerLevel.tickTime()` 仅在 `GameRules.RULE_WEATHER_CYCLE` 为真时调用 `advanceWeatherCycle()`（含 clearWeatherTime / rainTime / thunderTime 推进与切换）；本门控与之一致。

## 2. 宿主 / JNI / Java 接线

- `native/src/host/jvm_host.cpp`：新增 `mc_jni_worldtimeWeatherCycle`（`()Z`）与 `mc_jni_worldtimeSetWeatherCycle`（`(Z)V`），沿用 tick 线程校验 + `MC_JNI_GUARD_*`；加入 RegisterNatives 主表（与既有 worldtime 方法同组）。
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`：`worldtimeWeatherCycle()`、`worldtimeSetWeatherCycle(boolean)`。
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`：
  - `isWeatherCycleRule(name)`（`doWeatherCycle`/`minecraft:doWeatherCycle`，忽略大小写）；
  - `getGameRuleValue(String)`：宿主存在时返回 `Boolean.toString(NativeBridge.worldtimeWeatherCycle())`（含 canonical 路径）；
  - `isGameRule`：宿主存在时 `doWeatherCycle` 视为已知规则；
  - `setGameRuleValue`：校验 `true/false` → `NativeBridge.worldtimeSetWeatherCycle`；无宿主 → `UnsupportedOperationException("Changing doWeatherCycle requires a running host")`。
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`：`query` 走真实状态机；`set` 新增 `doWeatherCycle` 分支（非法值 `Expected true or false`；成功 `Gamerule <rule> is now set to: <value>`）；`tabComplete` 自己维护的候选表加入 `doWeatherCycle` 与值 `true/false`；jar 注释同步。
- `java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`：`GAMERULE_IMPLEMENTED` 加 `doWeatherCycle`；`/gamerule doWeatherCycle t` 值补全白名单加 `doweathercycle`/`minecraft:doweathercycle`。
- 不变：`advance_time`/`doDaylightCycle`（真实昼夜）、`max_block_modifications`/`commandModificationBlockLimit`（`/fill` 上限）、其余规则 `No live executor`、未知规则 `Unknown game rule`。

## 3. 验证

### 3.1 原生探针（`tools/server-bench/worldtime_probe.py`，ctypes 直调 bridge DLL）
- **24/24 PASS**：
  - 初始化：`weather_cycle=1`、`weather_known=0`（不编造天气）、20 tick 保持晴天、默认 `daylight_cycle=1`；
  - cycle on：`rain_time` 递减（5→3）；`cycle on` 恢复后到期自然放晴（`raining=0` 且安排下一次降雨延迟）；
  - cycle off：`rain_time` 冻结（3 保持、仍下雨）；`ticks` 仍增长；`thunder_time`/`rain_time` 冻结（3/6、仍打雷）；恢复后雷先切换（`thundering=0`、`thunder_time>0`、仍下雨）再放晴（`raining=0`、`thunder_time=0`）；
  - `clear_weather_time`：`/weather clear 20t` 置 20，cycle off 冻结 20，恢复后 20 tick 耗尽到 0；
  - `/weather rain 4t`：cycle off 冻结（仍下雨、`rain_time=4`），恢复后 4 tick 到期放晴；
  - `clear_weather` 清零；`daylight_cycle` setter 独立；空指针安全。
- 说明：自然切换后 `rain_time`/`thunder_time` 会被安排为下一次随机延迟（如 168000），探针据此断言“状态标志 + 下一次延迟已排程”，而非错误地断言计时为 0。

### 3.2 命令自测（独立 JVM，无 native）
- `CommandExecutionSelfTest`：**515/515 PASS**（旧 511；+4）：
  - `gamerule.doWeatherCycle query no world`、`gamerule.doWeatherCycle set no world` → `No world is available.`；
  - `tab.gamerule rule [doWeatherCycle]`（`/gamerule doW` → 仅 `doWeatherCycle`）、`tab.gamerule doWeatherCycle value [true]`。

### 3.3 运行时实测（真实 host + 协议 bot：`command_probe.py`）
- `python -B -X utf8 tools/server-bench/command_probe.py --host build/lite-host/heavy-r5/final/mcchajian_host.exe --world-dir J:/MC-chajian/fixtures/world-20261209 --plugins build/cmd-probe/plugins --out build/tmp/lead17/cmdprobe-r182b --seconds 60`（`14:56:53–14:57:53`，exit 0）：**`pass=true, checks=499, failed=[]`**（基线 485 → +14）。
- 新增运行时检查与实测：
  - `gamerule.weather.initial`：`/gamerule doWeatherCycle` → `Gamerule doWeatherCycle is currently set to: true`；
  - `gamerule.weather.bad value`：`/gamerule doWeatherCycle maybe` → `Expected true or false`；
  - `gamerule.weather.off` / `gamerule.weather.off.query` / `gamerule.weather.on` / `gamerule.weather.on.query`：写入 false/true 及查询即时反映；
  - **真实效果**（bot 收 0x26 `Game Event`，`event=7 RAIN_LEVEL_CHANGE` 每 tick ±0.01 斜坡）：
    - cycle on：`/weather rain 8t` → 雨量 0.01→…→0.08 后回落 …→0.00，自动放晴；断言 `max(lv)>=0.05 && abs(last)<1e-6`；
    - cycle off：`/gamerule doWeatherCycle false` + `/weather rain 8t` → 1.4s 内雨量 0.01→…（峰 ≥0.1）**只升不降**、`last>0.05`，雨持续；
    - 恢复：`/gamerule doWeatherCycle true` → 剩余 8 tick 倒计时耗尽后雨量自峰值开始回落（`last < peak - 0.05`），随后 `/weather clear` 清场。
  - host 日志佐证：`world weather: Game Event(0x26) event=7(RAIN_LEVEL_CHANGE) ...` 序列在 cycle on 峰值 0.08 后下降至 0.000；cycle off 段持续上升到 0.26；恢复后 0.27→0.34 后下降。
- 调试记录（均非语义失败）：① 首版探针把自然切换后的 `rain_time` 错断言为 0（实际被安排下一次随机延迟 168000，已按状态标志+延迟重写）；② `GameRuleCommand.tabComplete` 自维护候选表缺 `doWeatherCycle`（已补）；③ 最初用 `START/STOP_RAINING(1/2)` 判定，但既有协议实现按“雨量跨越 0.2 阈值”发 1/2（升雨发 2、停雨发 1，与客户端 `setRainLevel` 语义配套）；改用 `RAIN_LEVEL_CHANGE(7)` 斜坡方向判定，避免与既有阈值事件耦合。

## 4. 回归

- **runner r183（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r183**：见 §4.1。

### 4.1 重型 `--all`（round 127）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`15:17–15:49:31`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r183-evidence/join-r183-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 122.5s、artifacts 126.4s、farmers-delight 111.8s、magic-vibe 108.9s、graveyard 167.9s、streams-reflowing 149.8s（wire_only）、prefab 111.9s、friends-and-foes 128.7s、decocraft 157.0s、roadweaver 121.7s（wire_only）、roguelikedungeons 118.4s（saved-world diff）、big-globe 291.6s、fish-of-thieves 242.1s；均 `root_init=true join=true`。
- 全部 slug 的 `server.fillbiome_command`（含 round 126 tag 6 项）与重启持久化（big-globe/decocraft/fish：`forest_ok/pyramid_ok/desert_ok/taiga_ok`）保持全真；本轮 worldtime/天气改动未引入回归（host 天气基线/事件仍正常）。

### 4.2 runner r183（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r183 --log build/tmp/lead17/rel-r183`（`14:58:02–15:16:41`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、**cprobe-worldtime 24/24（新增，round 127）**、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **515/515**（旧 511；+4 doWeatherCycle/无世界/tab）、rel-crafting 15、rel-container 66、rel-command **499/499**（旧 485；+14 doWeatherCycle 查询/写入/真实斜坡效果）、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **130/130**（无世界生成改动，保持）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 678**。
- 证据：`build/tmp/lead17/r183-evidence/`（`runrel-full-r183.log`、`rel-*.log`、`rel-r183-results/`、`worldtime-r182*.log`、`selftest-r182b.log`、`cmdprobe-r182*.log` 与 host 日志）。

## 5. 边界（诚实）

1. **不持久化**：`doWeatherCycle` 运行期生效；停服/重启后 `mc_worldtime` 初始化默认 `weather_cycle=1`，不读/不写 level.dat `game_rules.doWeatherCycle`（若存档显式存 false，需重启后再次 `/gamerule doWeatherCycle false`）；与 `max_block_modifications` 边界一致。
2. **门控范围**：只冻结自然天气倒计时/切换；`/weather` 命令仍立即改变当前天气并重设倒计时（vanilla 语义）；`doDaylightCycle`/`gameTime`/`dayTime` 不受影响。
3. **`START/STOP_RAINING` 事件**：本轮未改既有 `plan_play_weather_change`（1/2 在雨量跨越 0.2 时按既有客户端坡道语义发送）；本轮验证以 `RAIN_LEVEL_CHANGE` 斜坡为准。
4. **其余 gamerule**：`keepInventory`、`pvp`、`doMobSpawning`、`doFireTick`、`randomTickSpeed`、`doImmediateRespawn` 等仍无真实执行器（写 → `No live executor`，查询读 level.dat）；本轮只闭合 `doWeatherCycle`。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `0bd279f` B4-106）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 入库：`native/src/world/worldtime.{h,cpp}`、`native/src/host/jvm_host.cpp`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`、`java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`、`java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`、`tools/server-bench/worldtime_probe.py`、`tools/server-bench/command_probe.py`、`tools/server-bench/run_rel.sh`、本审计。
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先：① `/gamerule randomTickSpeed` / `doFireTick`（接 worldplay 随机刻/火 tick 门控）；② `/locate biome` 未加载区世界生成采样扩展；③ `/data block`（BE NBT 视图）或 `/place feature`；④ 更新最终差距报告（`/gamerule` 5 条写规则、`doWeatherCycle` 闭合）。
