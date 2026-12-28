# round 126：`/fillbiome` 群系 tag 支持（`BiomeTags` 68 tags + 原生多群系填充 + JNI + 自测/重载/持久化）

- 日期：2026-12-28 13:34–15:00 +08:00
- 目标：objective 第 1/3 项（剩余原版命令子语法缺口）。round 123 差距清单与最终报告明确记录：`/fillbiome ... #minecraft:is_forest` 被显式拒绝（`Biome tags are not supported`），本轮补齐群系标签解析与真实填充分支（`#tag`、单成员/多成员、tab 补全、覆盖/重发/`biomes.dat` 持久化）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 126（新预算第 3 轮）。

## 0. 结论（先看）

| 项 | 基线（`19b35cd` B4-105） | **本轮（B4-106）** |
| --- | --- | --- |
| `/fillbiome ... #tag` | 显式拒绝：`Biome tags are not supported by /fillbiome in this runtime: #minecraft:is_forest` | **支持**：vanilla 1.21.11 全部 **68 个群系 tag**（含 `has_structure/*` 等嵌套 id）与 65 个群系成员；`#minecraft:is_forest` 等直接可用 |
| 多成员 tag 语义 | — | 每个 4×4×4 cell 从 tag 成员（已注册 wire id 集合）**确定性逐 cell 选取**（`pick_tag_biome(bx,by,bz)` 哈希；每个 cell 保证 ∈ tag）；单成员 tag 走直接 `worldFillBiome`；校验/未装载/体积/持久化/区块重发与直接 id 完全一致 |
| 未知/空 tag | — | 未知 tag → `Unknown biome: #minecraft:nope`；成员全部未注册 → `Biome tag resolves to no registered biomes: #...`；`replace` 过滤仍显式拒绝（未变） |
| tab 补全 | 仅直接群系 id | `#` 前缀补全全部 tag：`/fillbiome 0 0 0 15 15 15 #minecraft:is_f` → `#minecraft:is_forest` |
| 自测 | 505/505 | **511/511**（+6：未知 tag、已知 tag 解析后 native 未绑定、单成员 tag、`BiomeTags` 表 3 项、tab 补全） |
| 运行时实测 | — | `big-globe` 单 slug **PASS（288.2s，`failed=[]`）**：`server.fillbiome_command` 全部检查为真（含 `unknown_tag`、`tag_forest_reply/subset/variety`、`tag_pyramid_reply/all_desert`）；重启持久化 `forest_ok=true`（逐 cell 模式与重启前一致）、`pyramid_ok=true`、`desert_ok/taiga_ok=true` |
| 回归 | r179 32/32；heavy 13/13 | **r181 runner 32/32 PASS**（`13:57:27–14:15:53`；selftest **511/511**、worldgen 130/130、红石 155、container 66、brewing PASS、managed-early 9、screen 19/19 95/95 469）；**heavy r181 13/13 首跑全绿**（`14:16:00–14:48:04`，exit 0，`failed=[]`；13/13 均含 `server_fillbiome` tag 6 项全真 + 重启持久化 `forest_ok/pyramid_ok=true`） |

**诚实边界**：vanilla 多成员 tag 用 `level.random` 逐 cell 随机选群系；本实现用 `(bx,by,bz)` 确定性哈希（可复现、跨重启稳定；模式固定但每次重填相同区域得到相同分布）。`replace <filter>` 仍未实现；mod 自定义群系 tag 不在 `BiomeTags`（仅 vanilla 68 tags）；未注册成员被跳过。

## 1. 群系 tag 表（生成期，不依赖运行时 jar）

- 生成器：`tools/codegen/gen-biome-tags.py`（`--jar` 默认 `J:/MC-chajian/build/tmp/server-1.21.11.jar`）→ 生成 `java/rt/src/com/mcchajian/rt/command/builtin/BiomeTags.java`（已提交，22,120 B，196 行）。
- 来源：jar 内 `data/minecraft/tags/worldgen/biome/**/*.json`（68 个文件；顶层如 `is_forest`、`is_overworld`，嵌套目录如 `has_structure/desert_pyramid`）。tag id 规则：`<ns>:<相对 biome 目录的路径>`。
- 解析：生成期递归展开 `#` 引用（23 个 tag 含 `#` 成员），保序去重；结果：**68 tags / 65 个不同群系成员**；与运行时群系注册表（`tags_data.cpp` 65 entries）逐一核对，**全部 65 个成员 `worldBiomeWireId >= 0`（无未解析项）**；`worldBiomeWireId` 本身未改动。
- 示例：`minecraft:is_forest` = `[forest, flower_forest, birch_forest, old_growth_birch_forest, dark_forest, pale_garden, grove]`（7）；`minecraft:is_beach` = `[beach, snowy_beach]`；`minecraft:has_structure/desert_pyramid` = `[desert]`（单成员）；`minecraft:is_overworld` = 54；`minecraft:is_nether` = 5；`minecraft:is_end` = 5。
- `BiomeTags` API：`members(tagKey)`（未知 → 空列表）、`tagKeys()`（字典序）、`size()`（68）。

## 2. 原生多群系填充与 JNI

- `native/src/bridge/biome_overrides.{h,cpp}`：
  - 抽出内部 `fill_region_impl(min..max, const int* wire_ids, int id_count, out_cells, out_chunks, err)`；原 `fill_region` 成为 `id_count==1` 包装（行为/签名不变）；新增 `fill_region_multi(min..max, const int* wire_ids, int id_count, ...)`。
  - 校验：`id_count∈[1,64]`、每个 id∈[0,64]、4 格量化、范围/高度/世界域、涉及区块全部已装载（全有或全无）——与直接填充一致。
  - **逐 cell 选取**：`pick_tag_biome(wire_ids, id_count, bx, by, bz)`：以量化原点 `(bx,by,bz)` 的 64 位哈希（`mix64` 风格）`% id_count` 选一个；`id_count==1` 恒取 `wire_ids[0]`。同一 cell 的分布跨重填/重启稳定。
  - 写入/覆盖代际/`play_request_chunk_resync_all()`/`biomes.dat` 落盘/错误码 `0,-1,-2,-3` 与直接填充共用同一实现。
- `native/src/host/jvm_host.cpp`：新增 `mc_jni_worldFillBiomeTags(env, cls, min_x..max_z, jintArray wire_ids, jintArray out_counts)` → `fill_region_multi`；**可选注册**（主表注册成功后 `GetStaticMethodID("worldFillBiomeTags", "(IIIIII[I[I)I")`，缺方法按 `NoSuchMethodError` 放行，保持旧 Java 运行时兼容）；日志 `[fillbiome] native tag fill failed (...)`。
  - 调试记录：首次实现误写为 7 个 `I` 的签名（应为 6 个 `I`：`minX,minY,minZ,maxX,maxY,maxZ,[I,[I`），导致多成员 tag 报 `UnsatisfiedLinkError`；修正为 `(IIIIII[I[I)I` 并核对 exe 内签名字符串后通过。
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`：新增 `public static native int worldFillBiomeTags(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, int[] wireIds, int[] outCounts);`。

## 3. 命令层（`FillBiomeCommand.java`）

- 解析：`args[6]` 以 `#` 开头进入 tag 分支：去 `#`、小写、缺省命名空间补 `minecraft:`、正则 `[a-z0-9_.-]+:[a-z0-9_./-]+`（允许 `has_structure/...` 的 `/`）；`BiomeTags.members(tagKey)` → 逐个 `worldBiomeWireId` → 去重保序；未知 tag（不在表）→ `Unknown biome: #...`；表内但无已注册成员 → `Biome tag resolves to no registered biomes: #...`。
- 分支：成员 id 数 ==1 → `NativeBridge.worldFillBiome(...)`（与直接 id 相同路径）；>1 → `NativeBridge.worldFillBiomeTags(..., int[] ids, counts)`；成功文案仍为 `N biome entry/entries set between min and max`（N=cell 数；bbox 为量化后 min/max）；错误码 -1/-2/-3 文案与直接填充一致；未绑定 native 时明确 `Biome registry is unavailable` / `Biome fill is unavailable`。
- 不变：`replace <filter>` 仍显式拒绝（`Biome filter replacement (...)`）；坐标量化/体积上限（gamerule `max_block_modifications`）/相对坐标/未装载/越界语义不变；权限 `minecraft.command.fillbiome`。
- tab 补全：前缀 `#` 时列出 `#` + 全部 68 个 tag（按前缀过滤）；否则仍列已注册群系 id。
- 类注释同步更新（支持 tag；注明确定性逐 cell 选群系的诚实边界）。

## 4. 验证

### 4.1 自测（独立 JVM，无 native）
- `CommandExecutionSelfTest`：`511/511 PASS`（旧 505；替换原 `tag unsupported` 断言为 6 项新断言）：
  - `fillbiome.unknown tag explicit`：`#minecraft:nope` → `Unknown biome: #minecraft:nope`；
  - `fillbiome.tag known resolves then native unavailable`：`#minecraft:is_forest` → `Biome registry is unavailable`（证明 tag 已解析到成员并尝试 native，无 native 不伪造）；
  - `fillbiome.tag single-member known resolves then native`：`#minecraft:has_structure/desert_pyramid` 同上；
  - `fillbiome.BiomeTags is_forest members`（精确 7 项列表）、`recursive tag #refs resolved`（`is_ocean` 含 ocean/deep_ocean/warm_ocean；`is_overworld`==54 且含 deep_dark/mushroom_fields）、`single-member + unknown + size`（`has_structure/desert_pyramid==[desert]`、`is_nether` 5、`is_beach` 2、`nope` 空、size 68）；
  - `tab.fillbiome biome tag #minecraft:is_f -> is_forest`（仅 tag，不混入直接 id）。

### 4.2 运行时实测（真实 host + 协议 bot，`big-globe` 单 slug）
- `python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug big-globe --shadow build/fabric-r12z/classes-real-intermediary`（`13:52:31–13:57:21`，288.2s，exit 0）→ **PASS，`failed=[]`**。
- `server.fillbiome_command` 全部检查为真（含既有 `usage/unknown_biome/replace_unsupported/out_of_world/too_big/not_loaded/relative*/desert*/taiga*`）：
  - `unknown_tag`：`/fillbiome 0 -64 0 15 -49 15 #minecraft:nope` → `Unknown biome: #minecraft:nope`；
  - `tag_forest_reply/subset/variety`：`/fillbiome 0 -32 0 15 -17 15 #minecraft:is_forest` → `64 biome entry/entries set between 0, -32, 0 and 12, -20, 12`；解码 chunk (0,0) 第 2 段 64 个 biome cell 全部 ∈ 7 成员 id 集合，且实际出现 7 种（样例 `[36, 39, 21, 20, 36, 25, 21, 39]`）；
  - `tag_pyramid_reply/all_desert`：`/fillbiome 0 -16 0 15 -1 15 #minecraft:has_structure/desert_pyramid` → `64 biome entry/entries set between 0, -16, 0 and 12, -4, 12`；第 3 段 64 cell 全为 desert；
  - 重启持久化（`server.fillbiome_persist`）：`desert_ok/taiga_ok/forest_ok/pyramid_ok` 全真；`forest_sample` 重启前后一致 `[36, 39, 21, 20, 36, 25, 21, 39]`；`pyramid_sample` 全 14（desert）。
- 调试记录：探针首跑因改名残留 `r_fb_tag` 引用报 `NameError` 中止（已清理）；第二次因上述 7I 签名报 `UnsatisfiedLinkError`（已修）。均非运行时语义失败。

## 5. 回归

- **runner r181（低负载，32 项）**：见 §5.2；**heavy `--all`（独立运行）**：见 §5.1。

### 5.1 重型 `--all`（round 126）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`14:16:00–14:48:04`，exit 0，独立运行无并发）；证据：`build/tmp/lead17/r181-evidence/join-r181-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 119.5s、artifacts 127.1s、farmers-delight-refabricated 119.2s、magic-vibe-decorations 112.0s、the-graveyard-fabric 165.0s、streams-reflowing 109.9s（wire_only）、prefab 113.0s、friends-and-foes 132.8s、decocraft 158.5s、roadweaver 113.2s（wire_only）、roguelikedungeons 116.4s（saved-world region diff 25,010 y −60..116 36/36）、big-globe 265.6s、fish-of-thieves 269.0s；均 `root_init=true join=true`（10 个 world_command + 1 roguelike world content + 2 wire_only）。
- **fillbiome tag 在全部 13 个 slug 的真实 host 运行时中执行并断言全真**：`unknown_tag`、`tag_forest_reply`、`tag_forest_subset`、`tag_forest_variety`、`tag_pyramid_reply`、`tag_pyramid_all_desert` 均 `true`（另有既有 usage/unknown_biome/replace_unsupported/out_of_world/too_big/not_loaded/relative*/desert*/taiga* 全部为真）。
- **重启持久化**（执行重启检查的 big-globe / decocraft / fish-of-thieves）：`desert_ok`、`taiga_ok`、`forest_ok`、`pyramid_ok` 全真；`forest_sample` 重启前后一致（如 big-globe `[36, 39, 21, 20, 36, 25, 21, 39]`），`pyramid_sample` 全 14（desert）。
- 单 slug 预验证：`big-globe` 单跑（`13:52:31–13:57:21`，288.2s，exit 0，`failed=[]`）；两次早期失败均属补丁调试（探针残留 `r_fb_tag` NameError；JNI 签名 7I 笔误 → `UnsatisfiedLinkError`），已在最终代码/探针修正后全绿。

### 5.2 runner r181（低负载，32 项）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r181 --log build/tmp/lead17/rel-r181`（`13:57:27–14:15:53`，exit 0，**32/32 PASS，0 FAIL / 0 SKIP**）：

- **A 21**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **511/511**（旧 505；+6 fillbiome tag/BiomeTags/tab 断言）、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **130/130**（本轮无世界生成改动，保持）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 673）。
- 证据：`build/tmp/lead17/r181-evidence/`（`runrel-full-r181.log`、`rel-r181/`、`rel-r181-results/`、`selftest-r180a.log`、`tagtest-bigglobe-r180c.log`）。

## 6. 边界（诚实）

1. **确定性 vs 随机**：vanilla 多成员 tag 每 cell 用 `level.random` 随机选；本实现以 `(bx,by,bz)` 哈希确定选择（同一区域重填/重启结果一致，可复现）；不能保证与原版随机分布逐次一致，也不保证覆盖 tag 中每个成员（64 cell 抽 7 成员时通常全部出现，但不保证）。
2. **replace 过滤**仍不支持：`/fillbiome ... replace <filter>` 继续显式拒绝；`#tag` 仅作为**填充目标**。
3. **tag 范围**：仅 vanilla 68 个群系 tag（构建期生成，运行时无 jar 依赖）；mod 自定义群系 tag 未纳入；tag 成员若未在运行时注册会被跳过（当前 65 成员全部注册、无跳过）。
4. 运行时填充分支共享直接填充的既有边界：仅主世界/已装载区块、4 格量化、体积上限；未验证真实客户端画面/渲染；确定性哈希为自研近似，非 vanilla RNG 复刻。
5. 旧边界不变：`/data block`（无 BE NBT）、`/gamerule` 仅 4 条写规则、`/place feature`、`/execute in` 等仍缺（见 `2026-12-28-final-gap-report.md`）。

## 7. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `19b35cd` B4-105）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`tools/codegen/gen-biome-tags.py`、`java/rt/src/com/mcchajian/rt/command/builtin/BiomeTags.java`、`native/src/bridge/biome_overrides.{h,cpp}`、`native/src/host/jvm_host.cpp`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`java/rt/src/com/mcchajian/rt/command/builtin/FillBiomeCommand.java`、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`、`tools/server-bench/heavy_join_probe.py`、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① `/gamerule` 真实规则（如 `doFireTick`/`randomTickSpeed`/`keepInventory`/`doMobSpawning`）；② `/locate structure` 或 `/locate biome` 扩展；③ `/data block`（BE NBT 视图）；④ 红石事件/analog 源；⑤ 容器长尾/边界；⑥ 更新最终差距报告（`/fillbiome` tags 闭合）。
