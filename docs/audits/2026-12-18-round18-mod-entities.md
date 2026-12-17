# 第 18 轮审计：世界层模组实体 `/summon`（运行时 mob 类型表）

日期：2026-12-18
基线：`0e5f74c`（第 17 轮：模组物品 `/give` 打通；`artifacts:mimic` 实体仍 `java_only`）。
目标：让模组注册的 `minecraft:entity_type` 能被 `/summon` 真实生成进 C++ 生物子系统并通过网络下发 `Add Entity`。

## 结果

| 检查 | fish-of-thieves | artifacts |
|---|---|---|
| `content.mod_entities_visible` | PASS（2/2：`pondie`、`devilfish`） | PASS（1/1：`mimic`） |
| `content.mod_entities_recognized` | PASS | PASS |
| `content.mod_entities_add_entity_matched`（新） | PASS | PASS |
| `content.mod_entities_runtime_type_id`（新，type ≥ 157） | PASS | PASS |
| 方块 / 物品全部检查 | PASS（`mod_blocks_*`、`mod_items_*`） | PASS（`mod_items_*`；无方块） |

- `fish-of-thieves` join：`JOIN_OK; root init; content_state=world_command_only`，**方块 + 物品 + 实体 + 命令**全部可用；
  仅剩两项静态注册表/协议边界（`content.registry_data_has_mod_namespace_entries`、
  `content.update_tags_has_mod_namespace`）。
- `artifacts` join：`JOIN_OK`，`artifacts:mimic` 真实生成；仅剩上述两项静态注册表边界 + `mod_items_*` 全 PASS。
- 全量严格屏幕（新宿主 `heavy-r5/final` = heavy-r7 构建 + `build/fabric-r12z`）：
  `initialized=95 failed=0`，`strict root-init=19/19`，`exit=0`（`build/tmp/lead15/screen-r12z-h3.log`）。

## 实测证据

- **artifacts**（`build/heavy-join/artifacts/`）：
  - `/summon artifacts:mimic 22 100 18` → 回复
    `Summoned new artifacts:mimic at 22.0, 100.0, 18.0 (network entity id 7)`；
  - `Add Entity(0x01)`：`id=7, type=157, pos≈(22.03, 99.92, 18.05)`（运行时 type id 157 = 原版 157 个类型之后第一个）；
  - host 日志：`play mob SPAWN: wire=7 type=157 pos=(22.03,99.92,18.05) hp=20.0 -> Add Entity(0x1,type=157)`；
  - 重连后：`play mobs: initial snapshot for player=2 mobs=3 -> sent`（运行时生物随进程快照下发）。
- **fish-of-thieves**（`build/heavy-join/fish-of-thieves/`）：
  - `fishofthieves:pondie` → `network entity id 7`，`Add Entity type=158`；
  - `fishofthieves:devilfish` → `network entity id 9`，`Add Entity type=163`；
  - 多运行时类型按 `minecraft:entity_type` 注册内容 id 字典序稳定分配（`157..163`），与物品运行时 id 同构；
  - 重连：`mobs: initial snapshot for player=2 mobs=6 -> sent`；方块（`/setblock`）与物品（`/give`/wire/存档/重连）检查同时保持 PASS。

## 实现

1. **native 运行时 mob 类型表**（[mobs.h](../native/src/world/mobs.h) / [mobs.cpp](../native/src/world/mobs.cpp)）：
   - `mc_mobs_register_runtime_type(name, width, height, max_health, hostile)`：登记带命名空间的模组实体 id
     （`ns:path`），network entity_type id 从原版 157 项（0..156）之后分配（`157 + 序号`）；幂等；参数非法/
     超 4096 项拒绝。`std::deque` 保证 `Mob::def` 指针与 `def.name` 字符串稳定；mutex 保护并发登记/查找。
   - `mc_mobs_summon`（`summon_impl`）：先查原版 157 类型表，未命中再查运行时表（完整 `ns:path`）。
   - `mc_mobs_type_by_id`：先原版后运行时；`acceptor.cpp` 的受伤音效/显示名两处改为调用它。
   - `mc_mobs_init` **不清空**运行时类型（Java 在 JVM 启动阶段的 mod init 中先登记，`mc_mobs_init` 在其后运行）。
2. **JNI**（[jvm_host.cpp](../native/src/host/jvm_host.cpp)）：新增 `regRegisterRuntimeMobType(String,float,float,float,int)I`
   → 返回分配的 network type id；绑定进 `NativeBridge` 方法表。
3. **`NativeBridge.regRegisterRuntimeMobType`**（[NativeBridge.java](../java/rt/src/com/mcchajian/rt/NativeBridge.java)）。
4. **`RealShadowRuntime`**（[RealShadowRuntime.java](../java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java)）：
   - `recordContent` 在 `entity_type` 内容登记时 `mirrorEntityTypeToWorldLayer(id)`（与方块镜像同构），
     默认参数 0.6×1.8、20 HP、被动（诚实默认值，见边界）；
   - `RUNTIME_ENTITY_TYPE_ID` + `runtimeEntityTypeId(id)` / `runtimeEntityTypeCount()`；
   - `worldBoundary()` 实体分支：已镜像 → `world-layer-available: /summon spawns it as a runtime mob type
     (network entity_type id N; default hitbox/health/passive; mod AI/drops/trades not implemented; ...)`；
     未镜像 → `java-registry-only: not mirrored into the C++ runtime mob type table`。
5. **`SummonCommand`**（[SummonCommand.java](../java/rt/src/com/mcchajian/rt/command/builtin/SummonCommand.java)）：
   非 `minecraft:` 命名空间走 Java 注册表（`contentFind("minecraft:entity_type", id)`）+ 运行时 type id 检查，
   调 `NativeBridge.worldSummon(id, x, y, z)`，回复 `Summoned new ns:path ... (network entity id N)`；
   原版实体路径不变。
6. **`ModContentBridge.BoundaryCommand`**：`summon` 在 `runtimeEntityTypeId(modId) > 0` 时放行给原版执行器
   （与 `setblock` 运行时方块、`give` 运行时物品同构）。
7. **`heavy_join_probe.py`**：4e 记录 `add_entity_type` / `runtime_type_ok`；新增两项检查
   `content.mod_entities_add_entity_matched`、`content.mod_entities_runtime_type_id`（type ≥ 157）；
   fish 目标加入 `fishofthieves:pondie` / `fishofthieves:devilfish` 两个实体。

## 回归

| 探针 / 自测 | 结果 |
|---|---|
| 全量严格屏幕（heavy-r7 宿主 + r12z） | `initialized=95 failed=0`，`strict root-init=19/19`，exit=0 |
| `mob_probe`（网络级：summon/Add Entity/AI/攻击/掉落） | `pass=True`，`failed=[]`（join / time_midnight / summon_feedback / add_entity_zombie / ai_chase_move / player_attack_hurt_event / player_attack_kill_remove / mob_drop_item_entity / summon_second / mob_attack_player / natural_spawn_hostile / summon_unknown_type_error / summon_unloaded_chunk_error 全 true；`build/mob-r18/mob_probe.json`） |
| `redstone_round3_probe`（标准 rel 新 DLL） | **44/44 PASS** |
| `fluids_round2_probe`（标准 rel 新 DLL） | **12/12 PASS** |
| `functional_probe --mode op` / `--mode nonop` | pass=True（41/41、32/32，`failed=[]`） |
| `artifacts` / `fish-of-thieves` / `big-globe` join | `JOIN_OK`，`world_command_only`，`host.clean_exit` PASS；三目标 `mod_items_*` 全 PASS，fish/artifacts `mod_entities_*` 全 PASS |

## 复现

```
# native（含运行时 mob 类型表；重宿主匹配 r12z 分派表）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900 \
  -ShadowDispatchTableDir <repo>/build/fabric-r12z/cpp -ShadowDispatchBuildDir build/lite-host/heavy-r7
# 产出 build/lite-host/heavy-r7/final（本轮已复制到 heavy-r5/final）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
# join 实测
python -B tools/server-bench/heavy_join_probe.py --slug artifacts \
  --shadow build/fabric-r12z/classes-real-intermediary --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```

## 边界与未覆盖（如实）

- **运行时实体能力边界**：默认 0.6×1.8 碰撞箱 / 20 HP / 被动游荡；**没有模组 AI、掉落表、交易、繁殖、
  特殊碰撞/骑乘/弹射物**（例如 `artifacts:mimic` 的伪装/攻击行为未实现）。实体只存活于进程内 mob 表：
  同进程断线重连可经 `mobs: initial snapshot` 恢复，但**不写存档、重启后消失**。
- 客户端静态 `entity_type` 注册表由 core pack 固定（原版 157 项）；运行时 id ≥157 需要客户端注册表同步
  （与模组方块/物品相同边界；本探针按服务端 `Add Entity` 包体核对）。
- 两项静态注册表边界仍未解决：`config Registry Data` 无 mod 命名空间、`Update Tags` 仅原版。
- 19 个原版命令占位、模组方块物品手持放置、模组物品组件/容器事务等仍待做（见第 15/17 轮审计）。
