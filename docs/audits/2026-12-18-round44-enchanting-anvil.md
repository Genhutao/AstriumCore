# 第 44 轮（B1b）审计：附魔台 + 铁砧真实菜单/规则

日期：2026-12-18
基线：`a344aa4`（B1a 木桶/潜影盒）。B1b 把用户点名的 **附魔台** 与 **铁砧** 从 `container_other`
（只消费右键）提升为真实菜单与真实规则：
- 附魔台：MenuType 13（`enchantment`）、2 容器槽 + 10 数据槽；真实报价（`EnchantmentHelper.getEnchantmentCost`
  + `selectEnchantment`：权重/成本区间/可用物品/互斥/可附魔值/书架加成）；按钮 0x10 真实施魔（等级与成本校验、
  附魔写入物品组件/书→附魔书、扣 `slot+1` 级、消耗 `slot+1` 青金石、刷新种子与报价）。
- 铁砧：MenuType 8（`anvil`）、3 容器槽（左/右输入 + 派生结果）+ 成本数据槽；重命名包 0x2F、材料修理、
  同物品耐久合并、附魔合并/冲突、附魔书半价、经验成本与取走扣级、修理材料计数。

## 1. 附魔台

### 数据（真实注册表导出）
- `tools/server-bench/gen_enchanting_data.py` → `java/rt/src/com/mcchajian/rt/inventory/EnchantingData.java`：
  43 条附魔按**线缆注册表顺序**（= `enchantments_full.json` 的 `id` 0..42 = Registry Data `minecraft:enchantment` 顺序）：
  `MAX_LEVEL/WEIGHT/MIN_BASE/MIN_PER/MAX_BASE/MAX_PER/ANVIL_COST/PRIMARY/SUPPORTED/CONFLICTS`；
  `IN_TABLE_ORDER` = `#minecraft:in_enchanting_table` 标签顺序（36 条）；`ENCHANTABLE_NAMES/VALUES` = 77 个带
  `enchantable` 组件的物品可附魔值。

### 规则（`java/rt/.../inventory/EnchantingRules.java`）
- `offers(itemId, payload, power, seed)`：
  - 物品可附魔值 = 真实 `enchantable` 组件（`ItemComponentDefaults.value(index, 31)` / 生成表）；
  - `getEnchantmentCost` 逐字公式（power=min(15,书架数)；slot 0/1/2 三档）；`cost < slot+1 → 0`；
  - `selectEnchantment`：`level += 1 + nextInt(ench/4+1) + nextInt(ench/4+1)`；`f=(nextFloat+nextFloat-1)*0.15`；
    `clamp(round(level+level*f),1,∞)`；可用列表 = `in_enchanting_table` 顺序 ×（主物品集合或书）× 从 maxLevel 向下
    取满足 `minCost≤level≤maxCost` 的最高等级；加权随机 + 兼容性过滤（`CONFLICTS` 双向）+ 循环
    `while nextInt(50) <= level`（level/=2）；
  - 返回 `[cost0,clue0,level0,...]`；clue = 附魔线缆 id。
- `apply(entityId, slot, itemId, payload, seed, cost)`：
  - 校验：非创造需 `level ≥ slot+1 && level ≥ cost`；按 `seed+slot` 复算列表；写入附魔组件
    （`ItemMeta.addEnchant(ignoreLevelRestriction=true)`）；`book → enchanted_book`（同组件）；
    扣 `slot+1` 级（vanilla `onEnchantmentPerformed`：<0 钳 0 并清空进度/总经验；`McPlayer.setLevel` 自带 0x65）；
  - 返回 5 字节头（BE32 结果物品 id + u8 是否消耗青金石）+ 新 payload；`null` = 拒绝。

### native（`container_slots.*` / `acceptor.cpp`）
- 规划器：`MenuKind::enchanting`（top_count=2）；槽 0 任意物品且单件（limit 1）、槽 1 仅青金石；
  quick_move：青金石→槽 1、其余→槽 0、容器槽→玩家；快捷/交换/拾取规则复用通用事务。
- 窗口：`kOpenWindowEnchanting=9`；`EnchantingWindow{item, lapis, seed, costs[3], clue[3], clue_level[3]}` 存
  `PlayRuntime`；`enchanting_view` 用 `forced_menu=enchanting` 编码；`sync_enchanting`：
  - 书架数：`BOOKSHELF_OFFSETS`（|x|==2 或 |z|==2，y=0..1）× `bookshelf`/`*_bookshelf` × 中间格空气（上限 15）；
  - 每次点击后调 `InventoryBridge.enchantingOffers` 重算并下发 0x12 + ContainerSetData 0..9
    （0..2 costs、3 seed、4..6 clue、7..9 levelClue）；
  - 按钮 0x10：`kPlayServerboundContainerButtonClick` 路由到 `sync_enchanting(button)`；校验青金石数量（创造免），
    调 `InventoryBridge.enchantingApply` 写回物品/消耗青金石/换种子/重算报价；按钮/丢弃/交换/快移正常。
- 事务：`container_transaction` 对 `MenuKind::enchanting` 放开 `smithing_payloads` 组件往返（同锻造台）：
  Java 锁内对玩家槽做无损 `encodeDiskStack`，top/cursor 沿用 view 的 payload；`reserve_menu_drops` 处理溢出/光标掉落。
- 关窗/失效：`settle_menu_items` 退还槽 0 物品与槽 1 青金石（满则掉落）。

## 2. 铁砧

### 数据（真实注册表/标签导出）
- `tools/server-bench/gen_anvil_data.py` → `AnvilData.java`：69 个可修理物品 →
  工具（`<material>_tool_materials` → 剑/镐/斧/锹/锄/矛，36 项）、盔甲（`repairs_*_armor` / turtle_helmet /
  wolf_armor）、特殊（elytra→phantom_membrane、mace→breeze_rod、shield→木板标签），由客户端 1.21.11 物品标签展开。

### 规则（`AnvilRules.java`）
- `evaluate(leftId, leftPayload, rightId, rightPayload, rightCount, rename, hasName, creative)`：
  - 左槽单件；`canStoreEnchantments` 全部物品（空 `enchantments` 组件）；
  - **材料修理**：`repairSet(left)` 命中 → 每件材料修 `min(damage, maxDamage/4)`，`repairItemCountCost = used`，
    work += used；返回 `consumeRight = used`；
  - **同物品/附魔书**：同物品且有耐久 → 合并耐久（`leftRemain + rightRemain + maxDamage*12/100`，改善则 work+=2）；
    附魔合并：逐条 right 附魔，`existing == lvl → lvl+1` 否则 `max`，上限 maxLevel；`supported` 用
    `EnchantingData.SUPPORTED`（创造/附魔书免）；互斥 `CONFLICTS` 命中 → 不兼容（work+=1），全不兼容 → 无结果；
    `anvilCost × newLevel`（附魔书/书半价 `max(1, cost/2)`）；左槽多件 → work=40（本实现左槽限 1）；
  - **重命名**：`hasName && !blank` → 与当前显示名不同则 work+=1 并设自定义名；空白/未发文本 → 有自定义名则 work+=1 并去掉；
  - 成本 = work（`repair_cost` 既往惩罚未持久化，l=0）；`onlyRename` 且 ≥40 → 39；`≥40` 且非创造 → 无结果；
  - 返回 13 字节头（BE32 结果物品 id、BE32 cost、BE32 consumeRight、u8 flags[bit0=onlyRename]）+ 结果 payload。
- `canTake(entityId, cost)`：创造或 `level ≥ cost`；`take(entityId, cost)`：扣级（创造免；<0 钳 0 清进度/总经验）。

### native
- 规划器：`MenuKind::anvil`（top_count=3）；槽 0/1 可放（左槽 limit 1）、槽 2 结果不可放；`take_anvil_result`：
  仅整件送达后扣左 1、右 1；quick_move 左/右→玩家、玩家→空输入槽；结果槽快移/拾取/交换走专用路径；
- 窗口：`kOpenWindowAnvil=10`、MenuType 8 / `container.repair`、39 槽、`AnvilWindow{left,right,result(派生),rename,has_name,cost,consume_right,only_rename}`；
  `anvil_view` 调 Java 求值并编码（结果槽带组件 patch）；`sync_anvil`：
  - 点击前重算；结果槽点击（slot 2）先 `anvilCanTake` 校验等级；
  - 提交后若结果被取走（change top(2) 非空→空）：`anvilTake` 扣级；按 `consumeRight` 修正右槽剩余数量
    （材料修理可一次耗多件，其余消耗 1；仅重命名不耗右槽）；`clear`/关闭退还左/右；
  - 重命名包 0x2F（`read_string ≤150 bytes`、>50 字符拒绝）→ 设 `rename/has_name` 并重下发（非铁砧窗口忽略并计数）；
  - 成本数据槽 0（初始 0；无结果 -1；有结果 = cost）。
- 事务：与附魔台相同放开组件往返（`smithing_payloads` 白名单含 `anvil`）；`reserve_menu_drops` 处理溢出。

### 附带修复：`/enchant` 后物品不可进容器事务
- 探针排查发现：`/enchant` 通过公开 Bukkit 别名路径 `getItemInMainHand/setItemInMainHand` 写回，`PlayerInventoryImpl`
  把该槽标记为 `unverified`（容器事务无法证明独占）→ 之后铁砧/附魔台点击该物品被描述为 `UNRELIABLE_SLOT`，
  事务 no-op。修复：`EnchantCommand` 写回 `item.clone()` 并通过新 `PlayerInventoryImpl.setVerifiedItem(localSlot, stack)`
  标记可信（独占克隆、无别名风险；仍触发 `stackCommitted` 同步）；探针复测铁砧✓。其它命令（`/item` 等）同类
  别名写回仍是既有边界（未逐个改）。

## 3. 实测

- **附魔台** `tools/server-bench/enchanting_probe.py`：**16/16 PASS**
  - `open_window_type13`（type=13、`container.enchant`、38 槽）
  - `move_lapis_and_sword`、`offers_generated`（真实 cost/clue/level；例 `{0:(2,33,1),1:(5,17,1),2:(3,33,1)}`）
  - `button_applies_enchantment`（slot0 `added` 1→>0）、`xp_deducted_slot_plus_one`（40→39）、`offers_reseeded`
  - `reopen_persists_enchantment`（重开槽 29 仍带组件）、`reinsert_enchanted_sword_regenerates_offers`
  - `second_apply_deducts_level`（39→38）、`book_offers_generated`、`book_transmutes_to_enchanted_book`（item 1244）
  - `bookshelves_power_offer2_ge_30`（16 书架 → power 15 → slot2 cost 30）
  - `host.log_enchanting_applied_3_ops`（3 次施魔日志、首次 `lapis=5`）
- **铁砧** `tools/server-bench/anvil_probe.py`：**10/10 PASS**
  - `open_window_type8`（type=8、`container.repair`、39 槽）
  - `place_left_no_result`（结果空、cost -1）
  - `rename_offers_result`（slot2 组件 added>0、cost 1）
  - `take_result_xp_minus_1`（40→39、左/结果清空、cost -1）
  - `close_returns_renamed_sword`（重开槽 30 仍带组件）
  - `enchant_combine_offers_cost3`（两把锋利 II → 结果 + cost 3；重命名保持不变）
  - `combine_take_xp_minus_3_and_consumes_both`（39→36、左右结果均清空）
  - `conflict_sharpness_smite_no_result`（锋利+亡灵杀手冲突 → 无结果 cost -1）
  - `host.log_anvil_take_cost1_and_cost3`（`cost=1 onlyRename=1`、`cost=3 onlyRename=0 consumeRight=1`）
- **`AnvilRulesSelfTest`**（纯 Java）：**12/12 PASS**：重命名、材料修理（2 钻石满修 cost2/consume2；1 钻石部分修
  damage 500→110）、修理+重命名（cost3/consume2）、同物品耐久合并（1000+1000→252，cost2）、附魔合并
  （锋利 2+2→3 cost3）、附魔书半价（锋利 1+书1→2 cost2）、锋利+亡灵杀手冲突拒绝、无关右槽拒绝、空白重命名去名、
  多附魔书成本 22、未知玩家 take 拒绝。
- **回归**（rel28 / heavy-r24）：`container_round2_probe` 66/66；`CommandExecutionSelfTest` 503/503、
  `CommandSelfTest` 35/35、`TabTrim 12/12`、`PermissionSelfTest 54/54`；`functional_probe` op 41/41、nonop 32/32；
  `mob_probe` 13/13；严格屏幕 `heavy-r24`：`loaded=95 initialized=95 failed=0`、`strict root-init=19/19`、峰值 568 MiB。

## 4. 边界与未覆盖（如实）

- 附魔台：未派发 Bukkit `PrepareItemEnchantEvent`/`EnchantItemEvent`；`enchantmentSeed` 用 LCG 步进（非玩家
  `random.nextInt()`），但同一 seed 下报价/施魔列表与 vanilla 算法逐位一致；书架判定按方块名 `bookshelf`/`*_bookshelf`
  + 中间格空气（不含数据包/模组自定义 `enchantment_power_provider` 标签方块）；附魔只写 `enchantments` 组件
  （`stored_enchantments` 走书→附魔书转换）；不建模 `Enchantment` 等级冲突后的附魔效果（与既有附魔效果边界一致）。
- 铁砧：不持久化 `repair_cost`（既往工作惩罚 l=0；修理后不累积）；不建模 12% 铁砧损坏；左槽限单件（原版可放
  多件整叠重命名，本实现避免整叠复制语义）；右槽材料修理可多件；重命名不做 § 颜色/`filterText` 清洗，按字节≤150
  （约 50 字符）；重命名与物品默认名相同也会计 1 级（原版比较 hoverName 会免）；无 `PrepareAnvilEvent`/
  `AnvilDamagedEvent`；铁砧无使用音效；附魔书左槽合并等未单独测但同一路径。
- `/enchant` 的 `setVerifiedItem` 修复只覆盖该命令；其它以公开别名 setter 写回物品的命令/插件仍会保持
  `unverified`（既有容器事务设计边界）。
