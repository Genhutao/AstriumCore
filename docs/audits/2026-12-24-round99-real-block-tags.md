# 第 137 轮（round 99）：真实方块标签成员（204 block tag / 4494 成员）——`BlockState.is(TagKey)` 与 `FallingBlock.isFree` 的 FIRE 标签从空视图升级为真实语义

- 日期：2026-12-24（工作时段 19:55–21:35 +08:00）
- 目标：推进 goal 第 2 项“重型模组真实语义”与第 1 项“主玩法完备”：此前 `BlockStateBase#is(TagKey)` 是**空标签视图恒 false**（`FallingBlock.isFree` 的 `BlockTags.FIRE` 也因此恒 false），模组/世界生成里常见的 `state.is(BlockTags.LOGS/LEAVES/FIRE/STONE_BRICKS/...)` 全部得不到真实答案（roguelike 的 `findSurface` 即调用 LOGS/LEAVES）。本轮从 1.21.11 客户端 jar 的 core datapack 提取全部 **204 个 block tag / 4494 条成员**（递归展开嵌套），实现真实查询并接入 `is(TagKey)` 与 `FallingBlock.isFree`；同时新增可复跑的 C ABI 探针与 Java 影子类自测。
- 分支/提交：`protocol-393-play-verifier`（只推送该分支；`java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java` 为既有未暂存脏文件，本轮不暂存）。
- 轮次：goal round 99/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 98 基线（`b077ca0`） | **round 99（本轮，B4-80）** |
| --- | --- | --- |
| `BlockStateBase#is(TagKey)` | 空标签视图 → **恒 false** | **真实 vanilla block tag 成员**：`ShadowBlockTags.is` → `RealShadowRuntime.shadowBlockStateInTag` → JNI `blockTagContains` → C++ `block_tags_data`（204 tag / 4494 成员 + 5 个影子字段名别名）；`minecraft:oak_log` ∈ `logs/oak_logs/mineable_with_axe`，`fire` ∈ `fire/replaceable`，`stone_bricks` ∈ `stone_bricks/mineable_with_pickaxe`，`oak_leaves` ∈ `leaves/mineable_with_hoe` |
| `FallingBlock.isFree` 的 FIRE 分支 | 空标签视图（fire/soul_fire 恒非 free） | 真实 FIRE 标签：`fire`/`soul_fire` 为 free（`mc_block_tag_contains_name("minecraft:fire", name)`）；air/liquid/canBeReplaced 语义不变 |
| 边界语义 | — | 非 `minecraft:block` 注册表（item/entity/fluid…）/ 未知 tag / 运行时模组方块 / 越界 stateId / 未解析态（-1）→ **false**（不伪造）；数据包/模组自定义 tag 未建模 |
| 新自测 | — | **`BlockTagsSelfTest` 29/29 PASS**（真实影子类 + 扫描真实 stateId + 手工 TagKey：正/反/别名/非 block/未知/越界/未解析）；**`block_tags_probe.py`（C ABI，ctypes 直调 DLL）44/44 PASS**（表计数 209、34 contains、6 short-name、3 is_known） |
| 数据生成 | — | `tools/codegen/gen-block-tags/gen_block_tags.py` 从 1.21.11 jar 的 `data/minecraft/tags/block/**.json` 生成 `native/src/world/block_tags_data.cpp`（209 tag 条目含 5 别名 / 4494 成员 / 3206 行；nested 缺失 0、缺失 tag 0、环 0） |
| 回归 | screen 19/19、95/95、469；selftest 157；worldgen 85/93；REL 9/9；heavy 13/13 | **screen 19/19、95/95、469（RSS 671）；MixinSelfTest 157；worldgen 85/85 & 93/93；REL r139 9/9（selftest 504、command 485、func-op 45、func-nonop 36、harvest 44、mob 14、dimension 14、crafting 15、container 66）；heavy `--all` 13/13 首跑全清洁、零重试（roguelike 仍 `MOD WORLD CONTENT VERIFIED`、diff 25,004、36/36、108.7s；与 round 98 内容同一）** |

**诚实结论**：`state.is(TagKey)` 不再恒 false，改为真实 vanilla block tag 数据（204 tag/4494 成员）驱动的成员查询；`FallingBlock.isFree` 的 FIRE 分支同步真实化；全球/模组行为仍通过 13 根重型与 9 项 REL 回归。**边界同样明确**：只覆盖 `minecraft` 命名空间 core datapack 的 **block** 标签；其它注册表标签、数据包/模组自定义 tag、运行时模组方块不在表内（返回 false）；`is(HolderSet)` 仅 Named 路径经 `method_26164` 间接受益；Java 路径每调用一次含反射+JNI+bsearch（未做性能基线）。

## 1. 本轮改动

```
 A native/src/world/block_tags.h                  （查询 API：contains / contains_name / is_known / count）
 A native/src/world/block_tags_data.cpp           （生成产物：209 tag（204+5 别名）/ 4494 成员 / 3206 行）
 A native/src/world/block_tags_util.cpp           （短名→minecraft: 前缀规整）
 A native/src/world/block_tags_jni.cpp            （独立 JVM 测试用 JNI 导出：blockTagContains/blockStateString）
 A native/src/bridge/shadowmem_jni_standalone.cpp （独立 JVM 测试用 ShadowMemory 7 个 native 导出）
 A tools/codegen/gen-block-tags/gen_block_tags.py （jar → block tag 成员表生成器，递归展开嵌套）
 M native/src/bridge/shadowdispatch.cpp           （isFree 用真实 FIRE 标签；删除旧恒 false 的 is_tag handler）
 M native/src/host/jvm_host.cpp                   （mc_jni_blockTagContains + 注册）
 M java/rt/src/com/mcchajian/rt/NativeBridge.java （blockTagContains）
 M java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java（shadowBlockStateInTag；/mod-content 标签诊断行）
 A tools/codegen/gen-nms/extra-src/net/minecraft/ShadowBlockTags.java（is(TagKey) shadow 入口）
 M tools/codegen/gen-nms/dispatch/curated-methods.txt（is(TagKey) → java_native ShadowBlockTags.is；isFree 注释）
 A java/rt/src/com/mcchajian/rt/mixin/selftest/BlockTagsSelfTest.java（29 checks）
 A tools/server-bench/block_tags_probe.py          （C ABI 44 checks）
 A docs/audits/2026-12-24-round99-real-block-tags.md（本文件）
```
（`FabricApiClassLoader.java` 既有脏文件不暂存；构建产物不入库。）

### 1.1 数据生成（`gen_block_tags.py` → `block_tags_data.cpp`）

- 输入：`J:/MC-chajian/build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar`（sha256 记录在产物头；默认也尝试 `build/tmp/mcclient/...`）。
- 读取 `data/minecraft/tags/block/**.json` 共 **204** 个 tag；`values` 支持字符串（`minecraft:x` / `#minecraft:y`）与 `{id, required}`；嵌套 `#tag` 递归展开（环检测/缺失统计）；成员去重排序；未知条目保留（运行期查询自然不匹配）。
- 结果：209 个表条目 = 204 真实 tag + 5 个**影子字段名别名**；4494 条成员；nested 缺失 0 / 缺失 tag 0 / 环 0。
- 别名来源（已用 `static-seeds.tsv` 的 204 个 `BlockTags` 种子字段与 jar 路径逐一比对，仅 5 处不同）：
  - `minecraft:mineable_with_{axe,hoe,pickaxe,shovel}` → `minecraft:mineable/{axe,hoe,pickaxe,shovel}`（影子 `BlockTags.MINEABLE_WITH_AXE` 种子 location 为 `minecraft:mineable_with_axe`，真实 datapack 路径为 `mineable/axe`）；
  - `minecraft:dripstone_replaceable` → `minecraft:dripstone_replaceable_blocks`。
- 样例成员：`logs` 44、`leaves` 11、`fire` 2（`fire`/`soul_fire`）、`stone_bricks` 4、`dirt` 10、`crops` 8、`replaceable` 29、`mineable/pickaxe`（含别名）482。
- 查询实现：tag 二分（`strcmp`）+ 成员二分；`mc_block_tag_contains(tag, block_id)` 精确；`mc_block_tag_contains_name(tag, block_name)`：无 `:` 的短名自动补 `minecraft:`（因为 `mc_reg_block_name()` 返回 `"oak_log"` 等短名）。

### 1.2 `BlockStateBase#is(TagKey)` 真实接线

- curated 规则由 `mc_shadow_h_blockstate_is_tag`（恒 false）改为 `java_native expr:net.minecraft.ShadowBlockTags.is(this, arg0)`；生成影子代码 `class_4970$class_4971.method_26164(TagKey)` 变为 `return net.minecraft.ShadowBlockTags.is(this, arg0);`。
- `ShadowBlockTags.is(class_2688 state, class_6862 tag)`：仅接受有效 `stateId` 的 `class_2680`；反射调用 `RealShadowRuntime.shadowBlockStateInTag(stateId, tag)`（沿用既有 `ShadowBlockItems` 反射约定）。
- `RealShadowRuntime.shadowBlockStateInTag`：
  - 取 `tagKeyRegistry(tag)` / `tagKeyLocation(tag)`（真实 record 字段 `comp_326/comp_327`）；`registryIdText` 得到 `minecraft:block` 与 `minecraft:logs`；
  - 仅当注册表为 `minecraft:block` 时调用 `NativeBridge.blockTagContains(stateId, tagId)`；其它注册表直接 false；
  - 任何异常/空值返回 false。
- JNI：`NativeBridge.blockTagContains(int stateId, String tagId)` → 宿主 `mc_jni_blockTagContains`：`stateId < mc_reg_state_count()`（29671 states / 1166 blocks）→ `mc_reg_block_of_state` → `mc_reg_block_name`（短名）→ `mc_block_tag_contains_name(tag, name)`；运行时模组方块（state 不在生成表）/未知 tag/越界 → 0。
- 旧 C++ handler `mc_shadow_h_blockstate_is_tag` 已删除；无死路径。

### 1.3 `FallingBlock.isFree` 的 FIRE 标签真实化

- `mc_shadow_h_falling_block_is_free`：`is_air || fire_tag || is_liquid || replaceable`；`fire_tag = name != nullptr && mc_block_tag_contains_name("minecraft:fire", name)`（真实表：`fire`、`soul_fire`）。
- 其余分支保持 round 95 语义：air/cave_air/void_air 按名；water/lava/bubble_column 按名；`canBeReplaced` 用 `mc_reg_gen_state_replaceable`（生成表逐 state 位）。
- 真实语义效果：`BlockTags.FIRE` 中的 `fire`/`soul_fire` 现在是 `isFree`（此前恒 false）；`minecraft:fire` 同时也在 `replaceable` 表中（FIRE 分支保证即使 `canBeReplaced` 边界不同也正确）。

### 1.4 独立 JVM 测试基础设施（仅测试用导出）

- `block_tags_jni.cpp`：bridge DLL 导出 `Java_com_mcchajian_rt_NativeBridge_blockTagContains` / `..._blockStateString`（宿主路径不变，仍由 `RegisterNatives` 绑定 `jvm_host.cpp` 的实现）。
- `shadowmem_jni_standalone.cpp`：bridge DLL 导出 `gen_nms.shadow.ShadowMemory` 的 7 个 native 符号（薄包装 `shadowmem.cpp` 的 pool 函数），使独立 JVM 在 `System.load(bridge)` 后原生池可用（`nJniCalls` 探针绑定成功）。
- `BlockTagsSelfTest`：把 `gen_nms/shadow/*` 交给 app classloader（app classpath 含影子类目录），`net.minecraft.*` 仍由 `ShadowClassLoader` 从 `build/fabric-r12z/classes-real-intermediary` 定义（过滤 `ShadowSource`）；避免 ShadowClassLoader 定义的 ShadowMemory 找不到 app loader 载入的原生库。
- 这些导出只影响独立 JVM 测试；宿主 `--classes` 路径与 `RegisterNatives` 语义不变。

## 2. 实测与证据

### 2.1 数据生成

```
python -B -X utf8 tools/codegen/gen-block-tags/gen_block_tags.py \
  --client-jar J:/MC-chajian/build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar
```
→ `wrote native/src/world/block_tags_data.cpp {'cycles': 0, 'missing_nested': 0, 'missing_tags': 0, 'tags': 209, 'entries': 4494, ...}`（`r139-evidence/blocktags-gen.log`）。

### 2.2 C ABI 探针（`block_tags_probe.py`，ctypes 直调 DLL）

`44 checks` 全 PASS（`r139-evidence/blocktags-cprobe.log`）：
- 表计数 `mc_block_tag_count()==209`；
- 34 条 `mc_block_tag_contains`：logs/oak_logs/leaves/fire/stone_bricks/crops/dirt/replaceable/mineable 别名（含 `mineable_with_pickaxe` 与 `mineable/pickaxe` 一致）/dripstone 别名/未知 tag/未知方块；
- 6 条 `mc_block_tag_contains_name`（短名 `oak_log`/`fire`/`soul_fire`/`torch`/`mossy_stone_bricks` + 完整 id）；
- 3 条 `mc_block_tag_is_known`。

### 2.3 Java 影子类全链路自测（`BlockTagsSelfTest`，29 checks）

```
java -Dblocktags.shadowDir=.../build/fabric-r12z/classes-real-intermediary \
     -Dblocktags.bridge=.../build/native/msvc-x64-rel/mcchajian_bridge.dll \
     -cp "<rt>;<deps-cp>;<server libs>;<classes-real-intermediary>" \
     com.mcchajian.rt.mixin.selftest.BlockTagsSelfTest
```
`29 passed, 0 failed`（`r139-evidence/blocktags-selftest.log`）：
- 扫描 `NativeBridge.blockStateString` 找到真实 stateId：`oak_log=136`、`fire=3174`、`stone=1`、`oak_leaves`、`stone_bricks`、`air=0`（不硬编码）；
- 手工构造真实 `TagKey(ResourceKey("minecraft:root", "minecraft:block"), Identifier("minecraft", <tag>))`，调用真实生成的 `state.method_26164(tag)`：
  - `oak_log` → `logs`✓、`oak_logs`✓、`leaves`✗、`fire`✗、`mineable_with_axe`✓（别名）、`mineable_with_pickaxe`✗；
  - `oak_leaves` → `leaves`✓、`logs`✗、`mineable_with_hoe`✓；
  - `fire` → `fire`✓、`replaceable`✓、`logs`✗；
  - `stone_bricks` → `stone_bricks`✓、`mineable_with_pickaxe`✓；`stone` → `stone_bricks`✗、`dirt`✗；
  - `air` → `replaceable`✓、`logs`✗；
  - 边界：`minecraft:item` 注册表的 `logs` TagKey ✗；未知 tag ✗；stateId 60000 ✗；stateId -1 ✗。
- 调试与修复记录（诚实）：
  1. 首跑独立 JVM 因 `ShadowMemory` 由 ShadowClassLoader 定义、找不到 app loader 载入的 bridge 库 → `nAlloc is not linked`；加 `shadowmem_jni_standalone.cpp` 导出 7 个 native 符号，并把 `gen_nms/shadow/*` 交由 app classloader 后解决（`selftest-fail-nAlloc-r138c.log`）。
  2. 随后所有“真”用例返回 false、负例正常 → 定位 `mc_reg_block_name` 返回**短名**（`oak_log`）而表内是 `minecraft:oak_log`；新增 `mc_block_tag_contains_name` 并在 JNI / isFree 使用后 29/29 通过（`selftest-fail-shortname-r138d.log`）。

### 2.4 回归

- screen heavy（`screen-r139a.log`）：`large 19 32 0 671`、19/19 root init、95/95 initialized、targets 469、exit 0（真实标签未破坏任何模组初始化；`blockTag` 真实返回未引发异常）。
- MixinSelfTest：`157 passed, 0 failed`（`selftest-r139a.log`；仍用既有 `compile-real` 影子树）。
- worldgen：**85/85（no-bot）、93/93（full）**（`worldgen-{nobot,full}-r139a.log`；周 98 作物保持）。
- REL r139（`build/rel-r139/`，`r139-evidence/rel-r139-*.log`）：selftest **504/504**、crafting **15/15**、container **66/66**、command **485/485**、func-op **45/45**（本轮首跑即过，无 `cmd_list` 瞬态）、func-nonop **36/36**、harvest **44/44**、mob **14/14**、dimension **14/14**。
- 重型 `--all`：见 §5（13/13 首跑全清洁；真实标签未造成任何模组回归；roguelike 世界内容与 round 98 一致）。
- 说明：heavy/screen/REL r139 在最后一次 **仅 `/mod-content` 诊断字符串** 的 Java 重建之前完成；重建后重跑 `BlockTagsSelfTest` 29/29、`MixinSelfTest` 157、C ABI 44/44 均通过（无语义代码差异）。

## 3. 边界与差距清单（诚实）

1. **只覆盖 vanilla core datapack 的 `minecraft:block` 标签**：item/entity_type/fluid/game_event/poi 等标签注册表未建模（`is(TagKey)` 仅对 block 状态方法有意义；非 block 注册表传参直接 false）；数据包/模组自定义 tag（如 Fabric conventional tags）未加载（返回 false，不伪造）。
2. **运行时模组方块**：stateId 不在生成表（29671 states）内 → false；vanilla 标签本就不含模组方块，但数据包追加场景未建模（边界）。
3. **别名表**：5 个别名是“影子 `BlockTags` 字段名小写”与真实路径的差异；若未来映射/种子命名变化，须同步 `gen_block_tags.py` 的 `FIELD_ALIASES`（生成器会用 jar 校验 target 存在，缺则显式失败）。
4. **`is(HolderSet)`**：`BlockStateBase#is(HolderSet)` 的 Named 分支原先即委托 `method_26164(field_36459)`，因此对 Named holder set 间接受益；非 Named 的 HolderSet 组合路径未扩展（仍按既有实现/边界）。
5. **性能未测**：`state.is(TagKey)` 每次经 `ShadowBlockTags`→反射→JNI→C++ 二分，未做性能基线；模组在极热循环里大量调用时可能比 vanilla 慢（功能正确性优先；后续可缓存/直连）。
6. **`FallingBlock.isFree` 的 FIRE 分支**没有独立单测：独立 JVM 下 ShadowDispatch 未绑定无法调用该 C++ handler；已由 C ABI 验证 `contains_name("minecraft:fire","fire"/"soul_fire")==1`、`torch==0`，且 handler 仅一行追加该判定；真实 host 重型/backfill 未构造火下方场景。后续可加 host 侧 `isFree(fire)` 断言。
7. **旧边界不变**：结构放置引擎、voxel 形状表、block entity 存储、数据包标签加载、round 95 停用实验代码清理（`RealShadowSemantics.neutralizeBlockStateDefinition`、`ShadowBlockItems.defaultState`、`ShadowVanillaBlockSchemas.mergeMissing`）仍待后续轮次。
8. **`/mod-content` 诊断行**：已将 “tag membership/loading is not implemented” 更新为“block membership via native block_tags table; item/entity/fluid/datapack tags not modeled”（Java 重建后生效；不影响语义）。

## 4. 关键文件/行号索引

- `tools/codegen/gen-block-tags/gen_block_tags.py`：`load_raw` / `resolve`（嵌套展开）/ `FIELD_ALIASES` / `render`。
- `native/src/world/block_tags_data.cpp`：生成表（`kTagDefs[]`、`mc_block_tag_contains`、`mc_block_tag_is_known`、`mc_block_tag_count`）。
- `native/src/world/block_tags.h` / `block_tags_util.cpp`：`mc_block_tag_contains_name`（短名规整）。
- `native/src/world/block_tags_jni.cpp`、`native/src/bridge/shadowmem_jni_standalone.cpp`：独立 JVM 测试导出。
- `java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java`：`shadowBlockStateInTag`（round 99 新增，约 L2558–2585）。
- `tools/codegen/gen-nms/extra-src/net/minecraft/ShadowBlockTags.java`；curated `BlockStateBase#is(TagKey)` 规则（约 L2623–2626）。
- `native/src/bridge/shadowdispatch.cpp`：`mc_shadow_h_falling_block_is_free`（FIRE 判定，约 L3911）。
- `native/src/host/jvm_host.cpp`：`mc_jni_blockTagContains`（约 L1764–1788）与注册。
- 自测：`java/rt/src/com/mcchajian/rt/mixin/selftest/BlockTagsSelfTest.java`、`tools/server-bench/block_tags_probe.py`。
- 证据：`build/tmp/lead17/r139-evidence/`（生成日志、C ABI 与 Java 自测日志、失败调试日志、screen/selftest/worldgen/REL 日志与结果）。

## 5. 重型 `--all`（round 99 最终）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r139-final.log 2>&1
```
批跑（`20:43:05–21:12:54`，exit 0；归档 `r139-evidence/join-r139-final.log` + `r139-heavy-roguelike-result.json`）：
- **13/13 JOIN_OK、root init 全过、`failed_checks=[]`；首跑全清洁、零重试**（本轮无 `command_tree_received` 瞬态）。
- `roguelikedungeons`：**`MOD WORLD CONTENT VERIFIED (saved-world region diff)`**、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`、108.7s；`diff_total=25,004`、`changed_chunks=12`、`y -60..116`、36/36 断言；`plain_counts` 与 round 98 完全同构（stone 22,237；stone_bricks 831；stairs 182；cracked 285；cobble 219；mossy 193；gravel 83；torch 14；iron_bars 8；diamond 5；emerald 3；gold 6；lapis 1；wheat 9；potatoes 3；carrots 1；oak_log 6；oak_stairs 13；dirt 128；cave_air 659）。真实 block tag 未改变平坦 fixture 上的 `findSurface` 结果（无原木/树叶），也未破坏 generated tower/rooms/farm。
- 其余 12 根：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、big-globe、fish-of-thieves；全部 `failed=[]`。
- 结语：把 `state.is(TagKey)` 从“恒 false 空视图”换成真实 204 block tag 数据后，19 个 screen 模组、13 根重型与 9 项 REL 全部回归通过，roguelike 真实世界内容验证保持；新语义的能力边界（非 block 注册表/未知 tag/运行时模组方块/数据包 tag → false）与性能边界（未测）已记录在 §3。

## 6. 提交

- 本轮变更提交到 `protocol-393-play-verifier`（父提交 `b077ca0` B4-79），并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`；审计、生成器、自测与生成表随该提交入库。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 把 `BlockTagsSelfTest` / `block_tags_probe.py` 纳入 REL runner（当前单独运行）并在 host 侧补 `FallingBlock.isFree(fire)` 直接断言；② 继续 objective 第 1 项残余边界（村庄作物生长/堆肥/动物、结构放置引擎、voxel 形状、BE 存储）；③ 清理 round 95 停用实验代码（`RealShadowSemantics.neutralizeBlockStateDefinition`、`ShadowBlockItems.defaultState`、`ShadowVanillaBlockSchemas.mergeMissing`）；④ 评估 `state.is(TagKey)` 热路径缓存/直连（当前反射+JNI+bsearch）。
