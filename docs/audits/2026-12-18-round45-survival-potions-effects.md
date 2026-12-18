# 第 45 轮（B1c）审计：药水/牛奶/蜂蜜饮用 + 药水效果结算 + 生存伤害/回血

日期：2026-12-18
基线：`10ee448`（B1b 附魔台/铁砧）。B1c 补上"物品使用（饮用）→ 效果 → 真实生存数值"链路：

## 1. Java：饮用路径（`Bootstrap.networkPlayerUseItem`）
- **药水**（`minecraft:potion`）：从物品 `potion_contents`（`BasePotionContents` → `PotionType`）取真实效果表
  （`PotionType.getPotionEffects()`，注册表 46 种药水）；
  - 瞬时：`instant_health` 治疗 `4 × 2^amp`（上限最大生命）；`instant_damage` 走 `player.damage(6 × 2^amp)`；
  - 持续：`player.addPotionEffect(eff, true)` → 效果模型/ext 侧车 → 0x82；
  - 非创造消耗 1 瓶并替换为玻璃瓶（`PlayerInventoryImpl.setVerifiedItem`，保持容器事务可信），创造保留原物品（边界）；
  - 返回 `DRINK_OK:` + 真实状态（health/food/sat）。
- **牛奶桶**：清除全部激活效果（逐个 `removePotionEffect` → ext 差分 0x4C），非创造替换为空桶；`DRINK_OK:`。
- **蜂蜜瓶**：走食物分支（真实 `food` 组件：nutrition 6 / saturation 1.2 → `food=min(20,food+6)`，
  `sat=min(food, sat+6*1.2*2)`），额外清除中毒（`removePotionEffect(POISON)` → 0x4C），非创造留下玻璃瓶；
  `EAT_OK:`。
- `InventoryBridge.potionEffects(ItemStack)` 公开读取药水基础效果列表（`BasePotionContents` 保持包内私有）。
- native `handle_play_use_item`（0x40）：接受 `DRINK_OK:`（与 `EAT_OK:` 同帧：Set Health 0x66 + Entity Event 9 +
  Block Changed Ack + Set Player Inventory 0x6A 主手槽）；日志 `DRINK APPLIED`；未支持提示更新为
  "food, potion, milk and honey bottle are supported; bucket placement/projectile/bow/crossbow/pearl/spyglass unsupported"。

## 2. native：生存结算（`Acceptor::tick_world` → `survival_tick`）
- 效果读取：ext 侧车活跃位图（1,024 位）+ seqlock 重试；MOB_EFFECT 注册表 id：strength 4 / jump_boost 7 /
  regeneration 9 / resistance 10 / fire_resistance 11 / water_breathing 12 / weakness 17 / poison 18 /
  wither 19 / slow_falling 27。
- **效果**：regen 每 `50 >> amp` tick 回 1 HP（上限 20，发 0x66）；poison 每 `25 >> amp` tick 扣 1（**不低于 1 HP**，
  magic=27）；wither 每 `40 >> amp` tick 扣 1（可致死，wither=48）。
- **自然回血/饥饿**：每秒从 Java 真实状态刷新 food；`food ≥ 18 && health < 20` 每 80 tick 回 1（发 0x66）；
  `food ≤ 0 && health > 1` 每 80 tick 扣 1（starve=40，普通难度止于 1 HP）。
- **摔落**：按真实位置差分累计下落距离（传送/水/岩浆/上升重置）；落地（下方为实心方块）结算
  `floor(fall - (3 + jump_boost_level))`，慢落体免疫；fall=10；resistance 减免。
- **溺水**：头/脚在水（`water`/`bubble_column`/`flowing_water`）时空气 300 tick 递减；耗尽后每 20 tick 扣 2
  （drown=6）；水下呼吸/含水重置。
- **火/岩浆**：脚或头在 `fire`/`soul_fire` 每 10 tick 扣 1（in_fire=21）；`lava`/`flowing_lava` 每 10 tick 扣 4
  （lava=24）；火抗免疫；入水重置；resistance 减免。
- **虚空**：`y < -70` 每 10 tick 扣 4（out_of_world=32）。
- 伤害/回血同步：C++ 实体池 `mc_entity_set_health` + `Set Health 0x66` + `Damage Event 0x19`（对应真实
  DamageType 注册 id）+ `Entity Event 0x22 event=2`（hurt）；回血 `survival_sync_health` 发 0x66；死亡由既有
  `player_death_watch_tick` 发 `0x42`（环境死亡消息为通用 "&lt;name&gt; died"）。
- 创造/旁观免疫环境与效果伤害（模式用 Java 版本化回同步）；离线玩家 state 回收。
- **力量/虚弱**：`player_attack_damage_for` 叠加 `+3×(amp+1)` / `-4×(amp+1)`（对应 vanilla 属性修饰符数值），
  下限 0.5。

## 3. 实测
`tools/server-bench/survival_probe.py`：**16/16 PASS**（真实 1.21.11 路径：`0x37` 创造槽写入带 component 49
的真实药水 → `/gamemode survival` → `0x40` 饮用；`/effect give` 驱动效果；真实岩浆/水方块 + `/tp` + `0x1D`
下落移动；20 tps 夹具）：
- `healing_potion_instant_health`：`/damage 10`（20→10）→ 饮治疗药水 → Set Health `14.0` + Entity Event 9 +
  主手替换玻璃瓶（离屏日志 `DRINK APPLIED: health=14.00`、`use_item: drink consumed`）。
- `regeneration_potion_effect_and_heal`：饮再生药水 → 0x82 `(entity=1, effect=9, amp=0, dur=899)`；2.9 s 后
  血量 6→8（真实回血 + 0x66）。
- `poison_potion_damages_not_below_1`：20→`/damage 15`→5；饮毒药 → 0x82 effect 18；3.1 s 后血量 3（≥1），
  日志 `cause=poison`。
- `milk_clears_poison`：饮牛奶 → 0x4C effect 18；之后血量不再下降（4→4）。
- `honey_clears_poison_and_eats`：`/effect give poison` 后吃蜂蜜瓶 → 0x4C effect 18 + Entity Event 9（食物
  nutrition/saturation 真实写入 + 玻璃瓶）。
- `fire_resistance_blocks_lava`：饮火抗 → 0x82 effect 11；站入真实岩浆 1.2 s 血量保持 20，无 `cause=lava`。
- `lava_damage_after_effect_cleared`：`/effect clear` 后 0.68 s 血量 20→16（4 点/10 tick），`cause=lava`。
- `fall_damage_on_landing`：`/tp` 到 -48 后发送 `0x1D` 逐段下落（onGround=0）至 -59 落地 → 日志
  `play survival fall: distance=9.00 safe=3.0 dmg=6 -> health=14.00`，血量 20→14。
- `drown_damage_after_air_depleted`：真实水方块（脚/头）中 17.2 s → 空气耗尽后 `cause=drown`，最低血量 2。
- `host.log_drink_applied`（5 次饮用 + 1 次进食）、`host.log_regen_heal_sync`（再生回血 + 0x66 日志 39 条）。

## 3.1 回归（rel31 / heavy-r25）
`survival_probe` 16/16；`enchanting_probe` 16/16；`anvil_probe` 10/10；`container_round2_probe` 66/66；
`functional_probe` op 41/41、nonop 32/32；`mob_probe` 13/13；严格屏幕 heavy-r25：`loaded=95 initialized=95
failed=0`、`strict root-init=19/19`、峰值 573 MiB。

## 4. 边界与未覆盖（如实）
- 药水：不支持自定义 `custom_effects` / 喷溅 / 滞留 / 药水箭（`splash_potion`/`lingering_potion` 仍按未支持物品
  拒绝）；创造模式饮用不消耗物品（原版沙盒语义差异）；`instant_damage` 走 `player.damage` 触发真实扣血但不发
  Damage Event 0x19（药水自伤无客户端受击来源）；不派发 `PlayerItemConsumeEvent`/`PlayerPotionEffectEvent`。
- 食物：`consumable.on_consume_effects`（金苹果再生/吸收、蜘蛛眼中毒等）未建模 → 仅 nutrition/saturation；
  饥饿值只由进食改变；无饥饿消耗（冲刺/攻击/挖掘 exhaustion）→ 自然回血不消耗饱食度（与 vanilla 的饱和回血
  节奏不同；本实现为 4 s/点固定慢回血）。
- 效果：仅 regen/poison/wither/fire_resistance/water_breathing/resistance/jump_boost/slow_falling/strength/
  weakness 有服务端折算；speed/slowness/haste/levitation/night_vision/absorption/health_boost 等仍依赖客户端
  预测或未接入属性；无 `absorption` 额外生命、无 `health_boost` 上限、无 `instant_health` 对亡灵反转。
- 环境：无 burning/on_fire 持续状态（离开火源立停）、无火焰蔓延点燃；无细雪冻结/仙人掌/甜浆果/挤压/坠落方块等
  伤害源；无护甲/盾牌/附魔保护减伤（仅 resistance 20%/级）；环境死亡消息未细分（"&lt;name&gt; died"）；
  无 `EntityDamageEvent`/`PlayerDeathEvent` 派发（既有战斗事件边界）；岩浆/水流动仅按真实方块名判定；虚空阈值
  y&lt;-70；溺水无气泡/空气值 0x?? 同步（仅伤害）。
- 生存数值：无死亡掉落/keepInventory；无击退/燃烧动画；`/damage` 命令本身不发 0x66（既有命令路径行为，探针
  通过饮用/回血/环境伤害的 0x66 断言）。
