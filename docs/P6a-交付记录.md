# P6a 交付记录 · 真实句柄 + PlayerJoinEvent

> 日期：2026-12-09 · 门禁：**P6a 通过 7/7** · CI 扩为 **15 步**
> 执行方式：2 实现智能体并行 + 1 验收 + 集成方修 1 个真实 BUG

---

## 1. 结论

| 判据 | 结果 |
| --- | --- |
| `[bukkit] listeners=2 dispatched=5 cancelled=1 exceptions=0` | ✅ |
| `[demo] join player=McPlayer event=PlayerJoinEvent` | ✅ |
| `[hold] getType ns_per_op` | ✅ **3.66–4.33 ns**（门禁 ≤50） |
| 既有三行不变 | ✅ `[events]`、`[demo] revert`、`[world] tickcommit` 逐字一致 |
| 两次运行一致 | ✅ |
| 回归 | ✅ g1/g3a/p5a/p5b 全绿 |

---

## 2. 代理 → 真实句柄：数字说话

| 实现 | ns/op |
| --- | --- |
| 旧：动态代理 + 每次 `toUpperCase()+valueOf()` | **27.28** |
| 旧逻辑直接调用（无缓存） | 30.11 |
| 新：`McBlock` 真实类 + state→Material **记忆化** | **2.45**（宿主内实测 3.66–4.33） |

**结论修正了一个直觉**：反射本身不贵（≈2 ns），真正贵的是**每次调用都做字符串大写 + 枚举查找**。所以"去代理"的收益主要来自**缓存**，而不是"去掉反射"。

`Server` 同样换成真实类 `McServer`；`Player` 仍是代理（`org.bukkit.entity.Player` 是生成的大接口，v2 契约允许）。

---

## 3. 一个真实 BUG：`SimplePluginManager` 不校验事件类型

引入第 2 个监听器（`PlayerJoinEvent`）后，首次实跑出现：

```
[bukkit] ... exceptions=5
```

根因：`call(Event)` 把事件投给**所有**已登记方法，不检查方法参数类型 → `PlayerJoinEvent` 被投进 `onBreak(BlockBreakEvent)` → `IllegalArgumentException`。

智能体的第一反应是在写域内**子类绕行**（`McPluginManager extends SimplePluginManager`）。我按"修根因"原则直接改了基类：

```java
if (!handler.method.getParameterTypes()[0].isAssignableFrom(event.getClass())) continue;
```

改完后 `exceptions=0`，子类绕行变成无害的薄壳。

> 这个 bug 在 P5b（只有 1 个监听器）时完全被掩盖。**"只有一个监听器"是最容易骗过测试的配置。**

---

## 4. 契约与基线版本

| 项 | 变化 |
| --- | --- |
| `skip-runtime.txt` | 12 → **13**（+`PlayerJoinEvent`），生成 1758 文件 |
| `[bukkit]` 基线 | `listeners=1 dispatched=4` → **`listeners=2 dispatched=5`** |
| `verify-p5b.ps1` 断言 | 同步升级（否则 P5b 门禁会红） |
| C++ 事件协议 | **零改动**（不新增事件类型，避免打断 5 道既有门禁的 `consumed=44` 基线） |

PlayerJoinEvent 由 **Java 侧合成**（首个 tick 触发一次），原因写在契约里：C++ 还没有玩家源，新增 `EV_JOIN` 会让所有既有基线失效。

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `join-event` | PlayerJoinEvent + 白名单 13 项 | `java/rt/src/org/bukkit`、`skip-runtime.txt` | ✅ 1758 文件 / 0 error |
| `handle-real` | McBlock/McServer + Join 分发 + 基准 | `com/mcchajian/rt`、`java/demo` | ✅ dispatched=5、3.66 ns |
| `p6a-verifier` | 7 条断言 | `scripts/verify-p6a.ps1` | ✅ 7/7 |

集成方：修 `SimplePluginManager` 类型过滤（根因）、升级 P5b 基线、接 CI 第 15 步。

---

## 6. 一个必须正视的问题：CI 越来越慢

| 档位 | 步数 | 实测 |
| --- | --- | --- |
| fast | 5 | 25s |
| full | 15 | ~~15–20 min~~ → **2m19s**（P7a 去嵌套后） |

根因不是步骤多，而是**嵌套回归**：`p3c/p4a/p4b/p5a/p5b/p6a` 每个都重新跑前序门禁，复杂度 O(n²)。

**处置计划（P7 第一件事）**：给所有 `verify-*.ps1` 加 `-NoRegress`，CI 用 `-NoRegress` 跑每个门禁一次；嵌套回归只在本地单跑某个门禁时使用。

---

## 7. 尚未覆盖

| 缺口 | 影响 |
| --- | --- |
| 事件类型仍只有 2 种（Break/Join） | 覆盖面窄 |
| `Player` 是代理、`getLocation()`/`getWorld()` 返回 null | 依赖位置的插件会 NPE |
| 无 `BlockPlaceEvent`、无实体层 | 建造类插件无法工作 |
| 无 `HandlerList` | 与真实 Bukkit 事件体系不同构 |

---

## 8. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast | Select-String 'bukkit|join|hold'
powershell -File scripts/verify-p6a.ps1     # 7/7
powershell -File scripts/ci-local.ps1 -Tier fast   # 25s
```