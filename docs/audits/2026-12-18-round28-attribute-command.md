# 第 28 轮审计：玩家属性 `/attribute`（真实属性模型 + `UpdateAttributes(0x81)` + `max_health` 效果）

日期：2026-12-18
基线：`a147259`（第 27 轮；执行器 75，占位 8；`/attribute` 仍是"缺属性系统：无属性修饰符注册表/数据源"占位）。
目标：实现真实玩家属性系统与 `/attribute` 命令：base + 修饰符（vanilla 计算式）、`AttributeInstance` API、
`ClientboundUpdateAttributes(0x81)` 真实下发，并让 `max_health` 产生真实服务端效果（上限/治疗钳制/血量钳制 + `Set Health(0x66)`）。

## 结果

- 真实执行器 **75 → 76**；"明确报错"占位 **8 → 7**：
  `data debug fillbiome place publish recipe setidletimeout`。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.attribute_command` **PASS**（21 项子条件全真）。
- `CommandExecutionSelfTest`：**388/388 PASS**；`CommandSelfTest` 35/35、`TabTrim` 12/12、`PermissionSelfTest` 54/54。
- 三目标 join：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`、`server.attribute_command` PASS、
  `server.spectate_command`（含校正后的原版文案断言）/ `server.transfer_command` /
  `server.modblock_persistence` / `server.world_save_clean` / `server.loot_command` 等保持 PASS；仅剩 2 项静态
  注册表边界失败。
- 全量严格屏幕（heavy-r10 + r12z）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- `CommandSelfTest` 35/35、`TabTrim` 12/12、`PermissionSelfTest` 54/54、`CommandExecutionSelfTest` 388/388。

## 实测证据（fish-of-thieves，`evidence.server_attribute`）

| 命令 / 观测 | 实际结果 |
|---|---|
| `/attribute HeavyProbe minecraft:max_health get` | `The value of attribute minecraft:max_health for entity HeavyProbe is 20.0` |
| `/attribute HeavyProbe minecraft:max_health base get` | `The base value of attribute minecraft:max_health for entity HeavyProbe is 20.0` |
| `/attribute HeavyProbe minecraft:max_health base set 40` | 回复 `The base value for attribute minecraft:max_health for entity HeavyProbe set to 40.0`；目标连接收到 **0x81**：`entity_id=1, entries=[{attr_id:19, base:40.0, mods:[]}]`；随后 `get` → `is 40.0` |
| `/attribute ... base reset` | `... reset to default 20.0` |
| `/attribute ... modifier add minecraft:test 5 add_value` | `Added modifier minecraft:test to attribute minecraft:max_health for entity HeavyProbe`；**0x81**：`{attr_id:19, base:20.0, mods:[{key:"minecraft:test", amount:5.0, op:0}]}`；`get` → `is 25.0`；`modifier value get minecraft:test` → `is 5.0` |
| 重复 add 同 id | `Modifier minecraft:test is already present on attribute minecraft:max_health for entity HeavyProbe` |
| `modifier remove minecraft:test` | `Removed modifier minecraft:test from attribute minecraft:max_health for entity HeavyProbe`；再次 remove → `Attribute minecraft:max_health for entity HeavyProbe has no modifier minecraft:test` |
| `/attribute ... base set 10` | 回复 `... set to 10.0`；`max_health` 降到 10 < 当前血量 20 → **当前血量钳制为 10 并下发 `Set Health(0x66)`（解析 health=10.0）**；**0x81** `{attr_id:19, base:10.0}`；`get` → `is 10.0` |
| 再次 `base reset` | `... reset to default 20.0`；`get` → `is 20.0`（血量保持 10，不自动回血，vanilla 语义） |
| `/attribute HeavyProbe minecraft:nope get` | `Unknown attribute: minecraft:nope` |
| `/attribute HeavyProbe minecraft:movement_speed get` | `The value of attribute minecraft:movement_speed for entity HeavyProbe is 0.10000000149011612`（与 join 属性包 `(double) 0.1F` 一致） |

21 项子条件全部为真（含 0x81 base 40/10、modifier 条目、25.0/5.0 计算、重复/缺失错误、0x66 钳制 10.0 等）；
重连首屏 `Set Health(0x66) health=10.00` 反映被钳制后的真实血量（玩家数据真实保存）。

## 实现

| 组件 | 说明 |
|---|---|
| `AttributeInstanceImpl`（新，`com.mcchajian.rt.bukkit`） | 35 个原版属性规格表（顺序 = 1.21.11 `Attributes` 注册序 = 网络 attribute id：6=block_interaction_range、10=entity_interaction_range、19=max_health、22=movement_speed 与既有 join 属性包交叉核对；默认值/上下限取自 `reference/mcdata/attributes.json`；`movement_speed` 默认取 `(double) 0.1F` 与运行时 join 包一致）；实现 `AttributeInstance`（base get/set（按 min/max 钳制）、`getValue` = vanilla 公式：先 `add_value` 求和、再 `add_multiplied_base` 按 base 比例、最后 `add_multiplied_total` 连乘 `(1+amount)`；`addModifier` 重复 key 抛错、`addTransientModifier`、按 Key/UUID/对象移除、`getModifiers` 快照、`getDefaultValue`）；`parseAttribute` 接受 `max_health`/`minecraft:max_health`/`minecraft:generic.*`/`player.*`（大小写不敏感）；`modifierKeyString` 用 namespaced key（1.21.11 线缆 identifier 字符串，非旧 UUID）。 |
| `McPlayer` | `getAttribute`/`registerAttribute` 真实实现（懒创建 35 属性实例）；`onAttributeChanged`：`max_health` → 更新 `maxHealth`（`getMaxHealth`/heal 上限）并在当前血量超过新上限时 `setHealth(newMax)`（写 C++ 实体池）+ `Set Health(0x66)` 同步；每次变更经 `MessageBridge.sendTo(networkEntityId, 0x81, payload)` 下发 `UpdateAttributes`（`VarInt entityId + count(1) + attrId + f64 base + modCount + mods{String key + f64 amount + u8 op}`）；`setMaxHealth`/`resetMaxHealth` 改走属性 base（保持与 `getAttribute(MAX_HEALTH)` 一致）。 |
| `AttributeCommand`（新） | 原版 1.21.11 语法 + `en_us` 原文案：`get [scale]`、`base get [scale]|set <value>|reset`、`modifier add <id> <value> <add_value|add_multiplied_base|add_multiplied_total>|remove <id>|value get <id> [scale]`；目标经玩家选择器层解析（必须恰一个在线玩家；`@e`/生物/多目标明确报错）；modifier id 规范化为 namespaced key（缺命名空间补 `minecraft:`）；非法值/scale/操作/属性/重复 modifier/缺失 modifier 明确报错；补全玩家、属性 key、子命令与操作名。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 75→76；`missingReason` 删除 `attribute` 占位（剩余 7）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 76；6 项命令断言（usage、未知玩家、参数过少、`@e`）+ 4 项静态断言（属性 token 解析、网络 id 6/10/19/22 与默认值、vanilla 公式 `(20+5+20*0.5)*(1+0.2)=42.0`、modifier key 规范化）；`gap` 测试改查 `/fillbiome`。 |
| `heavy_join_probe` | 4b-nonies：上述 12 组命令 + 解析 0x81（多帧、modifier 列表）与 0x66（血量钳制）；`server.attribute_command`。 |
| 文案校正（第 27 轮遗留） | `/spectate` 错误文案对齐 `en_us`：`Cannot spectate yourself`、`<name> is not in spectator mode`（原实现多了 "You "/"Player " 前缀）；探针断言与第 27 轮审计文档同步修正。 |

## 边界与未覆盖（如实）

- **服务端真实效果仅 `max_health`**：`getMaxHealth`/heal 上限/降低上限时的当前血量钳制 + `Set Health(0x66)`；
  `movement_speed`/`attack_damage`/`block_interaction_range`/`entity_interaction_range`/`armor` 等其余属性经
  `0x81` 真实施加到客户端（客户端据此更新 HUD/移动/交互表现），但**服务端**的移动校验、玩家攻击伤害（仍由 native
  武器表 + 基础伤害计算）、交互距离/破块距离校验不读取这些属性；无吸收盾/缩放/摔落/重力等服务端结算。
  玩家攻击生物走 native `mc_mobs_player_attack`（`player_attack_damage_for`），不使用 `attack_damage` 属性。
- **不持久化**：属性为会话内状态（`McPlayer` 内存），重连/重启恢复默认值（vanilla 会把 attributes 写入玩家 NBT；
  本轮未接 playerdata）；modifier 的 transient/普通语义相同（无保存概念）。
- `base set` 按属性 `[min,max]` 钳制（如 `max_health` 0.5 → 1.0；`movement_speed` 上限 1024）；`get`/`modifier value get`
  的 `scale` 只影响返回值（原版命令返回 int 计数在本运行时无对应，回复展示 `value*scale`）。
- 回复中的属性名使用注册表 id（`minecraft:max_health`）而非客户端本地化名称（vanilla 为 `attribute.name.*` 译文）；
  数值按 `Double.toString` 输出（与 vanilla `%s` 传 Double 一致，如 `0.10000000149011612`）。
- 目标仅在线玩家（本运行时选择器层无 `@e`/生物过滤）；所有 35 个原版属性均可访问，自定义属性不支持。
- 剩余 7 个占位：`data debug fillbiome place publish recipe setidletimeout`。
