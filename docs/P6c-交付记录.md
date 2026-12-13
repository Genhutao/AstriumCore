# P6c 交付记录 · 实体层最小子集（伤害 / 死亡）

> 日期：2026-12-09 · 门禁：**P6c 通过 7/7** · CI 扩为 **17 步（2m40s）**
> 执行方式：2 实现智能体并行 + 1 验收 + 集成方改 3 处门禁推导规则

---

## 1. 结论

```
[entity] spawned=2 e1=20 e2=20
[demo] damage entity=E1 amount=10.0 cancelled=1 health=20
[demo] damage entity=E2 amount=10.0 cancelled=0 health=10
[demo] death entity=E2 health=0
[entity] final e1=20 e2=0 dead=1
[entity.json] {"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}
[bukkit] listeners=5 dispatched=10 cancelled=3 exceptions=0
```

| 判据 | 结果 |
| --- | --- |
| 实体生成 / 最终态 | ✅ |
| 伤害可取消（E1 保持 20） | ✅ |
| 非取消伤害扣血（20→10） | ✅ |
| 致死触发死亡事件 | ✅ |
| `[entity.json]` 五字段 == 实测 | ✅ |
| `[bukkit.json]` 与推导一致（3+eL / 6+eD / 2+eC） | ✅ |
| 既有八行不变 | ✅ |
| 回归 | ✅ 六道门禁全绿（3 秒级） |

---

## 2. `McEntity`：一个 1170 行的真实类

`org.bukkit.entity.Entity` 是生成的大接口（154 个抽象方法 + 215 个 default，含 7 个父接口）。`McEntity` **全部实现**，安全默认、无一处抛异常。

`getUniqueId()` 由名字派生（无随机源）→ 保证确定性，否则两次运行 UUID 不同会让确定性断言失效。

---

## 3. 两个设计取舍（已写进契约 v1.1）

| 取舍 | 理由 |
| --- | --- |
| **扣血在监听器内完成** | 契约要求 `health=10` 是同一行的真实读数；监听器在 `pm.call` 返回前执行，只有把"事件后扣血"放进去才能打出扣后血量。`McEntity.damage()` 自身不派发事件，不会递归 |
| **致死那一击不打 damage 行** | `[demo] death` 已报 `health=0`；若再打一条 damage 会让 damage/death 计数与契约 §3 的 3 行不符 |

---

## 4. 一个"反推 vs 显式"的抉择

智能体最初的补丁建议是：让门禁从 3 条 demo 行**反推**实体计数（`damage 行数 + death 行数 + dead`）。

我否决了，改成 **`[entity.json]` 显式结构化行**：

```
[entity.json] {"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}
```

理由与 P7b 一致：**反推会把"致死不打 damage 行"这类设计取舍编码进 3 个脚本的正则里**，下次改演示逻辑就要同时改 3 个门禁。显式行让门禁只做加法：`bukkit = base + entity`。

---

## 5. 契约与门禁同步

| 项 | 变化 |
| --- | --- |
| 白名单 | 15 → **17**（+EntityDamageEvent、+EntityDeathEvent），生成 1754 文件 |
| `[entity.json]` | 新增（契约 v1.1） |
| p5b/p6a/p6b 的推导 | 增加 `entity.json` 增量（`listeners/dispatched/cancelled` 各加） |
| **P7b 首次被验证** | 新增 4 次派发、2 个监听器、1 次取消，**三个门禁无需改基线就自动适配** |

---

## 6. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `entity-events` | EntityDamage/Death + 白名单 17 | `java/rt/src/org/bukkit` | ✅ 1754 文件 / 0 error |
| `entity-wire` | McEntity + 打击流程 + `[entity.json]` | `com/mcchajian/rt`、`java/demo` | ✅ 5/10/3/0 |
| `p6c-verifier` | 7 条断言（含自洽交叉校验） | `scripts/verify-p6c.ps1` | ✅ 7/7（3.3s） |

集成方：把 `entity.json` 增量并入 3 个门禁推导、接 CI 第 17 步。

---

## 7. 尚未覆盖

| 缺口 | 影响 |
| --- | --- |
| 实体不在 C++ 世界内 | 位置/血量只在 Java 侧，无 AI/碰撞/寻路/持久化 |
| `getLocation().getWorld()` 为 null | 依赖世界坐标的插件受限 |
| 无掉落物 / 无经验 | `EntityDeathEvent.getDrops()` 恒空 |
| 无 `EntityDamageByEntityEvent` | 无法区分攻击者 |
| 玩家实体（`Player`）仍是代理 | 与 `McEntity` 不统一 |

---

## 8. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast | Select-String 'entity|damage|death'
powershell -File scripts/verify-p6c.ps1 -NoRegress    # 7/7（3.3s）
powershell -File scripts/ci-local.ps1                 # 17/17（2m40s）
```