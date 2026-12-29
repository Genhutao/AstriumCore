# round 138：`/loot insert` 真实容器写入（确定性战利品表 → 容器 BE 槽位 + 溢出真实掉落）

- 日期：2026-12-29 08:58–10:10 +08:00
- 目标：objective 第 1 项（剩余原版命令 / 容器扩展）。`/loot insert` 此前为显式占位（`Loot insert is not implemented: ... no Java/native container slot write bridge`；selftest/heavy 均断言“未实现”）。本轮利用既有 native 容器原语 `mc_container_set_slot`（真实 repository commit / 脏区块）与 round 134 的容器只读快照，把 `/loot insert` 做成真实执行器。
- 分支/提交：`protocol-393-play-verifier`（父提交 `93b477f` B4-117；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 138。

## 0. 结论（先看）

| 项 | 基线（`93b477f` B4-117） | **本轮（B4-118）** |
| --- | --- | --- |
| `/loot insert <x> <y> <z> <loot_table>` | 明确未实现（`Loot insert is not implemented...`） | **真实实现**：校验坐标 → 战利品表存在 → 世界/区块已加载 → 读取容器 BE 真实快照（round 134）→ 判定容器类型/槽数/已占槽 → `LootTables.evaluate` 真实求值 → 按空槽升序经 native `mc_container_set_slot` 写入（>64 自动拆分为 64 栈）；空槽不足 → 剩余栈经 `World.dropItemNaturally` 在容器位置生成**真实掉落实体**；回复 `Inserted N stack(s) (M item(s)) from loot table T into x, y, z[; dropped D overflow stack(s) (E item(s)) at container position]` |
| 支持容器 | — | `chest`、`trapped_chest`、`barrel`、`shulker_box`（17 色）、`hopper`(5 槽)、`dispenser`(9 槽)、`dropper`(9 槽)；其它容器（furnace/blast_furnace/smoker/brewing_stand 等）→ 明确报 `Loot insert is not supported for container <id> at ... (supported: ...)` |
| 错误路径 | 仅“未实现” | 未加载区块 → `That position is not loaded`；普通方块 → `Loot insert target at x, y, z is not a container`；非容器 BE（告示牌）→ 沿用 `Block entity ... has no NBT view in this runtime`；未知表 → `Unknown loot table: ...`；坏坐标 → `Invalid coordinates: expected integer x y z.`；无世界 → `No world is available.`；无宿主 → `Container write bridge unavailable ...`；native 写失败 → 明确报槽位与已插入数（不伪造成功） |
| 回读验证 | — | 写入后 `/data get block <pos>`（round 134）立即读到真实 `Items:[{Slot:Nb,id:"...",count:N}]`；命令探针逐项断言 chest/barrel/hopper/dispenser 的 SNBT |
| 原生 | 无容器写入 JNI | `jvm_host.cpp` 新增 JNI `worldContainerSetSlot(IIIILjava/lang/String;I)I`（tick 线程经 `world_data_for_java` 取 store → `mc_container_set_slot`；返回 native rc）；`NativeBridge.worldContainerSetSlot`；RegisterNatives 已登记 |
| 自测 | 569/569（含 `loot.insert honest unsupported`） | **572/572**（替换旧断言 +3 净增：insert no world / invalid coords / unknown table / usage） |
| 命令运行时 | command_probe 587 | **command_probe 622/622**（+35 `loot.insert.*`：chest conduit→`Slot:0b` + pumpkin_seeds×4→`Slot:1b` 精确 SNBT；hopper 5 槽填满；dispenser 9 槽填满 + 第 10 次溢出掉落；barrel；furnace 不支持；stone 非容器；未加载；未知表；坏坐标；usage） |
| 重型探针 | `insert_unsupported` 断言旧占位 | 更新为真实插入：`/setblock 2 -59 1 chest` → `/loot insert 2 -59 1 r19probe:loot_test`（真实数据包表 diamond×2）→ `/data get block 2 -59 1 Items` 回读 `Slot:0b id:"minecraft:diamond" count:2`；随 heavy r212 验证 |
| 回归 | r209 33/33；heavy r210 13/13 | **runner r211 33/33 PASS**（`09:10–09:28:29`；worldgen 160/160、command 622、selftest 572、container 71/71、mob 16/16、worldsim PASS、redstone 26、worldtime 24、harvest 44、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 668）；**heavy r212 13/13 首跑全绿**（`09:28–09:58:22`，B4-118 二进制，`failed=[]`，全部 `server.loot_command` 通过（真实 chest 插入 + 回读 diamond×2）；graveyard `drops=[1549]`；fillbiome/重启持久化全真） |

**诚实边界**：① 仅方块容器（不支持实体容器/`loot insert` 到实体或矿车）；② 支持的容器限通用存储 7 类（见上），熔炉族/酿造台等明确不支持（其槽位有输入/燃料/配方限制语义，本轮不伪造）；③ 只写入**空槽**（升序），**不与已有未满堆叠合并**，也不实现 vanilla `shuffleAndSplitItems`/随机选槽/随机打散——顺序、结果确定；单栈 >64 按 64 拆分；空槽不足的剩余栈全部掉落在容器中心；④ 物品仅 `id+count`（运行时 `LootTables` 不求值组件载荷、容器槽写入亦仅 id+count；无组件语义）；⑤ 战利品表上下文为无实体/无工具/无幸运的默认求值（与 `/loot give|spawn` 相同）；⑥ 不自动加载区块；⑦ `/loot` 其余未支持项（`loot replace`、`loot fish`、`bonus_rolls`/函数/条件等）不变。

## 1. 实现

### 1.1 原生 / JNI / NativeBridge

- `native/src/host/jvm_host.cpp`：
  ```cpp
  jint JNICALL mc_jni_worldContainerSetSlot(JNIEnv* env, jclass, jint x, jint y, jint z,
                                            jint slot, jstring item, jint count) {
      MC_JNI_GUARD_BEGIN
      if (slot < 0 || count < 0 || count > 64 || item == nullptr) return -1;
      HostWorldData* const wd = world_data_for_java(env, "worldContainerSetSlot(...)");
      if (wd == nullptr || wd->store == nullptr) return -1;
      const char* id = env->GetStringUTFChars(item, nullptr);
      if (id == nullptr) return -1;
      const int rc = mc_container_set_slot(wd->store, x, y, z, slot, id, count);
      env->ReleaseStringUTFChars(item, id);
      return static_cast<jint>(rc);
      MC_JNI_GUARD_END(env, "mc_jni_worldContainerSetSlot", -1)
  }
  ```
  RegisterNatives：`worldContainerSetSlot (IIIILjava/lang/String;I)I`。`mc_container_set_slot` 为既有 C API（Kinds 容器、`mc::containers::commit` 真实提交、脏区块；count=0 清空；slots 越界返回 -1）。
- `NativeBridge.worldContainerSetSlot(int x, int y, int z, int slot, String itemId, int count)`。

### 1.2 `LootCommand.java`

- 类注释/`description()` 更新：`insert` 为真实实现（写入容器槽位），并列出边界。
- 辅助：`containerSlotCount(kindId)`（chest/trapped_chest/barrel/shulker_box/`_shulker_box`→27；hopper→5；dispenser/dropper→9；其它 -1）；`itemIdOf(Material)`（`NamespacedKey` → `namespace:key`，回退枚举名）。
- `insert(...)`：
  1. 参数 5 个；坐标整数校验（`Invalid coordinates: expected integer x y z.`）；`LootTables.exists`（`Unknown loot table`）；`CommandSupport.world`（`No world is available.`）；
  2. `NativeBridge.worldChunkLoaded(x>>4, z>>4)`：未加载 → `That position is not loaded`；JNI 未绑定 → `Container write bridge unavailable ...`；
  3. `DataCommand.readBlockNbt`（round 134 快照）：非 BE → `Loot insert target at x, y, z is not a container`；非容器 BE/读错误 → 原样明确报错；
  4. 读 `id` 判容器类型与槽数；不支持容器 → 明确 unsupported；读 `Items` 已占 `Slot` 集合 → 空槽升序列表；
  5. `LootTables.evaluate(tableId)`（真实求值；空结果 → `Loot table ... produced no items (rolled empty); nothing inserted.`）；
  6. 逐栈写入：>64 拆为 64；有空槽 → `NativeBridge.worldContainerSetSlot`（rc≠0 → 明确报失败槽位与已插入数）；无空槽 → `world.dropItemNaturally(new Location(world, x+0.5, y+0.5, z+0.5), new ItemStack(material, chunk))`（真实掉落实体）；
  7. 汇总回复 `Inserted N item stack(s) (M item(s)) from loot table T into x, y, z`（+ 溢出 `; dropped D overflow stack(s) (E item(s)) at container position`）。
- tab：既有 `args.length == 5` 的表名补全已覆盖 insert（无需改动）。

## 2. 验证

### 2.1 自测（独立 JVM，无 native；`09:01`）
- `CommandExecutionSelfTest`：**572/572 PASS**（旧 569；旧 `loot.insert honest unsupported` 替换为 4 项）：`loot.insert no world explicit`（`/loot insert 0 0 0 r19test:test` → `No world is available.`）、`loot.insert invalid coords explicit`、`loot.insert unknown table explicit`、`loot.insert usage`（`/loot insert 0 0 0` → `Usage: /loot`）。

### 2.2 命令运行时（`command_probe.py`，真实 host + 真实容器/战利品表；`09:08:52–09:10:05`）
- **622/622 PASS**（旧 587；+35）：
  - chest `(20,100,24)`：`/loot insert ... minecraft:blocks/conduit` → `Inserted 1 item stack(s) (1 item(s)) ...`；`/data get block 20 100 24` → `{id:"minecraft:chest",x:20,y:100,z:24,Items:[{Slot:0b,id:"minecraft:conduit",count:1}]}`；再插 `minecraft:carve/pumpkin` → `Inserted 1 item stack(s) (4 item(s))`；`Items` → `[{Slot:0b,...conduit...},{Slot:1b,id:"minecraft:pumpkin_seeds",count:4}]`；
  - hopper `(20,100,25)`：5 次 conduit 插入全部 `Inserted 1 stack (1 item)`；`/data get block ... Items` → 恰好 5 槽（`Slot:0b..4b`，各 `count:1`）；
  - dispenser `(20,100,29)`：9 次 conduit 填满 9 槽；第 10 次 → `Inserted 0 item stack(s) (0 item(s)) ...; dropped 1 overflow stack(s) (1 item(s)) at container position`；`Items` → 恰好 9 槽（`Slot:0b..8b`，无 `Slot:9b`）；
  - barrel `(20,100,26)`：`carve/pumpkin` → `Items:[{Slot:0b,id:"minecraft:pumpkin_seeds",count:4}]`；
  - furnace `(20,100,27)`：`Loot insert is not supported for container minecraft:furnace at 20, 100, 27`；
  - stone `(20,100,28)`：`Loot insert target at 20, 100, 28 is not a container`；
  - 远区 `(1000000,64,1000000)`：`That position is not loaded`；
  - `minecraft:nope` → `Unknown loot table: minecraft:nope`；`/loot insert x 0 0 ...` → `Invalid coordinates...`；`/loot insert 1 2 3` → `Usage: /loot`。

### 2.3 调试记录（真实行为/探针解析两处）
1. **hopper 溢出回读出现 `Slot:0b count:2`**：首版溢出测试放在 hopper 上：第 6 次 `insert` 正确报 `Inserted 0 ... dropped 1`，但紧接着 `/data get block` 看到 `Slot:0b count:2`（+1）。原因是 **hopper 的 tick 真实拾取了掉落在自身范围内的物品实体**（`blockentity.cpp` hopper 物品实体吸取逻辑，AABB 覆盖 hopper 位置；与 vanilla hopper 会吸入上方/自身范围掉落物一致），并合并进已有 `Slot:0b`。这不是插入 bug；改为 hopper 只测 5 槽填满、溢出用 **dispenser**（9 槽，不拾取实体）验证 → 通过。同时如实记录该联动：往满 hopper 插入时溢出物会被 hopper 吸回（真实行为）。
2. **5/9 槽 SNBT 回读判定失败**：`command_probe.texts_since` 合并 `nbt_texts` 解码文本与 raw payload fallback（`' | '` 连接），导致 `joined.count('count:1')` 被 raw 文本重复计数。修正为仅在解码后的第一段（`joined.split(' | ')[0]`）计数，并等待列表尾部 token 到达（大列表跨 System Chat 分段）。

## 3. 改动文件

- `native/src/host/jvm_host.cpp`（JNI `worldContainerSetSlot` + RegisterNatives）
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`（`worldContainerSetSlot`）
- `java/rt/src/com/mcchajian/rt/command/builtin/LootCommand.java`（`insert` 真实实现 + 辅助 + javadoc/description）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（loot insert 4 项）
- `tools/server-bench/command_probe.py`（+35 `loot.insert.*`）
- `tools/server-bench/heavy_join_probe.py`（`insert_unsupported` → `insert_set_chest`/`insert_reply`/`insert_container`）
- 本审计、最终报告
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。

## 4. 回归

- **runner r211（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r212**：见 §4.1。
- 部署：B4-118 native（host.exe `09:01` 重建 `jvm_host.cpp`；bridge 未变）已复制到 `build/lite-host/heavy-r5/final/` 后再跑 runner/heavy。

### 4.1 重型 `--all`（round 138）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-118 二进制已于 `09:10` 部署到 `build/lite-host/heavy-r5/final/`；`09:28–09:58:22`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r212-evidence/join-r212-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 111.1s、artifacts 125.3s、farmers-delight 111.1s、magic-vibe 109.3s、graveyard 160.7s（`dropped_item_ids=[1549]`，未触发 `loot_retry`）、streams-reflowing 108.2s（wire_only）、prefab 109.5s、friends-and-foes 122.3s、decocraft 131.9s、roadweaver 113.2s（wire_only）、roguelikedungeons 112.5s、big-globe 238.3s（`forest_ok/pyramid_ok` 均 true）、fish-of-thieves 229.7s（`forest_ok/pyramid_ok` 均 true）；均 `root_init=true join=true`。
- 全部 slug 的 `server.loot_command` 通过（更新后的 `insert_set_chest`/`insert_reply`/`insert_container`：`/setblock 2 -59 1 chest` → `/loot insert 2 -59 1 r19probe:loot_test` → `/data get block 2 -59 1 Items` 回读 `Slot:0b id:"minecraft:diamond" count:2`），同时 `server.fillbiome_command`、`server.data_command`、重启持久化（big-globe/decocraft/fish）保持全真；`tick_control`/`perf_report`/`jfr_recording` 均 PASS。

### 4.2 runner r211（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r211 --log build/tmp/lead17/rel-r211`（`09:10–09:28:29`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **572/572**、rel-crafting 15、rel-container 71/71、rel-command **622/622**（含 35 项 `loot.insert.*` + 16 项 `execute.if.items.*` + 8 项 `execute.if.loaded.*` + 15 项 `execute.if.data.*`）、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 668**。
- 证据：`build/tmp/lead17/r211-evidence/`（`runrel-full-r211.log`、`rel-r211/` 日志、`rel-r211-results/`、`selftest-r211a.log`）。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `93b477f` B4-117）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `/locate structure`（从 worldgen 结构选址抽出扫描，中大型）；② 容器长尾（砂轮/织布机/制图台/信标/末影箱/合成器）；③ `/data modify|merge|remove block`（容器槽写回，可复用本轮 `worldContainerSetSlot`）；④ `keepInventory`（需死亡掉落/经验模型）；⑤ 更新最终差距报告（`/loot insert` 闭合）。
