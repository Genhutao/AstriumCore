# Bukkit 实体与伤害事件 v1（P6c 增量）

> 状态：**冻结** · 2026-12-09 · 不改 C++ 事件协议；实体源在 Java 侧合成

---

## 1. 增量

| 项 | 变化 |
| --- | --- |
| `org.bukkit.event.entity.EntityDamageEvent` | 手写：`extends Event implements Cancellable`；`getEntity()/getAmount()/getFinalDamage()/setDamage(double)/getCause()` |
| `org.bukkit.event.entity.EntityDeathEvent` | 手写：`extends Event`；`getEntity()/getDrops()/getDroppedExp()/setDroppedExp(int)` |
| `com.mcchajian.rt.entity.McEntity` | **真实类** implements `org.bukkit.entity.Entity`：`getLocation()/getUniqueId()/isDead()/isValid()/getType()/remove()/getEntityId()`，其余方法给安全默认 |
| 实体源 | Java 侧合成 2 个实体（E1/E2，位置 (10,64,10)/(12,64,12)，血量 20） |

白名单 15 → **17**：追加
```
org.bukkit.event.entity.EntityDamageEvent
org.bukkit.event.entity.EntityDeathEvent
```

## 2. 打击流程（tick 7 一次性执行）

```
E1: fire EntityDamageEvent(amount=10) → Demo 取消 → 不扣血，health 保持 20
E2: fire EntityDamageEvent(amount=10) → 不取消 → 扣血 20→10
E2: fire second EntityDamageEvent(amount=10) → 不取消 → 扣血 10→0 → fire EntityDeathEvent
```

## 3. 输出

```
[entity] spawned=2 e1=20 e2=20
[demo] damage entity=E1 amount=10.0 cancelled=1 health=20
[demo] damage entity=E2 amount=10.0 cancelled=0 health=10
[demo] death entity=E2 health=0
[entity] final e1=20 e2=0 dead=1
[entity.json] {"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}
```

> **v1.1 修订（2026-12-09）**：新增 `[entity.json]` 结构化行。理由：门禁的 `[bukkit.json]` 推导规则需要"实体侧派发/监听/取消"的**显式**数字，而不是从 3 条 demo 行反推（反推会把"致死那一击不打 damage 行"这类设计取舍编码进脚本）。
> `dispatched=4` = 3 次 damage 事件（E1、E2×2）+ 1 次 death；`listeners=2` = onDamage + onDeath；`cancelled=1` = E1 取消。

`[bukkit.json]` 会自动反映：`dispatched` +4（2 damage + 1 damage + 1 death）… 具体以实测为准，**门禁按推导规则自适应，不得改基线**。

## 4. 验收（P6c）

| # | 判据 |
| --- | --- |
| 1 | `[entity] spawned=2 e1=20 e2=20` 与 `[entity] final e1=20 e2=0 dead=1` |
| 2 | 三条 `[demo] damage/death` 行与上表一致 |
| 3 | `[bukkit.json]` 的 `dispatched` 与推导值一致（P7b 规则自动适配，**不改门禁**） |
| 4 | 既有行全部不变（events/revert/join/bukkit/place/place-revert/tickcommit/hold） |
| 5 | 两次运行一致 |
| 6 | 回归：g1/g3a/p5a/p5b/p6a/p6b 全绿（-NoRegress） |

## 5. 限制（明确写下）

- 实体不是 C++ 世界的一部分：位置/血量只在 Java 侧维护，`getLocation().getWorld()` 为 null
- 无 AI、无碰撞、无寻路、无实体持久化
- `EntityType` 用生成的枚举（`EntityType.PLAYER` 等常量可用）