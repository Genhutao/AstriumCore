# 流体/火第二轮（2026-12-16）：岩浆-水反应（黑曜石/圆石/石头/玄武岩）+ 草遮光 fade

承接 `2026-12-15-worldsim.md`（流体/重力/随机刻/火第一轮，worldsim_probe 21/21）。
本轮补齐该文档 §8.4 残留的两项真实语义（vanilla 1.21.11 `LiquidBlock.shouldSpreadLiquid` /
`LavaFluid.spreadTo` / `GrassBlock.canBeGrass`）：

## 1. 实现（`native/src/world/worldplay.cpp`）

### 1.1 岩浆-水反应（vanilla 语义，`LiquidBlock.shouldSpreadLiquid`）
- 对每个岩浆格检查 **上方 + 水平 4 邻**（`POSSIBLE_FLOW_DIRECTIONS` 取反：UP, NORTH, SOUTH,
  WEST, EAST，顺序一致）：
  - 邻格是水（源或流动水）：**岩浆源 → 黑曜石**；**流动岩浆 → 圆石**（替换岩浆格本身）；
  - 下方是 `soul_soil` 且邻格（上方/水平）是 `blue_ice`：**→ 玄武岩**（`basalt[axis=y]`）。
- 反应在 `rule_fluid` 的 **kind 过滤之前**执行（水/岩浆写入可能以 kind 0/100/104 任一通知到邻格）；
  反应转换后给 6 邻中水/岩浆/可流动格排一次流体复核（`schedule_fluid_recheck`），保证下一 tick
  收敛；同时当水格被通知时，扫描 6 邻中"会反应的岩浆格"并排复核（覆盖"岩浆被放置/流入水旁但自身
  未被引擎通知"的情况，因为 blockupdates 只通知邻居、不通知写入格自身）。
- **`LavaFluid.spreadTo(DOWN)`**：岩浆从正上方流入水格 → **水格变石头**（岩浆不占据该格；源/流动岩浆
  均适用）。
- 缺注册表方块（obsidian/cobblestone/stone/basalt/soul_soil/blue_ice）时对应反应跳过（不写假状态）。
- 未做：fizz 音效/粒子（1501 level event）、`BlockFormEvent`（CraftEvent）、下界岩浆更快流速、
  岩浆源转换 gamerule、熔岩烧毁掉落物/实体。

### 1.2 草遮光 fade（vanilla `GrassBlock.canBeGrass` 近似）
- 草方块随机刻：`sky_bright(x, y+1, z) < 9`（被石头/木板等完全遮光）→ 排程写回 `dirt`
  （此前仅阻止蔓延、草保持 grass，属 worldsim §8.4-4b 残留）；露天（≥9）保持原蔓延逻辑。
- 沿用 `sky_bright` 列近似（无真实 light 引擎/时间/方块光/雷暴）；`grass.no_spread_under_roof` 探针
  断言相应改为 `grass.fades_under_roof`（期望 dirt, dirt）。

## 2. 证据

- 新探针 `tools/server-bench/fluids_round2_probe.py`：**12/12 PASS**
  （`build/native/msvc-x64-rel/mcchajian_bridge.dll` 13:03:05，15,347,712 B；临时 fixture 副本）：
  - `obsidian.lava_source_water_side`：岩浆源 + 侧邻水源 → obsidian，水保持 water[level=0]
  - `cobblestone.flowing_lava_water_side`：流动岩浆(level=2) + 侧邻水源 → cobblestone
  - `obsidian.water_above_lava_source`：水在岩浆源正上方 → obsidian
  - `stone.lava_above_water`：岩浆源在正上方 → 水格变 stone，岩浆保持 lava[level=0]
  - `basalt.soul_soil_blue_ice`：soul_soil 下方 + blue_ice 侧邻 → basalt[axis=y]
  - `obsidian.lava_source_adjacent_flowing_water`：水蔓延进 1 格间隙成 flowing water，岩浆源邻流动水 →
    obsidian（gap 保持 water[level=1]）
  - `stone.flowing_lava_above_water`：流动岩浆(level=2) 在正上方 → 水格变 stone
  - `no_reaction.separated_by_wall`：石墙隔开的岩浆源/水源（独立远区）→ 均不变
  - `obsidian.water_falls_onto_lava_source`：水从上方流落到岩浆源 → obsidian
  - `grass.fades_under_roof` / `grass.open_sky_stays_grass`：石屋顶下草 → dirt；露天草保持 grass
- 回归（同一 DLL）：`worldsim_probe` **PASS 0 failure**（21 项，含改名后的 `grass.fades_under_roof`）、
  `worldsim_p0_verify` **13/13**、`worldsim_review3` 各项符合预期（石盖草 30t 现为 dirt；其余
  sapling/wheat/grass_open 不变）。

## 3. 诚实边界 / 下一轮
- 反应判定为格级（岩浆格自身邻域），未做 `BlockFormEvent` 取消/插件监听、fizz 音效粒子、实体（掉落物/
  生物）在岩浆/火中的伤害与点燃。
- 岩浆-水反应走规则写回，`observer` 会正常广播 0x08（与其它 worldplay 写一致）；未做比较器/红石读数
  与这些新方块的联动测试。
- 草 fade 仍为天空暴露近似（夜晚/方块光/雷暴不参与）；未做菌丝/灰化土等其它地表 fade。
- 下一轮：世界生成（worldgen P0）、维度（下界/末地）、容器 GUI/酿造、命令剩余项、重型真实内容进世界层。
