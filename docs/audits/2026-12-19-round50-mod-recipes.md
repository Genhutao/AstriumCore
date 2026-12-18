# 第 50 轮（B3-4）审计：模组 jar 配方进入真实合成台与熔炉（smelting/blasting/smoking）

日期：2026-12-19
基线：`4b8c454`（B3-3 模组方块放置/连接）。本轮补齐"模组配方不进真实合成/熔炼"缺口：
此前 C++ 配方表只含内嵌 1470 条原版 + `--datapack-dir` 世界数据包，模组 jar 的
`data/<ns>/recipe/*.json`（fish-of-thieves 122 条、graveyard 150 条、friends-and-foes 22 条…）
完全没进运行时；合成台 `crafting_find_recipe` 与熔炉 `furnace_find_recipe` 对模组配方一律无解。

## 1. 实现
- **native `recipe_export.cpp`**：
  - 新增 `load_mod_recipes(BuildContext*, mods_dir)`：`std::filesystem` 遍历 `--mods` 目录顶层
    `*.jar`（按文件名排序，确定性）；用既有安全 zip 读取器 `ziprd`（`mc_dp_zip_open_file`，
    64 MB / 4096 条目上限）逐条扫描中央目录，仅对 `data/<ns>/recipe(s)/**.json` 条目
    （`mc_datapack_recipe_path_to_id` 过滤）解压并调用与 vanilla/数据包**同一解析器**
    `emit_recipe`（`mc_datapack_parse_recipe`；未支持类型仍按 type 计数，不伪造）；
  - `recipes_load_impl(world_dir, mods_dir)`：vanilla 内嵌 → 世界数据包（若给）→ 模组 jar；
    同 id 后者覆盖（模组可覆盖原版/数据包同 id）；`publish_records` 生成同一张 C++ 扁平表；
  - `mc_datapack_recipes_load_vanilla()` 读取 `MCCHAJIAN_MODS_DIR`（`main.cpp` 在装载配方前已把
    `--mods`/环境变量写入）→ 无模组启动（REL/自测）仍恰好 1470 条；重型宿主自动叠加模组配方；
    `mc_datapack_recipes_load(world_dir)` 同样追加模组配方。
- **native 消费端（零改动即生效）**：
  - `crafting_rules.cpp` `crafting_find_recipe`（shaped 含镜像 / shapeless）直接读新表 →
    模组原料/模组产物参与真实合成台匹配；`recompute_crafting_result` 以字符串 id 写入结果槽；
  - `furnace_rules.cpp` `furnace_find_recipe` 按 `smelting`/`blasting`/`smoking` 从新表建缓存
    （direct 原料 + 标签原料）→ 熔炉/烟熏炉/高炉真实烹饪；`furnace_cook_time` 原版 200/100/100。
- **Java `RecipeRegistry`**：模组命名空间（`ModLoader.loadedModIds()` 命中的 ns）配方在 Bukkit
  Recipe 层**整条跳过**（Bukkit `Recipe` 以 Material/ItemStack 表示，无法承载模组物品/原料），
  并打印 `[recipe] 模组配方 N 条由 native 合成/熔炉处理`；数据包命名空间（如 `r19probe`）仍按
  旧行为进入。因此 `/recipe`、RecipeBook 与 `Server#getRecipesFor` 保持 **1470 条原版**口径
  （heavy 的 `server.recipe_command` 1458/1470 断言不变）。
- **模组物品进入容器点击事务（B3-4b，本轮必需的前置修复）**：此前 `InventoryBridge`
  `describeContainerItems` 对模组物品一律标记 unknown（类注释明写"模组物品不参与容器事务"），
  且 native `prepare_stored_slot_edits` 用 `furnace_item_name_by_id` 反查玩家槽物品名（模组 id
  不在原版表 → 整次点击失败）→ 模组物品**无法**从背包拿起放进合成格/熔炉输入，也无法作为
  光标物品。本轮补齐：
  * `describeContainerItems`：模组物品以运行时 item id 为 descriptor（prototype-only、无组件、
    可堆叠），不再 unknown；
  * `prepareContainerItems`：允许运行时 id 越出原版 `itemMaterials` 表；`OWNER_PLAYER` 模组
    物品克隆为 `ItemStack.modItem`；`OWNER_TOP/CURSOR` 模组 id 经 `ModItemRegistry.nameOf`
    构造 `ItemStack.modItem`；
  * native：`InventoryBridge.modItemName(I)Ljava/lang/String;` 新 JNI 绑定，
    `prepare_stored_slot_edits` 在 `furnace_item_name_by_id` 未命中时回调它取完整 id；
  * `ModItemRegistry` 边界注释同步更新（支持 prototype-only 堆叠进出容器；组件仍不支持）。
- **探针 `heavy_join_probe`**：新增 `server.mod_recipes`（按目标模组）：
  - graveyard：`graveyard:acacia_coffin`（8×`minecraft:acacia_planks` 环形 + 中心
    `graveyard:dark_iron_ingot` → 1×`graveyard:acacia_coffin`）——模组原料 + 模组产物；
  - friends-and-foes：`friendsandfoes:copper_button`（2×`minecraft:copper_ingot` 竖排 →
    2×`friendsandfoes:copper_button`）——纯原版原料 → 模组产物；
  - fish-of-thieves：烟熏炉 `fishofthieves:ancientscale` + 煤 → `fishofthieves:cooked_ancientscale`
    （kind=2 100 ticks）——模组原料 + 模组产物；
  - 交互：完整走 Open Screen(0x39)/Container Click(0x11)/Set Content(0x12) 序列；每次点击前
    重新读取最新 `stateId`（熔炉族 tick 会推进 stateId，旧 state 会被静默拒绝——本轮踩坑）；
    结果槽出现后 shift-click 取走，断言产物 mod 运行时 id 进入玩家背包（槽 10..45）。

## 2. 实测（heavy-r32 + 新 Java + 新 shadow/zip）
- `the-graveyard-fabric`：`JOIN_OK, failed_checks=[]`（148.6 s）——
  `coffin_crafted_1_mod_result`（结果槽 `[1505,1]` = 运行时 `graveyard:acacia_coffin`）、
  `coffin_taken_to_inventory`；11 次点击（8 木板右键入环 + 模组锭入中心 + shift 取结果 + 4 次修正）；
- `friends-and-foes`：`JOIN_OK, failed_checks=[]`（121.2 s）——
  `copper_button_crafted_2_mod_result`（`[1512,2]`）、`copper_button_taken`（纯原版原料→模组产物）；
- `fish-of-thieves`：`JOIN_OK, failed_checks=[]`（223.7 s）——
  `smoker_fed_input_fuel`（输入 `[1505,1]` ancientscale、燃料 `[896,1]` coal）、
  `smoker_output_cooked`（`[1518,1]` cooked_ancientscale，100 ticks）、`smoker_taken_cooked`（背包 1）。
- 三个目标的既有 `server.recipe_command`（`/recipe giveall` 1470 条 / 1458 条 0x48）全部保持通过
  （模组命名空间配方在 Java `RecipeRegistry` 被跳过，不计入 Bukkit/RecipeBook 1470 口径）。
- **探针解析修正**：`decode_chunk_biomes` 原用 `parse_chunk_payload`，遇到含方块实体的区块
  （本轮在 (0,0) 放了烟熏炉）会抛 `unexpected block entities` → 重启后 `desert_sample=null`
  误报 `server.fillbiome_persist`。新增 `_chunk_sections_only` 只解析 heightmap+24 段（biome
  单元）并在 BE 尾部前停止；重跑 fish 后 `fillbiome_persist` 通过（服务端 biomes.dat 恢复本身
  正常，`[biomes] 侧车已加载: 2 个区块`）。

## 3. 回归
- REL（rel 宿主 + 新 Java/native）：
  - `crafting_probe` **15/15**（原版 2x2/3x3 合成台不变）；`container_round2_probe` **66/66**；
  - `command_probe` **466/466**（`/recipe` 1470 口径、容器/命令）；`functional` op **41/41**、
    nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe` **14/14**；
  - `CommandExecutionSelfTest` **504/504**；`CommandSelfTest` 35/35。
  - `RecipeSelfTest` 需带 `MCCHAJIAN_RECIPE_TABLE(_FILE)` 表文件运行（隔离 JVM 设计），未在无表
    环境直接运行（不属本轮回归失败；`CommandExecutionSelfTest` 内配方断言已过）。
- heavy-r32：
  - graveyard / friends-and-foes / fish-of-thieves `failed_checks=[]`（§2）；
  - big-globe `failed_checks=[]`（212.3 s；其 jar 5124 条目 > ziprd 4096 上限被跳过，无 JSON 配方，
    行为不变）；
  - 严格屏幕：`large 19/32`、root-init **19/19**、`loaded=95 initialized=95 failed=0`、
    `mixin-targets=254`、峰值 585 MiB（较 r30 的 571 MiB 略升，来自模组配方表/容器测试回归）。
- **探针解析修正**：`decode_chunk_biomes` 原用 `parse_chunk_payload`，遇到含方块实体的区块
  （本轮在 (0,0) 放了烟熏炉）会抛 `unexpected block entities` → 重启后 `desert_sample=null`
  误报 `server.fillbiome_persist`。新增 `_chunk_sections_only` 只解析 heightmap+24 段（biome
  单元）并在 BE 尾部前停止；重跑 fish 后 `fillbiome_persist` 通过（服务端 biomes.dat 恢复本身
  正常，`[biomes] 侧车已加载: 2 个区块`）。

## 4. 边界与未覆盖（如实）
- **模组物品注册缺口（fish）**：fish 的 `fishofthieves:fish_bone`、`fishofthieves:acacia_fish_plaque`
  等在方块表/配方中出现，但**运行时物品表未注册**（`/give` 返回 Unknown item）；因此
  `bonemeals_from_fish_bone`、fish plaque 等配方目前无可用原料/产物（若强制合成，结果槽
  编码 `Unknown mod item` → `encode_stored_window` 失败并关窗——本轮实测确认）。需后续排查
  fish 的 BlockItem/动态注册路径（属模组内容注册缺口，不是配方表问题）。
- **容器点击的模组物品**：仅 prototype-only（空组件 patch、64 堆叠）可经玩家槽/光标/顶槽流转；
  带组件的模组物品（附魔/自定义名等）仍拒绝（`ModItemRegistry` 边界）；护甲槽/装备分类不适用；
  容器事务的 `fuel`/`smeltable` 分类回调只对玩家槽生效 → 模组鱼放入熔炉输入需手动点放（不能
  shift-click 自动归类），燃料用原版煤 shift-click 路由；光标燃料（shift 之外的普通点击放燃料槽）
  仍因 cursor 未分类而被 `may_place` 拒绝（既有行为，本轮未改）。
- **模组标签原料**：`#fishofthieves:coconut_logs` 之类模组 tag 在 `match_ing`/`furnace_find_recipe`
  中经 `furnace_item_in_tag`（生成的**原版**标签成员表）解析 → 模组 tag 原料目前不匹配；
  使用模组 tag 的配方（如 `coconut_planks`）不可合。原版 tag 原料（`#minecraft:...`）在模组
  配方中可用。
- **Java 侧不暴露模组配方**：`/recipe give|take`、RecipeBook、`Server#getRecipesFor`、
  Bukkit 配方 API 仍只有原版/数据包配方；模组配方的配方书解锁/进度（advancement）不接入；
  `RecipeRegistry` 仅打印跳过计数；`/recipe give *` 仍 1470 条。
- **配方类型**：合成台支持 shaped（含镜像）/shapeless；熔炉族支持 smelting/blasting/smoking；
  `campfire_cooking` 无对应方块刻（`furnace_kind_of_state` 无营火），模组 `smithing_transform`/
  `crafting_transmute` 等仍不在合成台/熔炉路径（原版同类亦保持既有边界）；`crafting_special_*`
  仍只计数跳过。
- **jar 扫描限制**：仅 `--mods` 目录顶层 `*.jar`（按文件名排序）；不扫描嵌套 jar
  （`META-INF/jars/*.jar`）与目录形式模组；`ziprd` 上限 64MB/4096 条目 → 超过者整包跳过
  （big-globe 5124 条目被跳过；它本身也没有 JSON 配方，用 ScriptedRecipe 代码注册，不在本轮
  范围）。重复 id 后者覆盖（模组可覆盖原版同 id 配方）。启动时每 jar 由 `mc_dp_zip` 整读入内存
  （≤64MB）后释放；未做启动耗时基准。
- **合成交互**：仅覆盖 3x3 标准合成台与烟熏炉；`crafting_probe` 已验证原版 2x2/3x3 不变；
  模组配方在合成台的**解锁/配方书**未接入，仅可手动摆放原料合成。
- **结果物品编码**：结果槽/输出槽的模组物品依赖 `ContainerStackCodec`（运行时物品 id +
  空组件 patch）；未注册物品或带组件的模组产物无法进容器同步（见上）。
- **客户端配方同步**：未向真实客户端发送模组配方定义（客户端本身有模组数据）；服务端
  合成台结果以 0x12 内容同步，真实客户端可显示；Recipe Book 不列模组配方。
