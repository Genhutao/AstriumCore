# 玩法/兼容第五轮（2026-12-16）：动态世界生成 P0、容器第二轮、命令 60→62、流体/火、重型内容/命令桥与进服

承接 `2026-12-16-gameplay-round4.md`。本轮（第 3 轮）从"玩法仍有大缺口 + 重型仅 init"推进到：
动态世界生成 P0 落地、容器 GUI/酿造第一版、命令 60→62、流体/火补齐、重型模组**真实命令派发 + Java 注册表内容 + 进服**实测。

## 1. 动态世界生成 P0（task-196，`2026-12-16-worldgen-p0.md`）

- 新增 `native/src/world/worldgen.{h,cpp}`：确定性 value-noise/fBm 高度（海平面 63，clamp -60..150）+
  基岩渐变 + 石/矿簇（coal/iron/copper）+ 3D 双噪声隧道洞穴（保护表层/底部）+ 表层（草+泥土/沙滩/
  海洋沙砾）+ 水 + 橡树（forest 3%/hills 0.8%/plains 0.4%，不出区块）+ 6 群系（ocean/deep_ocean/beach/
  plains/forest/windswept_hills，wire id 从 tags_data 反查）。
- 接入：`store.cpp` 缺失区块先 decode 存档（含全 air 存档块）再生成（绝不覆盖存档）；生成块
  `flat_completion=none` 不标脏；`snapshot_light_chunk` 对缺失邻区 transient 生成消光照接缝；
  `chunk_packet.cpp` 生成块 0x2C 写真实 24×64 biome cells（约 30 行钩子，存档/空区块路径不变）。
- 默认策略：**非-flat 真实存档默认开启**（`MCCHAJIAN_WORLDGEN=0` 关、`=1` 强开；seed=env >
  level.dat `WorldGenSettings.seed` > 常量）；**flat 世界永不生成**（`flat_preset.data_version!=0` 或
  level.dat overworld `generator.type=="minecraft:flat"`，含 features=1 变体）；仅 overworld。
- 实测（`worldgen_probe.py` **59/59 PASS**，lead 独立复跑 59/59）：52 生成块 13,312 列基岩/水/表层/
  下 3 层/底部保护；群系计数 {beach 2584, deep_ocean 512, forest 2977, ocean 2811, plains 3697, hills 731}；
  洞穴 14/14 块、矿 2212/1397/888、树 7/14 块 49 干 514 叶；确定性（跨 store/装载顺序 raw 摘要全等）；
  0x2C 解码 blocks/biomes/heightmaps 与 store 全等、光照 sky 15/深地 0/block 0；存档块 raw+0x2C 与
  flat 基线逐字节相同、region md5 不变；bot 进服 7×7=49 块（16 存档 + 33 生成，biomes 与 worldgen
  cells 全等、覆盖 beach/forest/ocean/hills）；flat fixture 默认/WORLDGEN=1 均 MISSING 且 flat 补全保留。
- 回归：worldsim_probe 21/21、worldsim_p0_verify 13/13、flat_chunk_completion 3 段、functional op 41/41、
  saved_light_invalidation/sparse_saved_light/light_directional/light_halo 全 PASS。
- 诚实边界：非 vanilla 逐 seed 复刻；无结构/气候/其余 59 群系/下界末地；洞穴/矿/树为最小规则；水为静态
  水源；生成块只在内存不主动写回；群系 4×4×4 cell 取中心列、无 3D 混合；未做真机 GUI（协议 bot）。

## 2. 容器第二轮：hopper/dispenser GUI + 酿造台（task-193，`2026-12-16-containers-round2.md`）

- **hopper（menu 16, 5+36=41 槽）/ dispenser·dropper（menu 6, 9+36=45 槽）真实窗口**：开窗/标题/
  槽位映射（容器槽 0..N-1 + 玩家槽）、pickup/place/quick_move/swap、关开持久化、事务防复制、受电暂停→
  解除后 tick 同步、GUI 改槽后 tick 继续合并、重启持久化、生存破坏掉落内容物；`container_slots.h`
  保留 LF 并扩展 `MenuKind::hopper/dispenser`。
- **酿造台**：`Kind::brewing_stand`（3 槽 0 bottle/1 ingredient/2 fuel、BrewTime/Fuel、NBT 持久化、
  tick、C API `mc_brewing_state/mc_brewing_potion`）；`world/brewing_rules.{h,cpp}` 配方：water→awkward→
  healing/regeneration/strength/swiftness/poison；红石/萤石/发酵蛛眼/火药/龙息；耗尽/充能/中途取消/
  重启续酿/破坏移除 BE；破坏掉落方块物品。
- 实测：`container_round2_probe.py` **48/48 PASS**（ctypes 23 项酿造 + 协议 bot 25 项 GUI）；回归
  container_hopper_probe 24/24、redstone r2/r3、functional op/nonop、mob、furnace 既有探针。
- 诚实边界：酿造台**未接 GUI**（vanilla BrewingStandMenu 5 槽与本轮 3 槽模型不同，接窗会错位）；
  20gt/次为任务约定（vanilla 400gt）；药水 `potion_contents` 组件不随破块掉落/拾取往返；creative 破坏
  容器不掉内容物；关窗 cursor 物品沿袭既有清空（防复制不返还）；未做附魔台/铁砧/切石机/锻造台。

## 3. 命令第五轮：60 → 62（task-194，`2026-12-16-commands-round5.md`）

- **`/stopsound`**（0x75）：真源链 `build/tmp/play_keepalive/ids_result.txt:120`（DumpIds 对 Paper
  1.21.11 GameProtocols）+ 反编译 `GamePacketTypes.java:120`/`ClientboundStopSoundPacket#write`；
  payload flags(1=source,2=sound)+可选 VarInt(source)+可选 Identifier；语法 `<targets> [* <sound> |
  <source> [<sound>]]`，权限 `minecraft.command.stopsound`，sound 按 `Identifier.parse` 校验（不查注册表）。
- **`/particle`**（0x2E）：`ids_result.txt:49` + `ClientboundLevelParticlesPacket#write` +
  `ParticleTypes.STREAM_CODEC`（registry VarInt id 无 +1；SimpleParticleType 无 options）；完整 vanilla
  语法 `<name> [<pos>] [<delta> <speed> <count> [force|normal] [<viewers>]]`；97 简单粒子真实编码，
  18 带参类型明确拒绝；`~`/`~n` 位置；`^ ^ ^` 明确报错。
- `/playsound` 声音表 10→**1838**（与 `sound_ids.tsv` 1838/1838 逐行相等）；`ParticleRegistryIds` 真实使用。
- 实测：`CommandExecutionSelfTest` **280/280 PASS**（+35）；`command_probe` **466/466 PASS**（+44：0x75/0x2E
  严格解包、仅目标收包、非 OP 拒绝、补全；lead 独立复跑自测 280/280、result.json pass=true 466/0）；
  `verify-gap` PASS（FAIL=0；allowlist +3：Stopsound/Particle aliases、heavy-content 的
  `registryGetTagOrEmpty`）。
- 剩余 21 个未实现（真源/接口阻塞，文档逐条列证据）：attribute、data、datapack、debug、fillbiome、
  forceload、function、jfr、loot、perf、place、publish、recipe、return、schedule、setidletimeout、
  setworldspawn、spectate、tick、timings、transfer。

## 4. 流体/火第二轮（`2026-12-16-fluids-round2.md`，commit `6fdbcbe`）

- 岩浆-水反应：岩浆源邻水→黑曜石；流动岩浆邻水→圆石；岩浆下方 soul_soil+邻 blue_ice→玄武岩；
  岩浆从上方流入水→石头；新流动岩浆邻水硬化；隔墙/无接触不反应。草遮光 fade（sky_bright<9→泥土）。
- `fluids_round2_probe` **12/12 PASS**；worldsim_probe/p0_verify/review3/functional 回归全过。

## 5. 重型模组：真实内容/命令桥 + 进服第二轮 + 初始化第六/七轮

### 5.1 内容/命令桥（task-183，`2026-12-15-heavy-content-round3/4.md`，commit `9ce09db`）
- `ModContentBridge`：真实派发 Fabric `CommandRegistrationCallback.EVENT`（真实 ArrayBackedEvent）→
  Brigadier dispatcher → `SimpleCommandMap`（0x10 命令树 + 命令执行）；`/mod-content [kind]` 列举
  Java 注册表真实登记内容；`/setblock|give|summon` 三态回执（Java 已注册但世界层仅原版 / 未注册
  Unknown / 原版不变）；`CommandSourceStack.sendSuccess→Bukkit sender→system_chat`、权限/等级播种。
- `RealShadowRuntime/Semantics`：Registry 默认方法真实读写、内容索引、Holder/Item/Block/BlockItem/
  ItemStack/TagKey/SoundEvent/FeatureFlagSet/DataComponentType 语义、`EnvironmentAttribute` 15 方法真
  语义（thermoo init 成功）、SoundEvent plain+slot、TagKey plain+slot、DispenserBlock 协同等。
- **实测（heavyjoin round2，`2026-12-16-heavy-join.md` §9；lead 独立复跑 roguelikedungeons ✅）**：
  7/7 进服、6/7 根 init；bridge ok 3（graveyard/roadweaver/roguelike）、incomplete 3（streams/prefab/
  decocraft）、root_failed 1（friends）；**content_state：usable 1（roguelike）/ java_only 5**。
  - `/roguelike config reload` → **`Configurations reloaded`**（真实 handler）；0x10 `roguelike=True`。
  - graveyard：`chronicle/horde` 进命令树；`/horde trigger` → `Spawned a graveyard horde.` + 已知
    ServerLevel NPE；`/chronicle reset` → 明确 `Command failed: … ServerPlayer#level()`；`/mod-content`
    554 条（block 167/item 219/entity 19/sound 87…）；blocks/items/entities 6/6 java-only。
  - roadweaver：`/roadweaver mapaccess info` 真实 handler；streams：`/streams reflow cancel` →
    `No reflow is running.`；prefab `/mod-content` 150、decocraft 39；friends 进服但根 FAILED
    （registry-sync `tracked_data_handler`/`VarInt#getByteSize`）。
  - **世界层模组方块/物品/实体真可用 = 0**（C++ 方块 1166/29671、物品 1505、mob 157、命令 83 仍原版
    静态表；0x07 23 帧/371 条仅 minecraft、0x0D 613 仅原版、0x10 无 mod 令牌 → 仅 0x10 已含 mod 命令）。
  - 根因/下一轮：native 动态注册表 → 0x07/0x0D/0x08/0x01；streams block/decocraft ModuleBlocks/
    prefab item id 动态注册未执行；friends VarInt；ServerPlayer/ServerLevel 壳与翻译表。

### 5.2 初始化第六/七轮（worldsim + lead，`2026-12-16-heavy-init-round6.md`、`2026-12-15-mixin-unique-fire.md`）
- worldsim：单参 `(int)/(long)` 真实 ctor 通用修复、`StringRepresentable.keys`、`LerpFunction`、
  `Consumable$Builder`、`RegistryFixedCodec` 实现 Codec、`commonFields` 真 DFU P1、`AttributeType`、
  `SoundEvent`、`CustomData`、`ItemAttributeModifiers`、`BlockPos.ZERO` 等（curated 822→866）。
- lead：`Registries.*` 140 ResourceKey 种子（`registries_fields.tsv`）、`EquipmentAssets` 接口内联
  ResourceKey/Map 常量（ROOT_ID/LEATHER…，解锁 frostiful FArmorMaterials）、`DispenserBlock` Map 播种 +
  registerBehavior、`TagKey.create` plain+slot 同步、`staticSeedsLoaded` 实例级修复（named loader 不再
  抢占导致种子全失效）、`rewriteDispenserBlock` 置空、`tagKeyCreate` plain 双写。
- 效果：`fabric-convention-tags-v1` 解锁；fish 越过 SoundEvent/Consumable/CustomData/Dispenser/TagKey，
  新阻断 FireBlockHooks/@Unique；thermoo 双入口 init 成功，frostiful 越过 EnvironmentAttribute/
  EquipmentAssets，新阻断 `ArmorType#getDurability(I)`（C++ dispatch 未实现）与 netty-buffer 缺类。
- **@Unique/FireBlockMixin**：worldsim 完成设计/可行性调查并落盘 `2026-12-15-mixin-unique-fire.md`
  （关键：仅改 mixin 层不够，`FireBlockHooks` 跨 classloader 不可实现；推荐在 `AccessorSupport`
  定向改写 Fabric `FlammableBlockRegistryImpl` 的 `instanceof/checkcast/invokeinterface` 到
  `class_2358` + target 合并 `@Unique` 字段/方法/ctor 注入/HEAD CallbackInfoReturnable；逐文件清单已列）。
  **本轮未实现**，fish/farmers 仍卡 `Not a hookable fire block`（下一轮 ~15-20 分钟可照单实现）。
- 全量 strict（round6b）：95 loaded / 73 init / 22 failed、根 init 8/19、mixin 193；round7d 规则后
  全量最终数字见 `heavy-init-round6.md`/本轮提交 evidence。

## 6. 仍未完成（下一轮起点）

1. **@Unique/FireBlockMixin**（`2026-12-15-mixin-unique-fire.md` 照单实现）→ farmers + fish 根 init；
   frostiful `ArmorType#getDurability` 等下一层；cc-tweaked `EnumProperty#create`、oh-biomes
   `BlockPredicate#matchesTag`、artifacts `NoSuchElementException`、moderner registry-sync、big-globe。
2. **重型内容进入世界层**：native 动态方块/物品/实体表 + 0x07/0x0D/0x08/0x01 出口；或明确"Java 注册、
   世界层仅原版"边界；streams/decocraft/prefab 动态注册；friends VarInt；ServerPlayer/ServerLevel。
3. **维度**：下界/末地（Join Game 维度列表/每维度 store/传送门/维度类型）。
4. **容器其余**：酿造台 GUI（vanilla 5 槽模型）、附魔台、铁砧、切石机、锻造台；工作台/熔炉窗口细化；
   dispenser 特殊行为（桶/打火石/骨粉/TNT 等）；双箱/比较器读 hopper 端到端。
5. **命令剩余 21 个**；mixin named refmap；红石事件/剩余 analog（target/lightning_rod/composter/
   cauldron/lectern/jukebox）；mob 寻路/投射物/刷怪深度。
