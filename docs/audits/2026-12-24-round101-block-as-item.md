# 第 139 轮（round 101）：真实 `Block.asItem()` / `Item.byBlock`（NMS BlockItemProbe 全量 1166 方块→物品映射）+ `new ItemStack(Blocks.X)` + block 派生 item tag

- 日期：2026-12-24（工作时段 22:40–次日 00:10 +08:00）
- 目标：接续 round 100 的边界清单首项——此前真实树 `RealShadowRuntime.blockAsItem` 只查 `BLOCK_ITEM`（仅模组 `BlockItem` 构造写入），vanilla `Blocks` 种子不是 `BlockItem` → **所有 vanilla 方块 `asItem()` 回落 `Items.AIR`**：`Blocks.OAK_LOG.asItem() == Items.AIR`、`new ItemStack(Blocks.OAK_LOG)` 得到 AIR 堆叠、block 派生 `ItemStack.is(TagKey)` 恒 false（biomeswevegone 的 compostables 等依赖 `block.asItem()` 的模组语义也受影响）。本轮用 Paper 1.21.11 NMS 探针导出全量 block→BlockItem 映射并接入真实 `blockAsItem`，同时把 `new ItemStack(Blocks.X)` 与 block 派生 item tag 实测打通；并消除 crafting 探针的读回滞后误报。
- 分支/提交：`protocol-393-play-verifier`（只推送该分支；`java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java` 为既有未暂存脏文件，本轮不暂存）。
- 轮次：goal round 101/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 100 基线（`0c95f67`） | **round 101（本轮，B4-82）** |
| --- | --- | --- |
| `Block.asItem()`（vanilla `Blocks`） | `blockAsItem` 仅查 `BLOCK_ITEM`（空）→ **一律 AIR** | **真实 `Item.byBlock(block)`**：`shadowBlockIndex()` → JNI `blockItemId` → C++ `block_items_data`（NMS 探针导出：**1166 方块 = 1025 BlockItem + 141 无物品(air)**；同名 1012、不同名别名 14）；无 BlockItem 方块（墙火把/墙告示牌/盆栽/墙旗/技术方块等）→ `Items.AIR`；模组方块仍走 `BlockItem` 构造 `BLOCK_ITEM` 关联 |
| `new ItemStack(Blocks.X, 1)` | `ShadowStacks.init` 调 `block.asItem()` → AIR | 真实重写构造器 → `ShadowStacks.init` → `blockAsItem` → 正确物品：`Blocks.OAK_LOG`→`Items.OAK_LOG`、`Blocks.REDSTONE_WIRE`→`Items.REDSTONE`、`Blocks.WHEAT`→`Items.WHEAT_SEEDS`、`Blocks.WALL_TORCH`→`Items.AIR` |
| block 派生 `ItemStack.is(TagKey)` | `new ItemStack(Blocks.OAK_LOG)` 是 AIR → false | `new ItemStack(Blocks.OAK_LOG).is(logs/oak_logs)` true、`OAK_PLANKS`∈`planks` true、`WALL_TORCH`（AIR）∈logs false |
| 数据来源 | — | **Paper NMS 探针** `BlockItemProbe`（`BuiltInRegistries.ITEM` BlockItem 反查 + 全量 `BuiltInRegistries.BLOCK`）；`block_items.tsv` 入库；与 `blocks.json`/`items.json`/`item_block_alias.json` 交叉校验全匹配（14 别名逐一相等） |
| 自测 | — | **`BlockItemsSelfTest` 50/50 PASS**（真实影子树 + `RealShadowSemantics.rewriteBlock` + 真实 `Items` 种子/identity + bridge JNI；9 同名、14 别名、17 air、4 个 `new ItemStack`、4 个 item tag + 2 结构检查）；**`block_items_probe.py`（C ABI）50/50 PASS**；`ItemTagsSelfTest` 33/33、`BlockTagsSelfTest` 29/29 回归 |
| crafting 探针 | r140 批次首跑出现“读回滞后一次点击”误报（单跑通过） | 根因确认：首阶段 Window Items 内容包晚于固定 sleep 到达；`crafting_probe.py` 首阶段改为 **轮询期望内容**（`wait_content`，3s 超时，断言不变），shaped 2x2/3x3 保持原逻辑；单跑 15/15；REL r141 重跑 **9/9 全清洁** |
| 回归 | screen 19/19、95/95、469；selftest 157；worldgen 85/93；REL 9/9；heavy 13/13 | **screen 19/19、95/95、469（RSS 667）；MixinSelfTest 157；worldgen 85/85 & 93/93；REL r141 9/9（selftest 504、crafting 15、container 66、command 485、func-op 45、func-nonop 36、harvest 44、mob 14、dimension 14）；heavy `--all` 首跑 11/13 清洁 + 2 例瞬态单根重试清洁（magic-vibe `client.command_tree_received`；fish-of-thieves 重启阶段 `joined=false`），roguelike 首跑 `MOD WORLD CONTENT VERIFIED`（diff 25,013、36/36）** |

**诚实结论**：vanilla `Blocks.X.asItem()`/`Item.byBlock` 不再一律 AIR，改为 NMS 探针导出的真实映射（1166 方块/1025 BlockItem/14 别名）；`new ItemStack(Blocks.X)` 与 block 派生 item tag 实测通过；真实 `Blocks` 种子路径由 screen/heavy 宿主覆盖（独立 JVM 因 `BlockRegistry` 需宿主表地址/共享内存不加载 `Blocks`，测试用 `blocks.json` 真实字母序 blockIndex 构造同款 `class_2248` 壳）。边界见 §4（24 个铜类物品映射目标在 `ShadowItemNames` 中缺失 → 对应 24 个方块 `asItem` 回落 AIR；host 侧暂无直接 `Blocks.X.asItem()` 断言；性能未测）。

## 1. 数据：NMS 全量 block→BlockItem 映射

### 1.1 探针与导出（权威来源，不手写猜测）

- `tools/codegen/lootgen/probe/BlockItemProbe.java`（新增）：`SharedConstants.tryDetectVersion(); Bootstrap.bootStrap();` 后遍历 `BuiltInRegistries.ITEM`，对 `instanceof BlockItem` 建 `block → item` 反查；再遍历 `BuiltInRegistries.BLOCK` 全部方块，逐块输出 `blockPath \t itemPath`；无 BlockItem 的方块输出 `air`（与真实 `Block.asItem() = Item.byBlock(block) = BY_BLOCK.getOrDefault(block, Items.AIR)` 一致）。
- 运行：`F:/JDK21` javac/java + `export_placement_rules.build_classpath(J:/MC-chajian/_testserver/versions/1.21.11/paper-1.21.11.jar, J:/MC-chajian/_testserver/libraries)`；输出 `blocks=1166 blockitems=1025 air=141`。
- `tools/codegen/lootgen/export_block_items.py`（新增）：可复跑探针，写 `tools/codegen/gen-block-items/block_items.tsv`（入库作生成输入，LF 规范），`--check` 复跑比对 **OK**（`r141-evidence/export-blockitems-*.log`）。
- `tools/codegen/gen-block-items/gen_block_items.py`（新增）：读 TSV，校验 1166/1025/141/14；与 mcdata 交叉校验（存在时）：
  - `blocks.json` 1166 名、`items.json` 1505 名全部匹配（0 未知）；
  - `item_block_alias.json` 14 条别名与 TSV 的 `block != item && item != air` 集合**逐一相等**；
  - 输出 `native/src/world/block_items_data.cpp`（1239 行，1166 表项，按方块短名排序；`--check OK`）与手写头 `native/src/world/block_items.h`。
- 统计（已核对 `r141` TSV）：
  - **同名 1012**（含 `air`→`air`；含 `stone`、`oak_log`、`chest`、`furnace`、`torch`、`oak_sign`、`white_banner` 等）；
  - **14 个不同名别名**：`redstone_wire→redstone`、`wheat→wheat_seeds`、`tripwire→string`、`carrots→carrot`、`potatoes→potato`、`beetroots→beetroot_seeds`、`cocoa→cocoa_beans`、`sweet_berry_bush→sweet_berries`、`cave_vines→glow_berries`、`melon_stem→melon_seeds`、`pumpkin_stem→pumpkin_seeds`、`powder_snow→powder_snow_bucket`、`torchflower_crop→torchflower_seeds`、`pitcher_crop→pitcher_pod`；
  - **141 个无 BlockItem 方块 → air**：盆栽 37、墙告示牌/墙悬挂告示牌 24、蜡烛蛋糕 17、墙旗 16、珊瑚墙扇 10、作物/茎/藤 9、墙头/墙骷髅 7、墙火把 4、炼药锅 3、其它 14（`air`、`cave_air`、`void_air`、`water`、`lava`、`fire`、`soul_fire`、`bubble_column`、`end_portal`、`end_gateway`、`nether_portal`、`moving_piston`、`piston_head`、`frosted_ice`）。
- C ABI（`block_items.h`）：`mc_block_item_id(block_name)`（短名或 `minecraft:` 完整名；返回完整物品 id；未知 NULL）、`mc_block_item_is_known`、`mc_block_item_count`（1166）。

### 1.2 blockIndex 索引空间（重要发现）

- `mc_reg_block_name(i)` 与 `BlockRegistry` 使用**字母序 blockIndex**（0=`acacia_button`、`air=19`，与 `BlockRegistry.AIR_BLOCK_INDEX=19` 一致；已验证 `mc_reg_block_name` 序列 == 对 `blocks.json` 1166 个名字排序后的序列，完全相等）。
- `blocks.json` 的 `id` 是注册表/网络序（`air=0`、`stone=1`），**不是** `shadowBlockIndex` 的取值空间。首版独立测试误用 `blocks.json id` → 映射到别的方块（大量失败同对象 `Items.AIR`/错位）；改用**名字排序后的下标**后通过。
- 说明：`blockAsItem` 的 JNI 参数是 `Block.shadowBlockIndex()`；宿主 `ShadowClassLoader` 用 `BlockRegistry.findBlock(named)` 播种（同为字母序），故 host 路径与测试一致。

## 2. 运行时接线

- `NativeBridge.blockItemId(int blockIndex)`：宿主 `mc_jni_blockItemId`（jvm_host，注册 `(I)Ljava/lang/String;`）+ bridge 独立导出 `Java_com_mcchajian_rt_NativeBridge_blockItemId`（`block_items_jni.cpp`）；`blockIndex → mc_reg_block_name → mc_block_item_id`；越界/表外（模组方块）→ NULL。
- `RealShadowRuntime`：
  - `SHADOW_ITEMS_BY_ID`（完整物品 id → 种子 Item 对象），在 `registerShadowItem` 与 `SHADOW_ITEM_NAMES` 同步写入；
  - `blockAsItem(block)`：`BLOCK_ITEM`（模组 BlockItem 构造登记）优先 → 否则 `block.getClass().getMethod("shadowBlockIndex")` → `NativeBridge.blockItemId(idx)` → `shadowItemById(itemId)`（identity 表；缺失则 `shadowClass("net/minecraft/class_1802")` + `ShadowItemNames.fieldForItem` 反射读静态字段并回填）→ 失败/无表项 → `airItem()`（`Items.AIR`）。
  - 保留真实语义：无 BlockItem 方块返回 `Items.AIR`（不是 null）；biomeswevegone 的 `block.asItem().getDefaultInstance().is(Items.AIR)` 依赖此点。
- `Block.method_8389` 由 `RealShadowSemantics.rewriteBlock` 改写为 `blockAsItem`（既有改写，本轮实现被调 helper）；`new ItemStack(Blocks.X, 1)` 走生成构造器 `ShadowStacks.init`：`((ItemLike)block).method_8389()` → `blockAsItem` → 正确 Item；`ItemStack.is(TagKey)` 走 round 100 的 `itemStackIsTag`（identity 表仍按物品对象查）。
- `ItemTagsSelfTest`/`BlockTagsSelfTest` 的既有行为不变；`ItemTagsSelfTest` 仍 33/33。

## 3. 实测与证据

### 3.1 C ABI 探针（`block_items_probe.py`，ctypes 直调 DLL）

`50 checks` 全 PASS（`r141-evidence/blockitems-cprobe.log`）：
- `mc_block_item_count()==1166`；
- 9 同名（oak_log/stone/oak_planks/grass_block/chest/furnace/torch/oak_sign/white_banner）；
- 14 别名全部；
- 17 个 air 方块（wall_torch/redstone_wall_torch/soul_wall_torch/oak_wall_sign/oak_wall_hanging_sign/potted_oak_sapling/white_wall_banner/moving_piston/piston_head/water/lava/fire/attached_pumpkin_stem/candle_cake/air/cave_air/end_portal）；
- 完整 `minecraft:` 输入（oak_log、redstone_wire）；未知 `not_a_block`/`modded:custom_block` → NULL；
- `mc_block_item_is_known` 5 例。

### 3.2 Java 全链路自测（`BlockItemsSelfTest`，50 checks）

`50 passed, 0 failed`（`r141-evidence/final-BlockItemsSelfTest-r141.log`）：
- `blocks.json` 解析并按名排序得到 1166 个真实 blockIndex（air=19 校验）；`Items.AIR` 种子存在；
- `Block.method_8389`（真实 `Rewritten → blockAsItem`）返回对象与 `Items` 种子**同一 identity**：9 个同名 + 14 个别名 + 17 个 air 方块（`Blocks.X.asItem()==Items.AIR`）；
- 真实构造器 `new ItemStack(Blocks.OAK_LOG, 1)`：`getItem()==Items.OAK_LOG`；`WALL_TORCH`→AIR；`REDSTONE_WIRE`→`Items.REDSTONE`；`WHEAT`→`Items.WHEAT_SEEDS`；
- block 派生 item tag：`new ItemStack(Blocks.OAK_LOG).is(logs)`/`is(oak_logs)` true；`OAK_PLANKS`∈`planks` true；`WALL_TORCH`∈`logs` false。
- 测试方式说明：独立 JVM 无法直接加载 `Blocks` 种子——`class_2246` 种子会触发 `BlockRegistry.<clinit>`，其要求宿主在 JVM 创建前写入 `MCCHAJIAN_REG_TABLE`/`MCCHAJIAN_DEFAULT_STATE`（C++ 表地址）并校验共享内存布局；独立进程没有这些。测试改为读取 `blocks.json` 的真实字母序 blockIndex、构造同款 `class_2248` 壳并调用 `shadowBlockIndex(id)`（vanilla 种子方块除 `FIRE`/`BEEHIVE`/`BEE_NEST` 外正是基类 `class_2248` 实例；`blockAsItem` 只依赖 `shadowBlockIndex` 与 block→item 表，语义等价）。真实 `Blocks` 种子 + 宿主路径由 screen/heavy 覆盖（heavy 中 big-globe 等模组初始化会走 `blockAsItem`）。

### 3.3 回归

- `MixinSelfTest` 157/157；`ItemTagsSelfTest` 33/33；`BlockTagsSelfTest` 29/29；C ABI `item_tags_probe` 41/41、`block_tags_probe` 44/44、`block_items_probe` 50/50。
- screen heavy：`large 19 32 0 667`、19/19 root、95/95 initialized、targets 469、exit 0。
- worldgen：85/85（no-bot）、93/93（full）。
- REL r141（`build/rel-r141/`，`r141-evidence/rel-r141-*`）：**9/9 全清洁**（selftest 504、crafting 15、container 66、command 485、func-op 45、func-nonop 36、harvest 44、mob 14、dimension 14）。
- 重型 `--all`：见 §5。

### 3.4 crafting 探针消抖（诚实记录）

- 现象：REL r140 与 r141 **首跑** crafting 均 exit=1（r140：8/15 失败；r141 首跑同样症状，日志已被清洁重跑覆盖）；host 日志证明第一次 shift-click **实际正确**把 oak_log 放入 grid slot 1（与 r139 相同），但 bot 侧读回**整体滞后一次点击**：`after_place` 等于初始 Window Items（37=crafting_table/38=iron_pickaxe），`after_take` 才等于 r139 的 `after_place`；随后点击用旧 `state` 错位。单独重跑即 15/15 通过；crafting 探针启动的 host `--classes` 仅 `java/rt/build/classes;java/demo/build/classes`（**无 shadow 层**），本轮/上轮 shadow/runtime 改动未加载。
- 处理：`tools/server-bench/crafting_probe.py` 增加 `wait_content(bot, start, predicate, timeout=3.0)`，**仅首阶段**（初始 Window Items 46 槽、creative slot 后热栏就位、shift-click 原木入格+结果、shift-click 取结果）改为轮询期望内容；断言完全不变（超时后仍以实际末态断言失败）；shaped 2x2/3x3 保持原 sleep+读回（一次尝试把全部阶段改成轮询反而使 shaped 首击状态错位，已回退为仅首阶段）。
- 验证：单跑 15/15（`r141-evidence/crafting-poll2*.log/json`）；随后完整 REL r141 重跑 **9/9 清洁**。

## 4. 边界与差距清单（诚实）

1. **24 个铜类物品**（`copper_bars`/`copper_chain`/`copper_lantern` × 8 变体）：`ShadowItemNames` 未映射（round 100 边界；`Items` 中为 `WeatheringCopperItems` 或无字段）→ 这 24 个方块在 C++ 表中有真实 item id，但 `shadowItemById` 解析不到种子 Item 对象 → `blockAsItem` 回落 `Items.AIR`（对应 24 个方块 `asItem()` 返回 AIR，item tag 判定 false）。其余 1142 个有物品方块映射目标均在 `ShadowItemNames` 中。
2. **独立 JVM 不加载 `Blocks` 种子**：`BlockRegistry` 需要宿主 JVM 前环境（C++ 表地址 + 共享内存校验），测试用 `blocks.json` 索引 + `class_2248` 壳等价替代；`FIRE`/`BEEHIVE`/`BEE_NEST` 子类与真 `Blocks` 字段种子未在独立自测中直接断言（host screen/heavy 覆盖初始化路径，但无 `Blocks.X.asItem()` 的直接 host 断言）。
3. **性能未测**：`blockAsItem` 每次调用含一次反射 `shadowBlockIndex()` + JNI + identity 表查找（`BLOCK_ITEM` 命中则短路）；未做缓存/基线；热循环可缓存。
4. **模组方块**：`blockAsItem` 仍优先 `BLOCK_ITEM`（`BlockItem` 构造写入）；无 BlockItem 的模组方块/表外索引返回 AIR（与真实 `Item.byBlock` 默认一致）；数据包新增方块若经影子 `BlockItem` 构造则走 `BLOCK_ITEM`（既有行为），不依赖本表。
5. **`Item.byBlock`（按 Block 取 Item 的静态 API）**：本轮只实现 `Block.asItem()`（真实树改写走 `blockAsItem`）；`Item.byBlock(Block)` 自身（若被模组直接调用）仍为生成表 nullptr/未映射，未在真实树改写；需要时下一轮可接到同一 C++ 表（`Item.byBlock` 返回 BlockItem 或 `Items.AIR`）。
6. **blockItems 数据仅 vanilla 静态 1166 方块**；探针输入为 Paper 1.21.11 NMS（与 blocks.json/items.json/aliases 交叉校验一致）；若版本升级需重跑 `export_block_items.py`。
7. **crafting 探针 shaped 阶段**仍为 sleep+读回（本轮未改；在 0 负载下稳定；若批次仍偶发可后续同样轮询化，但需谨慎处理 cursor 状态）。r141 首跑失败日志未单独归档（被清洁重跑覆盖），r140 首跑失败日志在 `r140-evidence/`。
8. **旧边界不变**：结构放置引擎、voxel 形状、BE 存储、数据包 tag、24 铜类 item tags 映射、`EnchantmentHelper.hasTag`（附魔标签）、`ItemStack.getTags()`、round 95 停用实验代码清理等仍待后续轮次。

## 5. 重型 `--all`（round 101 最终）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r141-final.log 2>&1
```
批跑（`23:26:18–23:57:51`，exit 0；归档 `r141-evidence/join-r141-final.log` + retry 日志/结果）：
- **首跑 11/13 清洁**（`failed_checks=[]`）：cc-tweaked、artifacts、farmers-delight-refabricated、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe。
- `roguelikedungeons`：**首跑 `MOD WORLD CONTENT VERIFIED (saved-world region diff)`**、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`、107.7s；`diff_total=25,013`、`changed_chunks=12`、`y -60..116`、36/36 断言；与 round 98–100（25,001/25,004/25,008）同构。
- **2 例瞬态失败，均单根 `--slug` 重试清洁**（同一构建）：
  1. `magic-vibe-decorations`：仅 `client.command_tree_received` 失败（已知随机瞬态；root init/join/world command 均过）；`--slug` 重试 114.7s → `failed_checks=[]`（`retry-r141-magic-vibe.log`）。
  2. `fish-of-thieves`：`server.fillbiome_persist`/`data_persist`/`recipe_persist`/`place_persist`/`entity_persist`/`modblock_persistence` 6 项失败——均来自**重启阶段**：`restart_persist.joined=false, exit_code=1`（第一主机 `first_save_clean=true`、sidecar 正常；`host2.log` 显示第二主机正常运行到 tick 139 / 0 玩家，probe 未加入）；`--slug` 重试 222.9s → `failed_checks=[]`（含重启阶段全过；`retry-r141-fish.log` / `r141-heavy-fish-retry-result.json`）。
- 结语：`Block.asItem()` 从“vanilla 一律 AIR”换成 NMS 全量映射后，**首跑 11/13 + 2 例瞬态单根重试清洁 = 13/13**；roguelike 真实世界内容验证首跑保持；无 round-101 回归证据（fish 重启失败在 `host2` 未进入世界；同构建重试全过，归为重启加入时序/环境瞬态，与 `blockAsItem` 无直接因果证据；后续可给 restart join 加重试/放宽等待以消抖）。新语义边界（24 铜类、`Item.byBlock`、宿主 `Blocks` 断言、性能）已记录在 §4。

## 6. 提交

- 本轮变更提交到 `protocol-393-play-verifier`（父提交 `0c95f67` B4-81），并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`；审计、NMS 探针/导出/生成器、`block_items.tsv`、`block_items_data.cpp`、JNI、`blockAsItem`、`BlockItemsSelfTest`、`block_items_probe.py` 与 crafting 探针消抖随该提交入库。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 补 24 个铜类物品的 `ShadowItemNames` 映射（`WeatheringCopperItems` 动态注册：`Items.COPPER_BARS.get(state)` 等 → 让 24 个方块 `asItem()` 返回真实铜物品，item tag 同步）；② `Item.byBlock(Block)` 真实化（复用 `block_items_data`）与 host 侧 `Blocks.X.asItem()` 直接断言；③ 把 `BlockItemsSelfTest`/`ItemTagsSelfTest`/`BlockTagsSelfTest`/`block_items_probe`/`item_tags_probe`/`block_tags_probe` 纳入 REL runner，并给 heavy restart join 加读回/重试消抖；④ 继续 objective 第 1 项残余边界与 round 95 停用代码清理。
