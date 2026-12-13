# P6b 交付记录 · BlockPlaceEvent + 真实 Location

> 日期：2026-12-09 · 门禁：**P6b 通过 7/7** · CI 扩为 **16 步（2m27s）**
> 执行方式：2 实现智能体并行 + 1 验收 + 集成方改 2 处门禁基线

---

## 1. 结论

```
[bukkit] listeners=3 dispatched=6 cancelled=2 exceptions=0
[demo] place event=BlockPlaceEvent cancelled=1
[demo] place-revert coord=3,5,5 ok=1
```

| 判据 | 结果 |
| --- | --- |
| 事件计数 3/6/2/0 | ✅ |
| Place 被取消 | ✅ |
| **取消后世界未被写入** | ✅ `place-revert ok=1` |
| 既有六行不变 | ✅ |
| 两次运行一致 | ✅ |
| 回归 | ✅ g1/g3a/p5a/p5b/p6a 全绿（3 秒级） |

---

## 2. 两个"语义正确性"的关键点

### 2.1 取消是**写前拦截**，不是写完回滚

`McBlock.setType` 的路径：

```java
pm.call(event);
if (event.isCancelled()) return;      // ← 直接返回，WorldView.setState 根本不执行
WorldView.setState(x, y, z, state);
```

覆盖层**零写入**。如果先写再回滚，世界会短暂出现"新值"，任何同时读世界的逻辑都会看到不一致。

### 2.2 回滚校验比较的是**动态写前值**

```java
tick5: placePrev = WorldView.rawState(3,5,5);   // 读当前已提交值（实测 20803）
       block.setType(Material.DIRT);            // 被取消
tick6: ok = (WorldView.rawState(3,5,5) == placePrev);
```

**没有硬编码 20803**。这一点我专门追问了实现方——"比较常量"会让测试只证明"值没变"，而不是"按写前值判定"。

---

## 3. Location 从壳变真类

生成壳的构造器抛 `UnsupportedOperationException`，无法实例化 → 加入白名单手写：

| 方法 | 签名（与真实 Bukkit 一致） |
| --- | --- |
| `getX/Y/Z` | `double` |
| `getBlockX/Y/Z` | `int`（向下取整） |
| `getWorld` | 可返回 `null`（World 仍是生成大接口） |
| `add` / `clone` / `distance` | 真实运算 |

白名单 13 → **15**，生成 1756 文件。`Player` 仍是代理，但 `getLocation()` 现在返回**真实 Location**。

---

## 4. 契约与基线同步（第三轮）

| 项 | 变化 |
| --- | --- |
| `verify-p5b.ps1` / `verify-p6a.ps1` 的 `$BukkitRe` | `2/5/1` → **`3/6/2`** |
| 白名单 | 13 → 15 |
| C++ 事件协议 | 零改动 |

这是必然代价：每加一种事件，`[bukkit]` 计数就变。**建议 P7b 把该行改成结构化 JSON 或多字段行**，否则每轮都要改 2–3 个脚本的硬编码基线。

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `place-loc` | BlockPlaceEvent + Location + 白名单 | `java/rt/src/org/bukkit` | ✅ 1756 文件 / 0 error |
| `place-wire` | setType 事件化 + Player.getLocation + demo | `com/mcchajian/rt`、`java/demo` | ✅ 3/6/2/0、写前拦截 |
| `p6b-verifier` | 7 条断言（含语义断言） | `scripts/verify-p6b.ps1` | ✅ 7/7（3.2s，-NoRegress） |

集成方：升 p5b/p6a 基线、接 CI 第 16 步。

---

## 6. 尚未覆盖

| 缺口 | 影响 |
| --- | --- |
| 事件类型仍 3 种（Break/Place/Join） | 覆盖面窄 |
| `World` 仍是空壳 | `Location.getWorld()` 为 null |
| `Player` 是代理 | `getInventory()`/`getGameMode()` 等返回默认值 |
| 无实体层（Entity API） | 战斗/掉落类插件无法工作 |
| 无 `HandlerList` | 与真实 Bukkit 事件体系不同构 |

---

## 7. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast | Select-String 'bukkit|place'
powershell -File scripts/verify-p6b.ps1 -NoRegress    # 7/7（3s）
powershell -File scripts/ci-local.ps1                 # 16/16（2m27s）
```