# 第 51 轮（B3-5）审计：模组实体真实属性——血量/近战伤害来自 Fabric DefaultAttributes

日期：2026-12-19
基线：`6facb64`（B3-4 模组配方入合成/熔炼 + 模组物品进容器事务）。本轮补齐缺口 A11 的
前半：**模组实体血量恒 20 HP、近战伤害恒 3.0**（`RealShadowRuntime` 注释明确"未读取模组
`createAttributes` 的 MAX_HEALTH"）。现状盘点：
- 模组通过 Fabric API `FabricDefaultAttributeRegistry.register(EntityType, AttributeSupplier.Builder)`
  注册属性；其实现（fabric-object-builder-api-v1 21.1.41）把 `AttributeSupplier` 写入
  `net.minecraft.class_5135`（`DefaultAttributes`）的静态注册表 `field_23730`；
  `DefaultAttributesAccessor` mixin 已应用（`DefaultAttributesMixin` 因 `@Inject("<clinit>")`
  仍跳过，但**写入/读取注册表**不依赖该 mixin）。
- 实体类型注册时（`RealShadowRuntime.recordContent` → `mirrorEntityTypeToWorldLayer`）属性往往
  尚未登记，因此不能在注册瞬间读；必须在全部模组 `initialize` 之后的收尾阶段回填。

## 1. 实现
- **Java `RealShadowRuntime`**：
  - `mirrorEntityAttributesIntoWorldLayer()`（由 `ModContentBridge.onModsInitialized()` 在
    `mirrorBlockStatesIntoWorldLayer()` 之后调用，早于 native `mc_mobs_load`）：
    对每个模组 `entity_type` 调 `class_5135.method_26873(EntityType)` 取 `AttributeSupplier`，
    遍历 `field_23713`（holder → `class_1324` AttributeInstance），按属性描述 id
    （`attribute.name.max_health` / `attack_damage` / `movement_speed`，从 `class_1320.field_23699`
    读取，退化用 `holder.method_55840()`）取 `field_23704` base value；经新 JNI
    `NativeBridge.regRegisterRuntimeMobAttributes(id, maxHealth, attackDamage)` 回填 C++ 运行时
    生物类型表；movement_speed 仅记日志（native 追击速度仍固定）。
  - 新增 `RUNTIME_ENTITY_ATTRS` / `RUNTIME_ENTITY_HITBOX`；`/mod-content` 的实体
    `worldBoundary()` 文案改为显示真实 `max_health=... attack_damage=...`（无属性条目显示默认
    20/3 并注明）与碰撞箱，并修正过时描述（AI/loot/persistence 已实现；自定义 goal/装备/交易/
    繁殖/自然刷怪未实现）。
  - 日志：`[mod] entity attributes mirrored entities=N updated=M samples=[id:hp=..,atk=..,spd=..]`。
- **native**：
  - `mobs.h/.cpp`：`RuntimeMobType.attack_damage`（默认 3.0）；`Mob.attack_damage`（生成/读档时由
    `runtime_attack_damage_for(def)` 填入；原版类型返回 3.0，保持既有行为）；近战事件
    `ev.damage` 改取 `m.attack_damage`（不再恒 `kAttackDamageMilli=3000`）。
  - 新函数 `mc_mobs_set_runtime_type_attributes(name, max_health, attack_damage)`：校验范围
    （hp ∈ [1,1024]，atk ∈ [0,2048]，有限值），更新已登记类型的 `def.max_health` 与
    `attack_damage`；后续 `/summon` 用真实血量、`mc_mobs_load` 用真实 max_health 夹取恢复血量。
  - `jvm_host.cpp`：JNI `regRegisterRuntimeMobAttributes (Ljava/lang/String;FF)I`（返回 1/0）。
  - `max_health` 沿用既有 `regRegisterRuntimeMobType(...20.0f...)` 初值，收尾 setter 覆盖；
    不改变既有桥导出签名（新增一个导出，ABI 兼容）。
- **探针 `heavy_join_probe`**：
  - `/mod-content` 断言：graveyard 的 `ghoul` = 20 HP / 4.0 atk、`ghouling` = 50 / 6.5、
    `lich` = 400 / 30.0（均来自 DefaultAttributes，经 native 表回填后反映在边界文案）；
  - 近战伤害：解析 `play mob melee IGNORED ... dmg=`，断言 ghoul 攻击事件 `dmg=4.0`（原 3.0）；
  - 真实血量（in-world）：召唤 `graveyard:ghouling`（50 HP），钻石剑 7 伤害连击——7 下
    （49）不足、第 8 下（56）击杀；断言 `removed && hits >= 7`（旧 20 HP 固定值 3 下即死）；
  - 原有 ghoul 3 击（20 HP）与掉落实测保留；`kills` 记录 `hits`。

## 2. 实测（heavy-r33）
- `the-graveyard-fabric`：`JOIN_OK, failed_checks=[]`（154.2 s）——
  - `content.mod_entities_real_attributes=True`（ghoul 20/4.0、ghouling 50/6.5、lich 400/30.0）；
  - `kills=[hits 3,3,3]`（ghoul 20 HP + 7 伤害剑）；`ai.attack_damages=[4.0]`；
  - `attr_hp_probe={'mob':'graveyard:ghouling','removed':True,'hits':8,'expected_hp':50}` →
    `entity_real_hp_from_hits=True`、`entity_real_attack_damage=True`；
  - 召唤/AI 追击/近战/掉落表/拾取/持久化等既有 checks 全部通过。
- 属性回填日志样例（host.log）：
  `entities=19 updated=18 samples=[graveyard:acolyte:hp=24.0,atk=5.0,spd=0.35, graveyard:crow:hp=6.0,atk=3.0,spd=0.2, graveyard:ghoul:hp=20.0,atk=4.0,spd=0.175, graveyard:ghouling:hp=50.0,atk=6.5,spd=0.31, graveyard:lich:hp=400.0,atk=30.0,spd=0.25, graveyard:nameless_hanged:hp=45.0,atk=3.0,spd=0.7, graveyard:nightmare:hp=45.0,atk=10.0,spd=0.19 ...]`；
  19 个实体中 18 个有属性条目（1 个无 DefaultAttributes 注册保持默认 20/3）。
- `fish-of-thieves`：`JOIN_OK, failed_checks=[]`（220.9 s）——13 个实体类型 10 个有属性条目
  （`pondie/hp=3.0` 等；其余为无属性条目/投掷物），pondie 1 击即死、被动不追击/不近战、掉落表
  与既有断言全部通过。
- `artifacts`：`JOIN_OK, failed_checks=[]`（重跑 119.7 s，exit 0）——`artifacts:mimic` 属性
  `hp=60.0 atk=5.0 spd=0.8`；钻石剑 7 伤害 **9 击**击杀（8 击 56 < 60 ≤ 63），再次证明真实血量；
  掉落 49 个 artifact 运行时 id 等既有断言通过。
  - 首次 artifacts 跑出现 `host.clean_exit`（`exit_code=1, killed_by_probe=True`）：宿主已完成
    world save / `[mod] shutdown` 日志，但进程退出耗时超过探针 `wait_exit(2.0)` 被 kill；重跑
    干净退出（exit 0）。属关机延迟抖动（日志尾部仍有 `fabric-api SERVER_STOPPING/STOPPED`
    `listenerCount()` NoSuchMethodException 与嵌套 jar 清理 FileSystemException，均为既有
    关机日志）；探针退出等待已从 2.0 s 放宽到 5.0 s 以降低误报。
- REL：`mob_probe` **14/14**（原版动物/怪物行为不变）；`CommandExecutionSelfTest` **504/504**；
  `container_round2` **66/66**；`functional` op **41/41** / nonop **32/32**；`command_probe`
  **466/466**（`host_exit=0`）。

## 3. 边界与未覆盖（如实）
- **只读 base value**：`AttributeSupplier` 的 base 值（`field_23704`）；modifier（装备/药水/难度
  乘数）不参与；`armor`、`armor_toughness`、`knockback_resistance`、`follow_range`、
  `attack_speed`、`step_height`、`scale`、`gravity` 等属性不消费（仍固定/未建模）。
- **movement_speed 未接入**：native 追击/游荡速度仍为固定常量（0.14 / 0.06 等）；仅记录日志。
- **`attack_damage` 只影响近战事件伤害**：攻击冷却固定 20 tick、攻击距离 2.2、无远程/爆炸/特殊
  攻击；玩家仍为 creative 时近战被忽略（原版语义）。原版生物仍按 3.0（`runtime_attack_damage_for`
  查不到运行时类型返回 3.0；没有为原版 157 类读 DefaultAttributes）。
- **模组自定义 AI goal 仍未执行**：仅按 `MobCategory`（monster → 追击/近战，其余被动游荡），
  无寻路/LOS/跳跃/游泳/飞行/远程/骑乘/繁殖；自然刷怪仍只刷原版 8 类（模组实体不参与自然刷怪）。
- **装备/交易仍未实现**：实体无装备槽/掉落装备/拾取装备；无村民/商人 GUI/交易（`openMerchant`
  仍 UOE）；`entity_properties`/`enchantment` 战利品上下文仅既有子集。
- **属性只在启动收尾时读取一次**：运行期若模组/插件改属性（`/attribute` 仅支持玩家）不会回写
  运行时生物类型；`mobs.dat` 只存当前血量，重启按类型 max_health 夹取；若某次启动模组属性变化，
  已存血量按新上限夹取。
- **非 Fabric 属性注册路径**：只读 `DefaultAttributes`（Fabric API 写入）；NeoForge/Forge 式
  `EntityType.Builder` 自带 `createAttributes` 在 Fabric 闭包下不适用；1 个 graveyard 实体无
  属性条目保持默认 20 HP / 3.0 atk。
- **`/mod-content` 陈列限制**：每类最多列 24 条；实体 >24 的模组只显示前 24 条（属性回填仍
  对全部实体生效，仅诊断文案截断）。
- **`/attribute` 不支持 mob**：命令只接受玩家目标（既有边界）；本轮未扩展。
