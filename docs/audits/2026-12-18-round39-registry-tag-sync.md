# 第 39 轮审计：配置阶段 Registry Data / Update Tags 模组命名空间同步

日期：2026-12-18
基线：`6897b46`（第 38 轮，goal round 31）。
目标：补齐长期存在的两项静态/协议边界——`content.registry_data_has_mod_namespace_entries` 与
`content.update_tags_has_mod_namespace` 恒失败：配置阶段下发的 Registry Data 只有 23 个原版同步动态注册表 /
371 个原版条目，Update Tags 只有原版 602 个 tag；模组 jar 里的动态注册表条目（biome / enchantment / damage_type /
timeline / 变体注册表等）与模组标签（`data/<ns>/tags/...`）从未到达客户端。

## 实现

### 数据源与扫描（Java：`com.mcchajian.rt.mod.ModRegistrySync`，由 `ModContentBridge.onModsInitialized` 调用一次）

- 来源：已加载模组 jar（`ModLoader.loadedJarPaths()`）+ 已启用世界数据包（`CommandFunctions.worldDatapackDirs()`；
  遵守 `/datapack enable|disable`）。
- **动态注册表条目**：
  - 23 个原版同步动态注册表：`worldgen/biome`、`dimension_type`、`enchantment`、`damage_type`、`timeline`、
    `jukebox_song`、`painting_variant`、`trim_*`、`*_variant`、`dialog`、`instrument` 等；按
    `data/<ns>/<registry-path>/<entry>.json` 扫描（如 `data/bigglobe/worldgen/biome/ashen_wastes.json` →
    `bigglobe:ashen_wastes`）。
  - **模组自定义同步动态注册表**：读取 Fabric API 在 `DynamicRegistries.registerSynced` 时写入影子类的注册表 key
    （`class_7782.field_48771` / `class_7655.field_48709`；影子静态字段同时存在 ShadowMemory 访问器与真实静态字段，
    两者都读并合并）；对每个 `ns:path` 注册表扫描 `data/<ns>/<path>/...`。实测 fish-of-thieves 的 11 个自定义注册表
    被正确发现（`minecraft:pondie_variant` 等 10 个变体注册表 + `minecraft:fish_plaque_interaction`）。
  - 条目 id 通过既有 `NativeBridge.regAddRuntimeRegistryEntry(registry, entry)` 追加到运行时注册表表；原版条目顺序不变，
    模组条目按注册表/字典序追加（与 Update Tags 的 id 空间同源）。
- **模组标签**：扫描 `data/<tag-ns>/tags/<registry-folder>/<tag-path>.json`，按最长目录前缀映射到注册表 key
  （6 个静态注册表 + 23 个同步动态注册表 + 自定义同步注册表），解析 `values`（字符串 / `{"id","required"}`）与
  `replace`，同一 tag 跨来源合并（`replace=true` 覆盖，否则并集，保持出现顺序），通过
  `NativeBridge.regAddRuntimeTag(registry, tag, values[], replace)` 登记；共登记 676 个模组标签（fish 场景）。

### Registry Data（native：`config_state.cpp` + `registry_runtime.cpp`）

- 23 个原版同步动态注册表：沿用既有合并逻辑（原版条目在前，运行时条目追加在后；core 路径 ID-only）。
- 新增：对**不在 23 个原版列表中的运行时注册表**（自定义同步动态注册表）追加独立 Registry Data 帧
  （`mc_reg_runtime_extra_registry_count/key`，按 key 排序；entry 只发 ID，Has Data=0）。
- 非 core 路径（`--known-packs none`）仍使用原版 full-NBT 帧，不追加自定义注册表帧（文档化边界：无 core 包客户端
  需完整 NBT，本实现不伪造模组条目 NBT）。

### Update Tags（native：`native/src/net/tags_runtime.cpp`，新增）

1. 解析 `tags_data` 的预序列化原版帧（core / minimal）：得到原版注册表顺序与各 registry 的 `tag -> entry id`。
2. 为涉及模组标签的注册表建立 name→wire id 表：
   - 原版同步动态注册表：生成表（0..N-1）+ 运行时条目（N..）；
   - 自定义同步动态注册表：运行时条目（0..）；
   - 静态注册表：`block` / `entity_type` / `fluid` / `game_event` / `point_of_interest_type` 用新生成器
     `tools/codegen/gen-registry-names.py` 产出的 `registry_names.gen.{h,cpp}`（客户端静态 id 顺序；block 1166、
     entity_type 157、fluid 5、game_event 60、POI 21）；`item` 用既有 `furnace_item_name_by_id`（0..1504）。
3. 解析模组 tag values：
   - `"ns:path"` → name→id；查不到（典型：静态注册表里的模组条目——客户端静态 id 由 Fabric registry sync 决定，本
     运行时未实现该载荷）跳过并计数；
   - `"#ns:tag"` → 先查模组 tag（递归展开，防环，深度 ≤12）；否则查原版帧里的同名 tag（其 id 列表生成期已展开）；
     都查不到则跳过并计数；
   - `replace=true` 覆盖同名 tag；否则与已有 tag（原版或先前模组 tag）合并去重，原版条目在前。
4. 重新序列化完整 Update Tags 帧（原版注册表顺序在前，自定义注册表按 key 追加）；按 `client_has_core` 缓存，
   无模组标签时回退原版预序列化帧（字节不变）。

### JNI / Java 桥

- `NativeBridge`：`regAddRuntimeTag(registry, tag, String[] entries, replace)`、`regRuntimeTagCount()`、
  `regRuntimeExtraRegistryCount()`；`jvm_host.cpp` 对应 JNI 实现。
- `RealShadowRuntime.isDynamicRegistry` 补全为 23 个同步动态注册表（原为 12 个）。

## 实测证据（5 目标 heavy join；新增检查 `content.registry_mod_dynamic_sync`、`content.update_tags_mod_tag_sync`）

| 目标 | Registry Data | Update Tags | 关键断言 |
|---|---|---|---|
| **big-globe**（137.4s，全绿） | 23 帧 / 428 条目（371 原版 + 57 模组：53 biome + 4 dimension_type） | 1 帧 52,126 B（原版 29,653 B）；bigglobe 命名空间 token | `bigglobe:ashen_wastes` ∈ worldgen/biome；`bigglobe:end` ∈ dimension_type；tag `bigglobe:beach` → 条目 `bigglobe:beach`(wire 66)、`bigglobe:overgrown_beach`(wire 96) 的 wire id 与 Registry Data 顺序一致 |
| **fish-of-thieves**（202.4s，全绿） | 34 帧 / 439 条目（371 + 68）：4 个进原版动态注册表（`fishofthieves:tropical_island` biome、`coconut`/`mango` damage_type、`day` timeline）+ 64 个进 11 个自定义注册表（10 变体 ×6 + plaque interaction ×4） | 1 帧 47,540 B；fishofthieves token | `minecraft:pondie_variant` 条目 `fishofthieves:bright`；`minecraft:fish_plaque_interaction` 条目 `fishofthieves:alexsmobs/cosmic_cod`；tag `fishofthieves:always_drop_leeches` → `minecraft:mangrove_swamp`(wire 31)；`fishofthieves:is_mango` → `fishofthieves:mango`(wire 51) |
| **the-graveyard-fabric**（125.0s，全绿） | 23 帧 / 372 条目（371 + 1：`graveyard:incarnated_evil` jukebox_song） | 1 帧 47,857 B；graveyard token | tag `graveyard:has_structure/altar` → `minecraft:snowy_plains`(46)、`minecraft:ice_spikes`(26)；`graveyard:acolyte_spawns` 的嵌套 `#minecraft:is_overworld` 展开为 10+ 原版主世界 biome id（33,11,22,9,6,13,35,12,29,58…） |
| **artifacts**（114.0s，全绿） | 23 帧 / 371 条目（无数据包动态条目——该模组不注册动态内容；检查记 N/A） | 1 帧 47,064 B；artifacts token | tag `artifacts:is_hot_floor` → `minecraft:hot_floor`(wire 20) |
| **friends-and-foes**（104.8s，全绿） | 23 帧 / 372 条目（371 + 1：`friendsandfoes:around_the_corner` jukebox_song） | 1 帧 46,613 B；friendsandfoes token | tag `friendsandfoes:collections/snowy` 展开嵌套模组 tag `#friendsandfoes:collections/snowy_{forest,mountains,plains}` → `minecraft:snowy_taiga`(48)、`grove`(25)、`snowy_slopes`(47)、`snowy_plains`(46) |

宿主日志 `[registry-sync] done: ...`（例：fish `sources=58 dynamic_registries=34 extra_runtime_registries=11 entries_added=68 tags=676 custom_synced=[minecraft:ancientscale_variant,...]`）。

## 回归

- 5 目标 heavy join：`failed_checks=[]`（big-globe / fish-of-thieves / artifacts / friends-and-foes 全绿；graveyard 见第 40 轮）。
  此前恒失败的 `content.registry_data_has_mod_namespace_entries` 与 `content.update_tags_has_mod_namespace` 在
  big-globe/fish/graveyard/friends-and-foes 上 PASS，artifacts 的 Registry Data 检查按 N/A 处理（无动态条目数据）。
- friends-and-foes TARGETS 修正：`copper_golem` 在 F&F 5.0.7 / 1.21.11 未注册（`/mod-content` 的 12 个 entity_type
  为 barnacle/crab/glare/iceologer/illusioner/ice_chunk/mauler/moobloom/penguin/rascal/tuff_golem/wildfire），
  探针改测 `friendsandfoes:moobloom` 与 `friendsandfoes:penguin_spawn_egg`；此前 F&F 的 6 项失败由此而来（与同步无关）。
- 自测：`CommandExecutionSelfTest` 503/503（第 40 轮新增 2 项）、`CommandSelfTest` 35/35、`TabTrim` 12/12、
  `PermissionSelfTest` 54/54（最终回归批次完成后复跑）。
- generated 产物：`python tools/codegen/gen-registry-names.py --check` 与磁盘一致。

## 边界与未覆盖（如实）

- **静态注册表里的模组条目**：block/item/entity_type/fluid/game_event/POI 的模组条目在 Update Tags 中按"客户端静态
  id"寻址；真实 Fabric 客户端由 fabric-registry-sync 的 id 映射决定，本运行时未实现 `fabric:registry_sync` 自定义载荷，
  因此这些条目在 Update Tags 里被跳过并计数（`skipped_entries`）；静态注册表里只含原版条目的模组 tag 正常合并
  （如 `artifacts:is_hot_floor`、`minecraft:...` 覆盖）。
- **不发送非网络注册表的标签**：`worldgen/structure`、`worldgen/configured_feature`、`bigglobe:bigglobe_custom_classes`
  等非同步注册表标签跳过（`mod_tag_registries` 仅含网络注册表）；无 core 包路径不追加载模组 Registry Data 条目。
- **数据条目形式**：只按 ID 发送（core 路径），不解析/校验条目 JSON 内容（biome 气候、dimension_type 等仍由客户端
  core 包/模组 jar 自带数据提供）；`worldgen/noise`、`worldgen/density_function` 不属于 23 个网络同步注册表，未加入。
- **自定义注册表 key 命名空间**：fish 的变体注册表由 `Identifier.withDefaultNamespace` 创建，实际 key 为
  `minecraft:pondie_variant` 等（不是 `fishofthieves:`）；Registry Data/Update Tags 按真实 key 发送。
- **标签展开**只处理 `values` 字符串/`{id, required}` 与嵌套 `#tag`；`required=false` 的缺失项与未知项同口径跳过计数；
  不处理标签替换顺序以外的数据包覆盖优先级细节。
- 真实图形客户端不参与验证；以配置阶段 0x07/0x0D 帧解析、条目顺序推导出的 wire id、host 日志为证据。
