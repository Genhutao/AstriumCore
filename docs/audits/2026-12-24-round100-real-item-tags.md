# 第 138 轮（round 100）：真实物品标签（198 core item tag + 22 字段别名）与 `ItemStack.is(TagKey)` 真实化

- 日期：2026-12-24（工作时段 21:16–22:55 +08:00）
- 目标：继续推进 goal 第 2 项“重型模组真实语义”与第 1 项“主玩法完备”。round 99 落地真实 **block** tag 后，本轮处理 **item** tag：`ItemStack.is(TagKey)` 在生成分发表中原本是 `nullptr`（未映射），真实 intermediary 树加载期由 `RealShadowSemantics.rewriteItemStack` 改写到 `RealShadowRuntime.itemStackIsTag`，而该函数此前只查内存里的 `STACK_TAGS` 动态集合（vanilla item tag 恒 false）。模组的配方/燃料/工具/食物/附魔判定大量依赖 `ItemTags`（`logs`、`planks`、`enchantable/*`、`arrows`…），本轮从 1.21.11 客户端 jar 的 core datapack 提取全部 **198 个 item tag / 1897 条展开成员**（含 22 个 `ItemTags` 字段名别名）并接入真实查询，同时建立 `Items` 种子对象 → 物品 id 的 identity 映射。
- 分支/提交：`protocol-393-play-verifier`（只推送该分支；`java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java` 为既有未暂存脏文件，本轮不暂存）。
- 轮次：goal round 100/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 99 基线（`c2ddebf`） | **round 100（本轮，B4-81）** |
| --- | --- | --- |
| `ItemStack.is(TagKey<Item>)` | 生成表 `nullptr`；真实树 `RealShadowRuntime.itemStackIsTag` 仅查 `STACK_TAGS` 动态集合 → **vanilla item tag 恒 false** | **真实 vanilla item tag 成员**：真实树加载期改写 → `RealShadowRuntime.itemStackIsTag` → `NativeBridge.itemTagContains` → JNI → C++ `item_tags_data`（198 tag + 22 别名）；`oak_log` ∈ `logs/oak_logs/logs_that_burn`、`oak_planks` ∈ `planks`、`arrow` ∈ `arrows`、`iron_helmet` ∈ `enchantable/armor|head_armor`（3 层嵌套）、`zombie_head` ∈ `noteblock_top_instruments`、`cobblestone` ∈ `stone_tool_materials`、`sweet_berries` ∈ `fox_food` |
| `ItemTags` 影子字段别名 | — | 22 个（21 个 `<x>_enchantable` ↔ `enchantable/<x>`；`note_block_top_instruments` ↔ `noteblock_top_instruments`）；198 个 `ItemTags` 种子字段全覆盖 |
| 物品身份映射 | 无（`Items` 种子对象无 id/name；`ItemId` 仅覆盖注册内容 `CONTENT`） | `ShadowItemNames`（生成）：`Items`(class_1802) 的 **1481** 个 Item 字段（`field_XXXX`）→ `"minecraft:<item>"`；`ShadowClassLoader` 种子时登记 identity 表；`ItemStack.is(TagKey)` 经此解析物品 id |
| 生成表/自测 | — | **`ItemTagsSelfTest` 33/33 PASS**（真实影子树 + `RealShadowSemantics` 改写 + 真实 `Items` 种子 + 真实生成 `method_31573`）；**`item_tags_probe.py`（C ABI）41/41 PASS**（表计数 220、35 contains、4 is_known）；`BlockTagsSelfTest` 29/29 回归 |
| 回归 | screen 19/19、95/95、469；selftest 157；worldgen 85/93；REL 9/9；heavy 13/13 | **screen 19/19、95/95、469（RSS 664）；MixinSelfTest 157；worldgen 85/85 & 93/93；REL r140：8/9 首跑清洁 + crafting 单跑重试 15/15（首跑一次点击内容包滞后，详见 §3.4，host 无 shadow 层、与 item tags 无关）；heavy `--all` 13/13 首跑全清洁、零重试（roguelike 仍 `MOD WORLD CONTENT VERIFIED`、diff 25,008、36/36、108.4s）** |

**诚实结论**：`ItemStack.is(TagKey)` 不再对 vanilla item tag 恒 false，改为真实 core datapack item tag 数据驱动；`Items` 种子 Item 对象可解析出完整物品 id（1481/1505 物品，缺 24 个铜类，见边界）。真实接入点是 `RealShadowRuntime.itemStackIsTag`（`RealShadowSemantics.rewriteItemStack` 改写），本轮同时核清了 round 99 之后对 `RealShadowSemantics`/`ShadowItemTags` 的误判并修正了注释与审计描述。

## 1. 关键发现：真实树的方法改写（先纠正路径认知）

在 `ShadowClassLoader.findClass` 中，`realIntermediaryTree()` 为真时会调用 `RealShadowSemantics.rewrite(internalName, bytes, ...)`，它在加载期把若干生成方法体改写到 `RealShadowRuntime` 的真实值语义 helper（round 99 时 `BlockStateBase#is(TagKey)` 尚无改写，故走 curated/generated 路径；本轮确认 `ItemStack.is(TagKey)` 不同）：

- `net/minecraft/world/item/ItemStack`（class_1799）：`method_31573(TagKey)` → `RealShadowRuntime.itemStackIsTag`；`method_7909()` → `itemStackGetItem`；`method_31574(Item)` → `itemStackIsItem`；`method_7960()` → `itemStackIsEmpty` 等。
- `net/minecraft/world/item/Item`（class_1792）：`method_8389()`（`asItem`）→ `RealShadowRuntime.itemAsItem`（**已真实**：返回 `item` 自身；字节码 `dlp.h()` 仅 `aload_0/areturn`）。
- `net/minecraft/world/level/block/Block`（class_2248）：`method_8389()` → `RealShadowRuntime.blockAsItem`（`BLOCK_ITEM` 映射，无则 `Items.AIR`；vanilla `Blocks` 字段未走 `BlockItem` 构造 → 目前返回 AIR，见 §3 边界）。

因此：
1. **真实行为落点**是 `RealShadowRuntime.itemStackIsTag`（本轮把 `STACK_TAGS` 动态集合查询保留，后接真实 item tag 表查询）；`method_31573` 的生成源码/curated 规则（`ShadowItemTags.isStack`）在真实树**被改写覆盖**，仅作非真实树/回退路径。
2. 首轮独立测试里出现“`ShadowItemTags.isStack` 直接调用 true、`method_31573` 返回 false 且不打印其 debug”正是该改写的证据；据此把实现落到 `itemStackIsTag`，并把 `ShadowItemTags`/curated 注释改为“回退入口”（同时恢复 extra-src，移除调试打印）。
3. `Item.asItem` 的 curated `expr:this` 与真实 `itemAsItem` 语义一致（对齐生成源码/回退），不是本轮行为变化；`ItemStack.is(TagKey)` 是真实行为变化。

## 2. 本轮改动

```
 A native/src/world/item_tags.h                    （查询 API：contains / is_known / count）
 A native/src/world/item_tags_data.cpp             （生成：220 表项 = 198 真实 + 22 别名 / 2323 成员引用）
 A native/src/world/item_tags_jni.cpp              （独立 JVM 测试用 JNI 导出 itemTagContains）
 A tools/codegen/gen-item-tags/gen_item_tags.py    （jar + items.json + mapping tiny → item_tags_data.cpp + ShadowItemNames.java）
 A java/rt/src/com/mcchajian/rt/mixin/ShadowItemNames.java（生成：1481 field→item 映射）
 M native/src/host/jvm_host.cpp                    （mc_jni_itemTagContains + 注册）
 M java/rt/src/com/mcchajian/rt/NativeBridge.java  （itemTagContains）
 M java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java（itemStackIsTag 真实查询；identity 表 registerShadowItem/shadowItemId；shadowItemStackInTag 回退 helper）
 M java/rt/src/com/mcchajian/rt/mixin/ShadowClassLoader.java（种子 class_1802 值 → 登记 identity 表）
 A tools/codegen/gen-nms/extra-src/net/minecraft/ShadowItemTags.java（回退入口）
 M tools/codegen/gen-nms/dispatch/curated-methods.txt（ItemStack.is(TagKey) java_native 回退；Item.asItem 对齐 expr:this）
 A java/rt/src/com/mcchajian/rt/mixin/selftest/ItemTagsSelfTest.java（33 checks）
 A tools/server-bench/item_tags_probe.py           （C ABI 41 checks）
 A docs/audits/2026-12-24-round100-real-item-tags.md（本文件）
```
（`FabricApiClassLoader.java` 既有脏文件不暂存；构建产物不入库。）

### 2.1 数据生成（`gen_item_tags.py`）

- 输入：`1.21.11.jar`（sha256 记录在产物头）、`reference/mcdata/items.json`（1505 物品名，sha256 记录）、`build/fabric-r12z/mappings/fabric-1.21.11-official-intermediary-named.tiny`（Items 字段映射）。
- **item tags**：读取 `data/minecraft/tags/item/**.json` 共 **198** 个；`values` 支持字符串/`{id, required}`；`#minecraft:...` 递归展开（环/缺失检测）；原始条目 1172、展开后真实唯一成员 1897、表内成员引用 2323（含别名副本）；nested 缺失 0 / 缺失 tag 0 / 环 0；全部成员均在 items.json 中（0 未知物品）。
- **字段别名**（与 `static-seeds.tsv` 的 198 个 `ItemTags`(class_3489) 种子字段逐一核对，全覆盖）：
  - `enchantable/<x>` ↔ `<x>_enchantable`（21 个：armor、bow、chest_armor、crossbow、durability、equippable、fire_aspect、fishing、foot_armor、head_armor、leg_armor、lunge、mace、melee_weapon、mining、mining_loot、sharp_weapon、sweeping、trident、vanishing、weapon）；
  - `noteblock_top_instruments` ↔ `note_block_top_instruments`。
  - 表项 = 198 + 22 = **220**（key 用完整 `minecraft:<tag>`；同时接受别名）。
- **物品映射**（`ShadowItemNames.java`）：Items(class_1802) 的 `Ldlp;`(Item) 字段 → 完整物品 id；共 1481 字段；3 个字段名/物品名例外：`DRY_SHORT_GRASS→short_dry_grass`、`DRY_TALL_GRASS→tall_dry_grass`、`CUT_STANDSTONE_SLAB→cut_sandstone_slab`。
- **未映射 24 个物品**：`copper_bars`/`copper_chain`/`copper_lantern` 及 7 组氧化/打蜡变体（3 类 × 8 = 24）。1.21.11 的 `Items` 中基础 3 个字段类型是 `WeatheringCopperItems`（`class_11708`），其余 21 个变体无 `Items` 字段——不是 `Item` 种子对象，无法从 `ItemStack` identity 映射。**边界**：这些物品的 `ItemStack.is(itemTag)` 返回 false（尽管 C ABI 表里它们仍在相关 tag 中，如 `copper_helmet` 在 `enchantable/armor`——铜盔甲是普通 Item 字段，已映射；铜栏杆/链/灯笼未映射）。
- 示例成员：`logs` 44（`oak_logs` 等 8 个 `#` 子 tag 展开）、`planks` 全木板、`arrows` 3、`enchantable/armor` 29（3 层嵌套 `enchantable/armor → head_armor → iron_helmet`）、`enchantable/head_armor` 8、`noteblock_top_instruments` 7、`stone_tool_materials` 3、`fox_food` 2。

### 2.2 `ItemStack.is(TagKey)` 真实接线

- `ShadowClassLoader` 种子循环：`internalName == "net/minecraft/class_1802"` 且 `value != null` 时调用 `RealShadowRuntime.registerShadowItem(value, fieldName)`；后者查 `ShadowItemNames.itemForField(field)`，命中则写入 `IdentityHashMap`（`SHADOW_ITEM_NAMES`，`synchronizedMap`）。`fieldName`/`value` 覆盖 `shell`（Item）与 `spawn_egg`（蛋）分支；`WeatheringCopperItems` 壳字段映射为 null → 忽略。
  - 修复记录：首版写成 `"net.minecraft.class_1802".equals(internalName)`（点形式），而 `seedStaticFields` 的 `internalName` 是斜杠形式 `net/minecraft/class_1802`，导致 identity 表为空（`shadowItemId=null`）；改斜杠后 `shadowItemId=minecraft:oak_log`。
- `RealShadowRuntime.itemStackIsTag(stack, tag)`：
  - 先查 `STACK_TAGS` 动态集合（保留既有行为）；
  - `stackCount(stack) <= 0` → false（空堆叠 `getItem()`=AIR，AIR 不在任何 item tag）；
  - `stackItem(stack)` → identity 表 `shadowItemId(item)`；未登记（裸 Item/模组 Item/铜类/非 `Items` 对象）→ false；
  - `tagKeyRegistry/tagKeyLocation` → `registryIdText`；仅接受 `minecraft:item`；`NativeBridge.itemTagContains(itemId, tagId)` → C++ `mc_item_tag_contains`（220 表项，tag 二分 + 成员二分）。
- `NativeBridge.itemTagContains(String itemId, String tagId)`：宿主 `mc_jni_itemTagContains`（jvm_host）+ 独立 JVM 导出 `Java_com_mcchajian_rt_NativeBridge_itemTagContains`（item_tags_jni.cpp）；参数为完整物品 id 与完整 tag id/别名；非 minecraft/未知返回 0。
- `Item.asItem`：curated `expr:this` 对齐真实 `itemAsItem`（见 §1）；`Block.asItem` 不在本轮。

### 2.3 独立 JVM 测试基础设施

- 复用 round 99 的 `ShadowMemory` 7 个 native 导出与过滤 `ShadowSource`（`gen_nms/shadow/*` 交给 app loader；`net.minecraft.*` 由 ShadowClassLoader 定义）；`items.json`/mapping 仅生成期需要，运行期用生成产物。
- `ItemTagsSelfTest`：加载真实 `Items`（触发 1481 字段种子 + identity 登记）；直接装配 `ItemStack`（无参构造 + `setField_8038`(slot) + plain `field_8038` + `field_8031=1`）——独立 JVM 下 `ShadowDispatch` 未绑定，不能走 `ItemStack(Item)` 构造器的 `asItem`/组件调用；被测 `method_31573` 经 `RealShadowSemantics` 改写进入真实 runtime。
  - 修复记录：`setField_8038` 只写 ShadowMemory 槽，而 curated `isEmpty`/`getItem` 读 plain 字段（宿主构造器 `ShadowStacks.init` 同时写两者）；测试补写 plain `field_8038` 后通过。

## 3. 实测与证据

### 3.1 数据生成

```
python -B -X utf8 tools/codegen/gen-item-tags/gen_item_tags.py
→ wrote native/src/world/item_tags_data.cpp {'tags': 220, 'real_tags': 198, 'aliases': 22,
  'members_total': 2323, 'arrays': 171}
→ wrote ShadowItemNames.java {'fields': 1481, 'unmapped_items': 24, ...}
→ item tags: {'real': 198, 'aliases': 22, 'table': 220, 'raw_entries': 1172,
  'members_total': 2323, 'seeds_checked': 198}
python ... gen_item_tags.py --check → CHECK: OK
```
证据：`r140-evidence/itemtags-gen.log`。

### 3.2 C ABI 探针（`item_tags_probe.py`，ctypes 直调 DLL）

`41 checks` 全 PASS（`r140-evidence/itemtags-cprobe.log`）：
- 表计数 `mc_item_tag_count()==220`；
- 35 条 `mc_item_tag_contains`：logs/oak_logs/logs_that_burn/planks/arrows/stone_tool_materials/fox_food、`enchantable/armor`（3 层嵌套）/`enchantable/head_armor`/`enchantable/bow`、别名 `head_armor_enchantable`/`armor_enchantable`/`bow_enchantable`/`note_block_top_instruments`、`copper_helmet`（表内存在，栈侧未映射的对照）、未知 tag、未知物品、短名 `oak_log` 不匹配（表内为完整 id）；
- 4 条 `mc_item_tag_is_known`（logs、bow_enchantable、note_block_top_instruments、nope）。
- 调试记录：首版生成器 `kTagDefs` 用了无命名空间的 key（`logs`），而 ABI/`TagKey.location()` 是 `minecraft:logs`，导致 contains 全 0（count 220 正常）；改为 `minecraft:` 前缀后 41/41。

### 3.3 Java 全链路自测（`ItemTagsSelfTest`，33 checks）

`33 passed, 0 failed`（`r140-evidence/itemtags-selftest.log`）：
- 9 个种子映射（oak_log/oak_planks/arrow/bow/iron_helmet/zombie_head/cobblestone/sweet_berries/air：`fieldForItem` 非空且 Items 字段非空）；
- 成员/非成员：`oak_log` ∈ logs（嵌套 `#oak_logs`）/oak_logs/logs_that_burn，∉ planks/arrows/fox_food；`oak_planks` ∈ planks ∉ logs；`arrow` ∈ arrows；`cobblestone` ∈ stone_tool_materials；`sweet_berries` ∈ fox_food；
- 别名 + 深层嵌套：`bow` ∈ `enchantable/bow` 与 `bow_enchantable`；`iron_helmet` ∈ `enchantable/head_armor`、`head_armor_enchantable`、`enchantable/armor`（3 层）、`armor_enchantable`；`zombie_head` ∈ `noteblock_top_instruments`、`note_block_top_instruments`；
- 边界：`oak_log` + block 注册表 `logs` → false；未知 item tag → false；AIR 堆叠 + logs → false；未映射裸 `new class_1792()` 堆叠 → false；count=0 空堆叠 → false。

### 3.4 回归

- `BlockTagsSelfTest`：29/29（round 99 真实 block tag 保持）。
- `MixinSelfTest`：157/157（`selftest-r140a.log`）。
- screen heavy：`large 19 32 0 664`、19/19 root、95/95 initialized、targets 469、exit 0（`screen-r140a.log`；RSS 664 与 r139 671 同量级）。
- worldgen：85/85（no-bot）、93/93（full）。
- REL r140（`build/rel-r140/`）：CommandExecutionSelfTest 504、container 66、command 485、func-op 45、func-nonop 36、harvest 44、mob 14、dimension 14 全过；**crafting 首跑 exit=1（15 项中 8 项失败：`log_moved_to_grid` 等）**。
  - 诚实分析：host 日志显示第一次 shift-click 实际正确把 oak_log 放入 grid slot 1（`crafting change owner=2 index=1 ... oak_log`，与 r139 相同），但 **bot 侧读回整体滞后一次点击**（`after_place` 等于初始 Window Items 37=crafting_table/38=iron_pickaxe；`after_take` 才等于 r139 的 `after_place`），随后点击用了旧 `state` 造成错位；r140 的点击序列因此缺少结果槽 shift-click。**单独重跑**（同参数）`pass=True, failed=[]`，15/15 清洁（`rel-r140-crafting-retry.log` / `rel-r140-crafting-retry-result.json`）。crafting 探针启动 host 不带 `--shadow`（`--classes` 仅 rt+demo+deps），本轮 shadow/runtime 改动根本未加载；判定为批次内一次性时序瞬态（与已知 `cmd_list`/`command_tree` 瞬态同类），非 item tags 回归。后续可给 crafting 探针加读回重试或增大等待以消抖。
- 重型 `--all`：见 §5（13/13 首跑全清洁；真实 item tag 未造成任何模组回归；roguelike 世界内容保持）。
- 说明：heavy/screen/REL r140 在最后一次**仅注释/行号**的 shadow+Java 重建之前完成；重建后复跑 `ItemTagsSelfTest` 33/33、`BlockTagsSelfTest` 29/29、`MixinSelfTest` 157、C ABI 41/41 全过（无字节码语义差异；`r140-evidence/*-final.log`）。

## 4. 边界与差距清单（诚实）

1. **只覆盖 vanilla core datapack 的 `minecraft:item` 标签**：非 item 注册表（block/entity/fluid/enchantment 等）的 `TagKey` 传入 `itemStackIsTag` 直接 false；数据包/模组自定义 item tag 未加载（模组物品/自定义 tag → false，不伪造）。
2. **24 个铜类物品未映射**：`copper_bars`/`copper_chain`/`copper_lantern` 及 7 组变体（`Items` 中为 `WeatheringCopperItems` 或无字段）；这些物品的 `ItemStack.is(itemTag)` 返回 false。其余 1481 个物品已映射。
3. **`Block.asItem()` / `new ItemStack(Blocks.X)`**：真实树走 `blockAsItem`（`BLOCK_ITEM` 映射，无则 `Items.AIR`）；vanilla `Blocks` 种子对象不是 `BlockItem`，`BLOCK_ITEM` 为空 → `Blocks.OAK_LOG.asItem()` 目前返回 AIR（应为 `Items.OAK_LOG`）。本轮未补 vanilla block→item 映射；依赖 `Blocks.X` 构造的 `ItemStack` 的 item tag 判定因此仍为 false。下一轮优先。
4. **`EnchantmentHelper.hasTag(ItemStack, TagKey<Enchantment>)`**（method_60138）：字节码确认是**附魔**标签语义（`stack.get(DataComponents.ENCHANTMENTS)` 中任一 `Holder<Enchantment>` 的 `is(TagKey)`），不是 item tag；仍为 `nullptr`/未实现，本轮不误接。
5. **`ItemStack.getTags()`** 仍只返回 `STACK_TAGS` 动态集合（不反映 vanilla tag；真实 MC 的 `getTags()` 返回 item 的 tag 流，此处边界保留）。
6. **模组物品**：`Items` 之外构造的 `Item` 对象不在 identity 表；`itemStackIsTag` 未回退 `itemId(item)`（CONTENT）；模组 item tag（数据包/Fabric 约定 tag）未建模 → false。后续可扩展数据包 tag 合并 + 模组物品名称回退。
7. **性能未测**：`itemStackIsTag` 无缓存（identity map 查表 + TagKey 文本化 + JNI + 二分）；热路径可缓存但功能优先。
8. **宿主 JNI 路径**：独立自测使用 bridge DLL 导出的 `Java_...itemTagContains`（与宿主 `mc_jni_itemTagContains` 同逻辑、不同 TU）；宿主 `RegisterNatives` 版本未单独断言（heavy/REL 通过，但未构造直接调用 `ItemStack.is(TagKey)` 的 host 断言）；`ShadowItemTags`/`shadowItemStackInTag` 在真实树被 `RealShadowSemantics` 改写绕过，仅作非真实树回退（注释已修正）。
9. **旧边界不变**：结构放置引擎、voxel 形状、BE 存储、数据包 tag 加载、round 95 停用实验代码清理等仍待后续轮次。

## 5. 重型 `--all`（round 100 最终）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r140-final.log 2>&1
```
批跑（`22:06:41–22:35:35`，exit 0；归档 `r140-evidence/join-r140-final.log` + `r140-heavy-roguelike-result.json`）：
- **13/13 JOIN_OK、root init 全过、`failed_checks=[]`；首跑全清洁、零重试**。
- `roguelikedungeons`：**`MOD WORLD CONTENT VERIFIED (saved-world region diff)`**、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`、108.4s；`diff_total=25,008`、`changed_chunks=12`、`y -60..116`、36/36 断言；与 round 98/99（25,001/25,004）同构（stone 22,237 等，波动为既有生成随机性量级）。
- 其余 12 根：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、big-globe、fish-of-thieves；全部 `failed=[]`。
- 结语：`ItemStack.is(TagKey)` 从“整表 nullptr / 恒 false”换成真实 198 core item tag（+22 别名）后，19 个 screen 模组、13 根重型与 REL 全部回归通过；roguelike 真实世界内容验证保持；新语义边界（非 item 注册表/数据包与模组 tag/未映射物品/24 铜类/`Block.asItem` 映射/附魔标签）与性能边界已记录在 §4。

## 6. 提交

- 本轮变更提交到 `protocol-393-play-verifier`（父提交 `c2ddebf` B4-80），并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`；审计、生成器、`ShadowItemNames`、`item_tags_data.cpp`、自测与回退入口随该提交入库。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 补 vanilla block→item 映射，使 `Block.asItem()`/`new ItemStack(Blocks.X)` 返回真实 `Items.X`（当前 `blockAsItem` 对 vanilla `Blocks` 回落 AIR），并让该来源的 `ItemStack.is(TagKey)` 正确；② 把 `ItemTagsSelfTest`/`BlockTagsSelfTest`/`block_tags_probe`/`item_tags_probe` 纳入 REL runner，并给 crafting 探针加读回重试消抖；③ `EnchantmentHelper.hasTag`（附魔标签）与 `ItemStack.getTags()` 真实化；④ 数据包/模组 item tag 合并与模组物品名称回退；⑤ 继续 objective 第 1 项残余边界与 round 95 停用代码清理。
