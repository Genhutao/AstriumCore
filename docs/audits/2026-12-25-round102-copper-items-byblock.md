# 第 140 轮（round 102）：24 个铜类物品真实化（WeatheringCopperItems holder/record 组件 + identity + item tag）+ 真实 `Item.byBlock(Block)`

- 日期：2026-12-25（00:05–01:05 +08:00）
- 目标：接续 round 100/101 边界清单前两项——
  1. **24 个铜类物品**（copper/exposed/weathered/oxidized × bars/chain/lantern × 打蜡 4 变体）：round 100 起是 item tags 的未映射项（`ShadowItemNames` 无字段）；round 101 起是 `blockAsItem` 的回落项（C++ `block_items` 表已有 24 条 `minecraft:copper_*`，但 `shadowItemById` 找不到 Item 对象 → 24 个铜方块 `asItem()` 返回 AIR）。
  2. **`Item.byBlock(Block)`**（`class_1792#method_7867` 静态 API）：真实树此前未改写（生成体为 `cannotDispatch`/占位）；`Block.asItem()` 已真实化，但直接调用 `Item.byBlock(block)` 的模组路径未打通。
  本轮把两者推进到真实语义并实测：24 铜物品具备真实 Item 对象/identity/item tag/`blockAsItem`/`new ItemStack`，`Items.COPPER_BARS` 等 holder 由空壳替换为真实 `WeatheringCopperItems`（8 组件 + curated 访问器），`Item.byBlock` 与 `Block.asItem()` 同语义（无 BlockItem → AIR）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件，不暂存）。
- 轮次：goal round 102/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 101 基线（`7b79220`） | **round 102（本轮，B4-83）** |
| --- | --- | --- |
| 24 铜类物品 identity/item tag | `ShadowItemNames` 无 24 项；item tag 恒 false | 24 个铜物品由 `CopperItemsProbe`（Paper/Mojang 1.21.11 NMS）导出 → `copper_items.tsv` → `ShadowCopperItems`；`seedCopperItems` 构造 24 个 Item 壳并登记 identity；`ItemStack.is(minecraft:bars/chains/lanterns)` 真实（`copper_bars∈bars`、`copper_chain∈chains`、`copper_lantern∈lanterns`、`copper_bars∉chains`） |
| 24 铜方块 `Block.asItem()` / `new ItemStack(Blocks.COPPER_*)` | C++ 表有映射，但运行期回落 `Items.AIR` | **24/24 返回真实铜物品**（identity 一致；`COPPER_BARS→copper_bars` … `WAXED_OXIDIZED_COPPER_LANTERN→waxed_oxidized_copper_lantern`）；`new ItemStack(Blocks.COPPER_BARS)` 等 getItem == `asItem()` |
| `Items.COPPER_BARS/CHAIN/LANTERN` holder | 无参空壳 `class_11708`（8 组件 null；访问器 `cannotDispatch`） | 真实 `WeatheringCopperItems`：按 NMS 探针 record 顺序（unaffected/exposed/weathered/oxidized/waxed/waxedExposed/waxedWeathered/waxedOxidized）构造；`comp_4568..4575` plain 字段+槽写入；8 个访问器经 curated 规则改为 `return this.comp_4568..4575`（原为 `ref_0` 分发桩） |
| `Item.byBlock(Block)`（静态） | 未改写（走生成分发桩） | `RealShadowSemantics.rewriteItem` 把 `class_1792#method_7867` → `RealShadowRuntime.itemByBlock`：有 BlockItem → 该物品；无 BlockItem/未知 → `Items.AIR`；`Item.byBlock(null)` → AIR（与 `BY_BLOCK.getOrDefault` 一致）；铜方块与 `asItem()` 同 identity |
| 数据来源 | — | `CopperItemsProbe`（NMS `WeatheringCopperItems` 记录组件反射 + `RecordComponent.getAccessor()` → `BuiltInRegistries.ITEM` key）；`copper_items.tsv` 入库；与 `items.json`/`block_items.tsv`/`static-seeds.tsv` 交叉校验（3 holder 字段 = `field_61897/98/61900` 均为 `class_11708` 壳；24 物品均与同名方块映射一致） |
| 自测 | `BlockItemsSelfTest` 50/50、`block_items_probe` 50/50 | **`BlockItemsSelfTest` 116/116 PASS**（+66：3 holder 播种、24 组件 field+accessor identity、1 accessor/字段 identity、24 铜方块 `asItem` 非 AIR、3 个 `new ItemStack`、6 个铜 item tag、5 个 `Item.byBlock`）；**`block_items_probe` 58/58**（+8 铜映射） |
| 回归 | screen 19/19、95/95、469；selftest 157；worldgen 85/93；REL 9/9；heavy 11/13+2 重试 | **screen 19/19、95/95、469（RSS 681）；MixinSelfTest 157；worldgen 85/85 & 93/93；REL r142 9/9 首跑清洁（selftest 504、crafting 15、container 66、command 485、func-op 45、func-nonop 36、harvest 44、mob 14、dimension 14）；heavy `--all` 13/13 首跑全清洁（roguelike `MOD WORLD CONTENT VERIFIED` diff 25,004、36/36；无重试）；`run_rel.sh` 完整 A+B 16/16 PASS（0 FAIL/0 SKIP）** |

**诚实结论**：24 个铜类物品不再是“无 identity / asItem 回落 AIR”的盲区——block→item 表、identity 表、`Block.asItem()`、`Item.byBlock`、`new ItemStack(Blocks.COPPER_*)`、item tag（bars/chains/lanterns）均实测真实；`Items.COPPER_BARS` 等 holder 由空壳升级为真实 `WeatheringCopperItems`（8 组件 + 访问器）。边界见 §4：铜物品是基类 Item 壳（非 BlockItem 子类）；`WeatheringCopperItems` 仅访问器/构造被实现，`forEach/waxedMapping/create/equals/hashCode/toString` 仍为桩；host 侧无直接 `Items.COPPER_BARS.unaffected()`/`Blocks.X.asItem()` 断言（由独立真实树自测 + screen/heavy 覆盖）。

## 1. 数据：24 铜类物品（NMS 探针，权威）

### 1.1 结构发现

- 1.21.11 中 `Items.COPPER_BARS/COPPER_CHAIN/COPPER_LANTERN` 的字段类型是 `WeatheringCopperItems`（`dnl`/`class_11708`，**record**，8 个 `Item` 组件），不是 `Item`；24 个铜物品（3 holder × 8 状态）没有 `Items` 字段。影子树 `Items` 种子对这三个字段只执行 `new class_11708()` 无参壳（组件全 null；访问器 `comp_4568()` 走 `ShadowDispatch.ref_0` 分发桩 → 不可用）。
- 官方映射（`fabric-1.21.11-official-intermediary-named.tiny`）：字段 `comp_4568..comp_4575`；named 访问器 `unaffected, exposed, weathered, oxidized, waxed, waxedExposed, waxedWeathered, waxedOxidized`；构造器 8 参顺序 = record 组件声明顺序。
- `static-seeds.tsv`：`class_1802 field_61897/61898/61900` = `shell net.minecraft.class_11708`（与 `Items` 字段映射 `COPPER_BARS/CHAIN/LANTERN` 一致）。

### 1.2 探针与生成

- `tools/codegen/lootgen/probe/CopperItemsProbe.java`（新增）：`Bootstrap.bootStrap()` 后反射 `Items` 中类型为 `WeatheringCopperItems` 的字段，遍历 `WeatheringCopperItems.class.getRecordComponents()`（声明序）调用 accessor 取 `Item` → `BuiltInRegistries.ITEM.getKey`；输出 `holder \t index \t componentName \t itemRegistryPath`。
- 实测（`r142-evidence/copper_items_probe.tsv`）：`holders=3 items=24`；顺序（3 个 holder 一致）：
  `0 unaffected`、`1 exposed`、`2 weathered`、`3 oxidized`、`4 waxed`、`5 waxedExposed`、`6 waxedWeathered`、`7 waxedOxidized`；
  例：`COPPER_BARS[0]→copper_bars`、`COPPER_BARS[7]→waxed_oxidized_copper_bars`；`COPPER_CHAIN`/`COPPER_LANTERN` 同构。
- `tools/codegen/lootgen/export_block_items.py`（扩展）：一次运行两个探针；导出 `block_items.tsv`（1166）与 `copper_items.tsv`（24）两个入库 TSV；`--check` 同时比对（**OK (block_items=OK copper_items=OK)**）。
- `tools/codegen/gen-block-items/copper_items.tsv`（新增入库，24 行 + 头）。
- `tools/codegen/gen-block-items/gen_copper_items.py`（新增）：校验 `copper_items.tsv`（3 holder × 8 组件、顺序=unaffected…waxedOxidized、24 唯一、均在 `items.json`、每个物品在 `block_items.tsv` 中对应同名方块）、`static-seeds.tsv`（`class_1802` 的 `class_11708` 壳字段集合 == `{field_61897, field_61898, field_61900}`）；生成 `java/rt/src/com/mcchajian/rt/mixin/ShadowCopperItems.java`（`HOLDER_NAMES/HOLDER_FIELDS/HOLDER_ITEMS/ALL_ITEM_IDS/itemsForField/isCopperItemId`）；`--check OK`。

## 2. 运行时接线

### 2.1 铜类物品/holder（`RealShadowRuntime.seedCopperItems`）

- `ShadowClassLoader.seedStaticFields`：`class_1802`（Items）种子循环结束后调用 `RealShadowRuntime.seedCopperItems(defined)`。
- `seedCopperItems`：
  1. 取 `class_1792`（Item，无参壳构造）与 `class_11708`（holder，8 参构造：`(Item×8)`）；
  2. 对 3 个 holder × 8 组件：创建 24 个 `class_1792` 壳；写入 `SHADOW_ITEM_NAMES`（对象→`minecraft:<name>`）与 `SHADOW_ITEMS_BY_ID`（id→对象）；
  3. 以 8 个 Item 按 record 顺序构造 `class_11708` holder（生成构造器写 plain `comp_4568..4575`），再 best-effort 调 `setComp_4568..4575` 写 native 槽（standalone 无槽时忽略；curated 访问器读 plain 字段）；
  4. 覆盖 `Items` 字段 `field_61897/98/61900`：plain 静态字段 + `setField_*` 槽（与 `ShadowClassLoader` 种子双写一致）。
- 效果：`Items.COPPER_BARS` 等从空壳变为真实 holder；`Items.COPPER_BARS.unaffected()` 等 8 访问器由 curated 规则返回对应 Item；`blockAsItem` 对 24 个铜方块经 C++ 表得到 `minecraft:copper_*` id 后在 identity 表命中真实 Item（不再 AIR）；`ItemStack.is(TagKey)` 经 identity→id 查 `item_tags_data`（`bars`/`chains`/`lanterns` 已含 24 铜物品）真实判定。

### 2.2 curated 访问器

`tools/codegen/gen-nms/dispatch/curated-methods.txt` 追加 8 条（named 键，表达式用生成字段）：
```
net/minecraft/world/item/WeatheringCopperItems#unaffected:()Lnet/minecraft/world/item/Item;	java_native	expr:this.comp_4568
... exposed/weathered/oxidized/waxed/waxedExposed/waxedWeathered/waxedOxidized → comp_4569..4575
```
shadow 重建（`run_fabric_shadow.sh`，`FINGERPRINT: MATCH`，38090 表项）后 `build/fabric-r12z/source-intermediary/net/minecraft/class_11708.java` 的 `comp_4568()` 由 `ref_0` 分发桩变为 `return this.comp_4568;`（其余 7 个同理）；`cpp` 复制到 `tools/codegen/gen-nms/out/cpp/` 后 native 重建（表指纹未变）。

### 2.3 `Item.byBlock(Block)`

- `RealShadowSemantics.rewriteItem` 追加：`toHelper(cn, "method_7867", "(Lnet/minecraft/class_2248;)Lnet/minecraft/class_1792;", "itemByBlock", ITEM)`（`class_1792` 静态方法）。
- `RealShadowRuntime.itemByBlock(block)`：`block == null → airItem()`；否则 `blockAsItem(block)`，null → `airItem()`。与 `Block.asItem()` 同语义（`BY_BLOCK.getOrDefault(block, Items.AIR)`）；真实树加载期改写，无需 curated/新 shadow；旧树/生成兜底不变。
- 测试确认 `new ItemStack`、`Item.byBlock`、`Block.asItem()` 三者对铜方块返回同一 identity。

## 3. 实测与证据（`r142-evidence/`）

| 测试 | 结果 |
| --- | --- |
| `CopperItemsProbe` | holders=3 items=24；顺序/名称见 §1.2 |
| `gen_block_items.py --check` / `gen_copper_items.py --check` / `export_block_items.py --check` | **OK / OK / OK（block_items=OK copper_items=OK）** |
| `block_items_probe.py`（C ABI） | **58/58 PASS**（原 50 + 8 铜：copper_bars、exposed_copper_bars、weathered_copper_chain、oxidized_copper_lantern、waxed_copper_bars、waxed_exposed_copper_chain、waxed_weathered_copper_lantern、waxed_oxidized_copper_bars） |
| `BlockItemsSelfTest`（真实影子树 + 真实 `Items` 种子 + bridge JNI） | **116/116 PASS**：原 50 + 铜 61 + `Item.byBlock` 5 = 116；含 3 holder 播种（`class_11708`）、24 组件 `comp_4568..4575` plain 字段与 `comp_4568()` 访问器同一 identity、`COPPER_BARS.unaffected()`==`comp_4568`、24 铜方块 `asItem()` 非 AIR 且 id 正确、3 个铜 `new ItemStack`、6 个铜 item tag（bars true/chains false/chains true/lanterns true/exposed bars true/waxed oxidized lantern true）、5 个 `Item.byBlock`（OAK_LOG→OAK_LOG、WALL_TORCH→AIR、REDSTONE_WIRE→REDSTONE、COPPER_BARS==asItem、null→AIR） |
| `ItemTagsSelfTest` | 33/33 PASS |
| `BlockTagsSelfTest` | 29/29 PASS |
| `item_tags_probe.py` / `block_tags_probe.py` | 41/41 / 44/44 PASS |
| `MixinSelfTest` | 157/157 PASS |
| screen heavy（large） | **19/19 root、95/95 initialized、targets 469、failed=0**（RSS 681） |
| worldgen | **85/85**（no-bot）、**93/93**（full） |
| REL r142 | **9/9 首跑清洁**：selftest 504、crafting 15、container 66、command 485、func-op 45、func-nonop 36、harvest 44、mob 14、dimension 14（crafting 首跑即过——round 101 的首阶段轮询消抖生效） |
| 统一 runner `tools/server-bench/run_rel.sh`（本轮新增 tracked） | `--extras-only`：**7/7 PASS**（3 C 探针 + ItemTags/BlockTags/BlockItems/MixinSelfTest，5s）；完整 REL 9 + extras 见 §5 |
| heavy `--all` | 见 §5 |

## 4. 边界与差距清单（诚实）

1. **铜物品是基类 `class_1792` Item 壳，不是 `BlockItem`（`class_1747`）**：真实 24 铜物品是 `BlockItem`；影子树中构造为基类 Item 壳（无关联 Block、`instanceof BlockItem` false、`BlockItem.getBlock()` 不可用、`Item.byBlock`/`Block.asItem` 的 identity 反向映射无 `ITEM_BLOCK` 项）。需要 `BlockItem` 语义的模组（如把铜物品当方块物品检查）仍会看到差异。`ITEM_BLOCK` 目前仅由 `BlockItem` 构造/`blockItemInit` 写入。
2. **`WeatheringCopperItems` 其余方法**：`forEach(Consumer)`（`method_73103`）、`waxedMapping()`（`method_73101`）、`create(...)`（`method_73102`）、`equals/hashCode/toString` 仍为生成分发桩；仅 8 个 record 访问器 + 构造 + `Items` holder 字段真实。调用这些方法的模组仍会失败（round 100 前同样失败，不是回归）。
3. **host 侧无直接断言**：`Blocks.X.asItem()` / `Items.COPPER_BARS.unaffected()` 的真实 `Blocks`/`Items` 种子路径在 host（screen/heavy）中加载，但本轮没有 host 内直接断言（独立真实树自测 + `blocks.json` 字母序 blockIndex 壳覆盖语义；screen 19/19 与 heavy 覆盖初始化/进服/世界使用路径）。
4. **`Item.byBlock` 仅真实树改写**：`RealShadowSemantics.rewriteItem` 把 `class_1792#method_7867` 改写为 `itemByBlock`；非真实树/生成兜底仍为占位（`Block.asItem` 同理，既有边界不变）。
5. **`Item.byBlock(null)`**：本实现返回 `Items.AIR`；真实 `BY_BLOCK.getOrDefault(null, AIR)` 对 `IdentityHashMap`?（真实实现为 `IdentityHashMap`/`Map`）——`getOrDefault(null,AIR)` 返回 AIR（若 map 允许 null key）；如果真实实现先 `Objects.requireNonNull` 则可能 NPE；这是边缘调用（正常调用不传 null），选择宽容返回 AIR，已注明。
6. **铜物品的 `ShadowItemNames` 字段映射**：24 项仍无 `Items` 字段（真实如此）；identity 表由 `seedCopperItems` 直接登记，`shadowItemId` 可取；`ShadowItemNames.fieldForItem` 对它们返回 null（`shadowItemById` 先查 identity 表，命中；无影响）；`ShadowCopperItems` 是独立生成表。
7. **性能**：`seedCopperItems` 启动期一次性（24 壳 + 3 holder + 反射），可忽略；`blockAsItem`/`itemByBlock` 仍每次反射+JNI（round 101 边界不变，未缓存）。
8. **旧边界不变**：结构放置引擎、voxel 形状、BE 存储、数据包 tag、附魔标签 `EnchantmentHelper.hasTag`、`ItemStack.getTags()`、round 95 停用实验代码清理、其余 1.x 占位命令/红石/容器/维度项等。

## 5. 重型 `--all` 与统一 runner（round 102 最终）

### 5.0 重型 `--all`：13/13 首跑全清洁（无重试）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r142-final.log 2>&1
```
批跑 `00:28:11–00:56:14`（exit 0；归档 `r142-evidence/join-r142-final.log`）：
- **13/13 `failed=[]`**（全部首跑通过，无 `--slug` 重试）：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe、fish-of-thieves。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,004`、changed_chunks=12、36/36 断言**（与 round 98–101 的 25,001/25,004/25,008/25,013 同构）。
- 上轮两例瞬态本轮均未复现（magic-vibe `client.command_tree_received` 首跑通过；fish-of-thieves 重启阶段 `restart joined` 首跑通过）→ 支持“环境/时序瞬态”判断，无 round-102 回归证据。
- 说明：批跑期间（00:30–00:39）曾有一次 extras/REL 脚本并发执行（`run_rel.sh` 初版校验），heavy 仍 13/13 全清洁。

### 5.1 统一回归 runner：`tools/server-bench/run_rel.sh`（新增入库）

round 99–101 审计连续把“把标签/方块映射自测纳入 REL runner”列为下一轮优先项；本轮固化：

- 位置/用法：
  ```
  bash tools/server-bench/run_rel.sh                  # A（探针+自测）+ B（REL 9 项）
  bash tools/server-bench/run_rel.sh --rel-only       # 仅 REL 9 项
  bash tools/server-bench/run_rel.sh --extras-only    # 仅 A
  bash tools/server-bench/run_rel.sh --out build/rel-r142 --log build/tmp/lead17/rel-r142
  ```
- A 段（7 项）：`cprobe-item-tags`（41）、`cprobe-block-tags`（44）、`cprobe-block-items`（58）；`selftest-item-tags`（33）、`selftest-block-tags`（29）、`selftest-block-items`（116）；`selftest-mixin`（157）。
- B 段（9 项）：`rel-command-selftest`（504）、`rel-crafting`（15）、`rel-container`（66）、`rel-command`（485）、`rel-func-op`（45）、`rel-func-nonop`（36）、`rel-harvest`（44）、`rel-mob`（14）、`rel-dimension`（14）。
- 环境变量覆盖：`MCCHAJIAN_HOST/BRIDGE_DLL/SHADOW_DIR/FIXTURE_WORLD/MCDATA/MIXIN_SHADOW_DIR/LIBS/JAVA`；缺失依赖打印 `SKIP` 并在汇总列出（不静默通过）；有 FAIL 退出码 1。
- 修复记录：初版 `abs_path` 把 MSYS `/j/...` 传给 Java `System.load`（`UnsatisfiedLinkError: J:\j\...`）；改用 `cygpath -m` 得 `J:/...` 后 7/7。
- 验证：`--extras-only` → **7/7 PASS**（5s）；完整 `run_rel.sh --out build/rel-r142b --log build/tmp/lead17/rel-r142b`（`00:56:29–01:04:51`，exit 0）→ **16/16 PASS（0 FAIL / 0 SKIP）**（A 7 + B 9；日志 `r142-evidence/runrel-full-r142.log`、`rel-r142b/`）。

## 6. 提交

- 本轮提交到 `protocol-393-play-verifier`（父提交 `7b79220` B4-82）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`CopperItemsProbe.java`、`copper_items.tsv`、`gen_copper_items.py`、`ShadowCopperItems.java`、`export_block_items.py`（双探针）、`curated-methods.txt`（8 访问器）、`RealShadowRuntime`（seedCopperItems/itemByBlock）、`RealShadowSemantics`（method_7867）、`ShadowClassLoader`（seed 调用）、`BlockItemsSelfTest`（116）、`block_items_probe.py`（58）、`run_rel.sh`（统一 runner）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 游戏玩法缺口继续（结构/维度/红石/容器等 objective 第 1 项，按剩余差距清单推进）；② 铜物品升级为 `BlockItem` 壳（`blockItemInit` 关联 24 铜方块 + `ITEM_BLOCK` 反向）；`WeatheringCopperItems.forEach/waxedMapping` 等真实化；③ host 内直接断言（`Blocks.X.asItem()`、`Items.COPPER_BARS.unaffected()`、`Item.byBlock`）并纳入 REL/探针；④ heavy restart join 消抖（fish 瞬态）与 runner 的 `--with-screen/--with-worldgen/--with-heavy` 扩展；⑤ round 95 停用代码清理。
