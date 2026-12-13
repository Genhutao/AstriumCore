# Bukkit 事件子集 v1（P5b）

> 状态：**冻结** · 2026-12-09 · 目标：插件用**原生 Bukkit 写法**（`@EventHandler` + `registerEvents`）注册监听器，事件能真正被取消并影响世界。

---

## 1. 边界（v1 只做这些，其余暂缺）

| 类 | 要求 |
| --- | --- |
| `org.bukkit.event.Event` | `isCancelled()` / `setCancelled(boolean)` 可用 |
| `org.bukkit.event.Cancellable` | 接口（同上两方法） |
| `org.bukkit.event.Listener` | 标记接口 |
| `org.bukkit.event.EventHandler` | 注解：`priority()`（默认 NORMAL）、`ignoreCancelled()`（默认 false） |
| `org.bukkit.event.EventPriority` | `LOWEST, LOW, NORMAL, HIGH, HIGHEST, MONITOR`（按序调用） |
| `org.bukkit.event.block.BlockEvent extends Event` | `Block getBlock()` |
| `org.bukkit.event.block.BlockBreakEvent extends BlockEvent implements Cancellable` | 构造 `(Block, Player)`；`Player getPlayer()` |
| `org.bukkit.block.Block` | 至少 `getX/getY/getZ/getType()` 可用（其余可抛 Unsupported） |
| `org.bukkit.plugin.Plugin` | `getName()`、`getServer()`、`isEnabled()` |
| `org.bukkit.plugin.PluginManager` | `registerEvents(Listener, Plugin)` |
| `org.bukkit.Server` | 至少 `getPluginManager()` 可用（其余可抛） |

**实现方式**：`Server` / `Block` 在 v1 允许用 **动态代理**（`java.lang.reflect.Proxy`）+ 工厂，减少手写 stub；`Event` 家族与 `PluginManager` 必须是真实类。

## 2. 注册与分发语义

1. `registerEvents(listener, plugin)` 扫描 `listener` 的**所有 public 方法**，带 `@EventHandler` 且恰好 1 个参数、参数类型是 `Event` 子类的，登记为 `(priority, ignoreCancelled, method)`。
2. `call(event)`：按 `priority` 升序调用；`ignoreCancelled=true` 且 `event.isCancelled()` 时跳过。
3. 监听器抛异常：捕获、计数、**不中断**分发与 tick。
4. `MONITOR` 只读约定不强制（v1 不校验）。
5. 同优先级按注册顺序。

## 3. 与 C++ 事件的映射

| C++ | Java |
| --- | --- |
| `EV_BLOCK(index, newState, prevState)` | 构造 `BlockBreakEvent(block(x,y,z,newState), null)`；`prevState` 保留给回写 |
| `EV_TICK` | 不映射到 Bukkit（v1） |

**取消语义**：事件分发后若 `event.isCancelled()`，Java 侧 `WorldView.setState(x,y,z,prevState)` 回写（B 类原语），下一 tick C++ 提交，与 P5a 自定义事件路径**并存**（两条路径互不干扰，各自计数）。

## 4. 输出

```
[bukkit] listeners=1 dispatched=4 cancelled=1 exceptions=0
[demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1
```

## 5. 验收（P5b）

| # | 判据 |
| --- | --- |
| 1 | 插件用 `@EventHandler` 注册，`listeners=1` |
| 2 | 4 条 EV_BLOCK 全部映射为 `BlockBreakEvent` 并分发（`dispatched=4`） |
| 3 | 命中条件的事件被取消（`cancelled=1`），**世界真被改回**（`revert ok=1`） |
| 4 | 监听器异常不影响分发（自测：抛异常监听器 → `exceptions>=1` 且其余正常） |
| 5 | 既有 `[events] ...`（自定义事件路径）与 `[demo] revert` 行为不变 |
| 6 | G1 9/9、G3a 8/8 不回退 |

## 6. 生成器白名单

以下类由**手写实现**提供，生成器必须跳过（否则重复类）：

```
org.bukkit.event.Event
org.bukkit.event.Cancellable
org.bukkit.event.Listener
org.bukkit.event.EventHandler
org.bukkit.event.EventPriority
org.bukkit.event.block.BlockEvent
org.bukkit.event.block.BlockBreakEvent
org.bukkit.block.Block
org.bukkit.plugin.Plugin
org.bukkit.plugin.PluginManager
org.bukkit.plugin.SimplePluginManager
org.bukkit.Server
```

机制：`tools/codegen/skip-runtime.txt`（一行一个 FQN），`gen-api.ps1` 传给生成器 `--skip-list`。

> **v1.1 修订（2026-12-09）**：白名单由 11 个扩为 **12 个**，补入 `org.bukkit.plugin.SimplePluginManager` —— 它是真实实现，若生成器仍生成同名 stub，会在 classpath 上造成"两份同名类"的隐患（虽然合并策略只补缺失，但不该依赖这个巧合）。