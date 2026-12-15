# 玩法补齐第三轮（2026-12-16）：命令 48→58、红石绊线/移动活塞/陷阱箱 analog；遗留缺口清单

承接 `2026-12-15-gameplay-round2.md`（mobs/worldplay/红石/命令第二轮）与 `2026-12-15-worldsim.md` §8。
本轮目标：继续补齐"剩余原版命令"与"红石剩余项"，并以真实协议/无客户端探针实测；容器扩展、
动态世界生成、维度等本轮未动，列在 §4 下一轮清单。

## 1. 命令第三轮（task-186，`2026-12-15-commands-round3.md`）

- 实现 **48 → 58 个真实命令执行器**，新增 10 个：
  - `/bossbar`（BossRegistry KeyedBossBar + 0x09 包 add/remove/get/list/set）；
  - `/scoreboard`（objectives add/remove/list/setdisplay + players set/add/remove/get/reset/list，teams 转发）；
  - `/team`（add/remove/list/join/leave/empty/prefix/suffix/color/friendlyfire/option；探针验证 `/teammsg` 同队投递）；
  - `/damage`（`Player.damage → McEntity.damage → NativeBridge.entityDamage` 连续三次 20→16→14→13 证明实体池血量持久；cause 仅校验+回显，不伪造来源结算）；
  - `/clone`（McBlock.rawStateId/setBlockState；replace/masked；0x08 BlockUpdate 验证）；
  - `/execute`（as/at/positioned/run 子集，真实 CommandRegistry 递归；权限内层校验）；
  - `/random`（roll/value，ThreadLocalRandom 真实范围）；
  - `/locate` biome（McWorld.getBiome 真实扫描 ±64，origin key 精确命中；structure 明确不支持）；
  - `/spreadplayers`（Player.teleport 真实 0x46 + getHighestBlockYAt；同队同点）；
  - `/item`（replace entity target slot with/from entity source slot、give、clear；PlayerInventoryImpl 真实槽 + 0x14 同步）。
- **仍为 `UnimplementedCommand`（原因已更新）**：`playsound`/`stopsound`（无 0x73 音效发包通道）、
  `particle`（无粒子包接口）、`recipe`（RecipeRegistry 可查但 discoverRecipe 写路径 UOE）、
  `schedule`/`function`/`return`（无 datapack function 执行上下文）、`attribute`（无属性修饰符注册表）、
  `setworldspawn`/`fillbiome`/`forceload`/`place`/`data`/`loot`/`ride`/`spectate`/`setidletimeout`/`tick`/
  `transfer`/`debug`/`jfr`/`perf`/`publish`/`datapack`/`timings`。
- 实测：`CommandExecutionSelfTest` **218/218 PASS**（40→58 期望，新增 10 命令断言）；
  `command_probe.py` **380/380 PASS**（244 基线保留 + 136 新检查，`build/final-cmd-r3/result.json`）；
  `verify-gap.ps1` **PASS**（FAIL 0 / WARN 5 / INFO 2；allowlist +10 空别名登记）。

## 2. 红石第三轮（task-187，`2026-12-15-redstone-round3.md`）

- **绊线 tripwire + tripwire_hook**：128 态 tripwire / 12 态 hook，状态级移植（shouldConnect/calculateState/
  updateSource 同 tick 多块写回、attached/disarmed/powered、实体进入→线 powered+钩 powered+红石线 15、
  10 tick 复核、离开释放、断线临时供电+detach、拆钩/支撑掉落、disarmed 语义）；实体用
  `mc_redstone_set_entities`（玩家坐标 AABB 近似，见边界）。
- **moving_piston 中间态**：默认开启（`MCCHAJIAN_PISTON_ANIM=0` 回退旧即时结算）。扩展时 base 立即
  `piston[extended=true]`、head 位置与被推方块 dest 写 `moving_piston[facing,type]`；2 tick 后 kind=15
  落终态；收回同理（base→moving_piston→piston 收回、粘性拉回）。经既有引擎写回 + observer 广播
  （0x08 / 0x52），内建 M.PISTON.t46 与 Paper oracle watch tick=46 一致。
- **analog 源**：`trapped_chest` 复用 `mc::containers::Kind::trapped_chest`，Paper oracle 世界
  （18 项 BE）→ comparator powered=true、wire power=10，C++ `mc_be_load` 同世界逐字一致；
  探测铁轨/堆肥桶/炼药锅/标靶/避雷针仍 0（缺矿车/实体/弹射物/雷击/容器 BE 读取）。
- **事件**：不实现不伪造。调查了 bridge type 1..7 与 `mc_bridge_push_event`、Java `PlayerInteractEvent`
  存在但无 `BlockRedstoneEvent` 类；`play_redstone_toggle_block` 明确不发 EV_BLOCK2/EV_BLOCK_PLACE；
  精确接入点（新增 type 8/9 布局、C++ 生产点、store/main 暴露 bridge、Bootstrap/EventRing/新事件类、
  取消回写）写在 redstone-round3 §1.4。
- 实测（`build/native/msvc-x64-rel`，DLL 22:36 / host 22:33）：
  - `redstone_round3_probe.py` **48/48 PASS**（A 绊线 26 + B 活塞 anim 18 + C trapped_chest 4）；
    `MCCHAJIAN_PISTON_ANIM=0` 对照 5/5；lead 复跑 48/48 PASS。
  - `redstone_probe.py` 默认 **24/24 PASS**；`--piston-anim` **26/26 PASS**（0x08+0x52 断言）。
  - `redstone_round2_probe.py` 50/50；`functional_probe` op 41/41；`mob_probe` 13/13。
  - C++ 内建探针 + Paper oracle：golden 72/72、old15 全真、components 59/59、perf 20.4/132.6/37.3µs
    （并发负载下与基线 18.2/117.3/33.9 有波动，门限内）；round3 oracle 场景 tripwire/活塞/trapped_chest
    逐状态一致（redstone-round3 §4.5）。
- 残余边界：live 绊线仅在线玩家触发（acceptor 未喂 mob/掉落物坐标）；剪刀剪线 disarm 未接；
  moving_piston 无移动方块实体（客户端 2 tick 无滑动渲染）/无碰撞/音效/活塞事件；无 redstone Bukkit 事件；
  探测铁轨/堆肥桶/炼药锅/标靶/避雷针等 analog 源未做；比较器缓存进程内无持久化。

## 3. 重型模组第四轮（见 `2026-12-16-heavy-init-round4.md`）

- 静态注册表/常量播种（Blocks/ToolMaterial/GameRuleCategory/Attributes/SoundEvents/MobEffects/Potions/
  Enchantments/Instruments/JukeboxSongs/Items/EntityType/ParticleTypes/*Tags TagKey）+
  Block/StateDefinition/注册表 codec/CompoundTag/Attribute/IntProvider/Item.Properties 等大量
  `java_native` 规则 + `StringRepresentable$StringRepresentableCodec.fieldOf` 外部父类方法补齐 +
  独立/真实注册表根查询。strict 根 init 在 round3 的 2/19（roadweaver、decocraft）基础上推进到
  **6/19（roadweaver、decocraft、roguelikedungeons、the-graveyard-fabric、streams-reflowing、prefab）**，
  large 95 loaded / 68 init / 27 failed、mixin-targets 189（@Accessor 生效）；单模组隔离下
  friends-and-foes 也完成 onInitialize。
- 剩余根阻断：同 target 多 mixin 合并应用时单个 @Inject 失败丢弃整次 transform（repurposed-structures
  对 class_7923 → BuiltInRegistriesAccessor 未改写 → friends/moderner/corgilib 全量级联；单模组 friends
  可 init）；`@Unique` 字段（FireBlockMixin→farmers-delight 的 Blocks.FIRE 非 FireBlockHooks）；
  ArgumentTypeInfos 静态 map（frostiful/thermoo）；artifacts/fish/biomes-o-plenty/oh-the-biomes/
  cc-tweaked/repurposed-structures 的下一层注册表/载具/结构/数据包 codec 语义；critters 依赖
  architectury 需客户端类 `class_1132`；big-globe AutoCodec ClassCast。

## 4. 玩法仍缺的主要缺口（下一轮起）

1. **容器扩展**（用户点名）：漏斗（拉/推物品+8 tick 冷却）、发射器/投掷器（红石触发/掉落物/
   发射投射物）、酿造台（酿造进度/药水配方/烈焰粉燃料）、附魔台（附魔等级/青金石/经验/附魔表）、
   铁砧（重命名/修复/合并附魔/消耗经验）、切石机、锻造台（模板/升级）、工作台/箱子已有基础；
   目前 `mc::containers` 只覆盖箱子/熔炉/陷阱箱/投掷器等既有 BE，无上述 GUI/事务。
2. **动态世界生成**：噪声地形/群系/结构/矿脉/植被/刷怪区生成仍未移植（当前仅存档区块按需加载与
   简单平坦/测试夹具；世界边界外生成未实现）。
3. **多维度**：下界/末地切换、传送门、维度类型/坐标缩放、末地龙/返回传送门未实现。
4. **剩余命令**（28 个，见 §1 未实现清单）：playsound/stopsound、particle、recipe、schedule/function/
   return、attribute、setworldspawn、fillbiome、forceload、place、data、loot、ride、spectate、tick、
   transfer、debug/jfr/perf、publish、datapack 等；需先补音效/粒子发包、配方书写路径、datapack
   function 上下文、属性系统、世界出生点/强制加载等数据源。
5. **红石/事件**：Bukkit 红石/物理事件生产、`BlockRedstoneEvent`、活塞事件、绊线 mob/掉落物触发、
   剪刀 disarm、探测铁轨/堆肥桶/炼药锅/标靶/避雷针 analog、比较器缓存持久化。
6. **mob/战斗/世界模拟深化**：寻路（当前直线追击/1 格台阶）、远程/弓/投射物、自然刷怪上限/分类/
   光照、持久化（NBT/重连）、掉落物合并/拾取；流体仍 1 tick 铺满、lava 不干涸/水岩浆无
   stone-obsidian 反应；光照 `sky_bright` 列近似、草无 fade。
7. **重型进服可用**：即使 strict init 通过，仍需注册内容进入真实运行时（方块/物品/实体/命令/事件）
   与 `heavy_join_probe` 进服/世界内使用验证；目前尚未有根模组完成进服验证。

## 5. 命令与门禁复现

```bash
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
java -cp "java/rt/build/classes;java/demo/build/classes;<deps>" com.mcchajian.rt.command.CommandExecutionSelfTest
python tools/server-bench/command_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe \
  --world-dir build/functional-probe-listener/world --plugins build/cmd-probe/plugins \
  --out build/final-cmd-r3 --seconds 60
python tools/server-bench/redstone_round3_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll \
  --region J:/MC-chajian/fixtures/world-20261209/region \
  --trapped-region build/redstone-oracle/run-round3/oracle-world/region
python tools/server-bench/redstone_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe \
  --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/cmd-probe/plugins \
  --out build/redstone-round3-net --seconds 45
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-gap.ps1
```
