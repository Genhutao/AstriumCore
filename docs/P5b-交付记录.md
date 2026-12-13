# P5b 交付记录 · 事件映射到 Bukkit 类型

> 日期：2026-12-09 · 门禁：**P5b 通过 8/8** · CI 扩为 **14 步**
> 执行方式：2 实现智能体并行 + 1 验收 + 集成方修 3 处跨域缺口
> CI：**14/14 PASS（10m22s）**；fast 档 25s

---

## 1. 结论

```
[demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1
[bukkit] listeners=1 dispatched=4 cancelled=1 exceptions=0
```

插件现在用**原生 Bukkit 写法**注册监听器：

```java
@EventHandler(priority = EventPriority.HIGH)
public void onBreak(BlockBreakEvent e) { e.setCancelled(true); }
// plugin.getServer().getPluginManager().registerEvents(listener, plugin);
```

| 判据 | 结果 |
| --- | --- |
| `@EventHandler` 注册被扫描 | ✅ `listeners=1` |
| 4 条 EV_BLOCK 全部映射分发 | ✅ `dispatched=4` |
| 取消生效并改回世界 | ✅ `cancelled=1` + `[demo] revert ok=1` |
| 异常隔离 | ✅ `exceptions=0`（自测抛异常监听器 → 计数且不中断） |
| 既有自定义事件路径不变 | ✅ `[events] ... block=4 ... cancelled=1` |
| 回归 | ✅ G1 9/9、G3a 8/8、P5a 7/7、P4b 7/7 |

---

## 2. 关键使能器：生成器白名单

手写类必须从生成物中**排除**，否则会出现两份同名类。机制：

```
tools/codegen/skip-runtime.txt（12 个 FQN）
   ↓ gen-api.ps1 --skip-list
ApiGen 跳过这些类及其嵌套
   ↓
gen-api/ 1759 文件（原 1771）
```

| 手写类（真实行为） |
| --- |
| `org.bukkit.event.Event`（cancelled 真实生效） |
| `org.bukkit.event.{Cancellable, Listener, EventHandler, EventPriority}` |
| `org.bukkit.event.block.{BlockEvent, BlockBreakEvent}` |
| `org.bukkit.block.Block`、`org.bukkit.plugin.{Plugin, PluginManager, SimplePluginManager}` |
| `org.bukkit.Server` |

`SimplePluginManager` 是**真实实现**（优先级排序、`ignoreCancelled`、异常隔离），不是 stub。

---

## 3. 集成期修掉的 3 处跨域缺口（都不在任何智能体写域内）

| # | 缺口 | 现象 | 处置 |
| --- | --- | --- | --- |
| 1 | rt 编译无 classpath | 手写类引用 `Material/World/Player` 找不到 | `build-java-rt.ps1` 加 `-cp gen-api-classes;deps-cp.txt` |
| 2 | 生成物不在运行时 classpath | 宿主启动 `NoClassDefFoundError` | 构建后把生成物 `.class` **只补缺失**地并入 `java/rt/build/classes` |
| 3 | `Material` 依赖 kyori/guava | `NoClassDefFoundError: net/kyori/adventure/key/Keyed` | 宿主把 `deps-cp.txt` 的 jar 追加进 JVM classpath，**排除 `paper-api-*.jar`** |

第 3 条的"排除 paper-api"是关键：真实 Paper API jar 里有 `org.bukkit.*`，一旦进入 classpath 会**盖掉我们的生成壳**，整个模型失效。

---

## 4. 一处"两份同名类"的隐患（已消除）

`SimplePluginManager` 最初不在白名单内，`gen-api` 生成了同名 stub。虽然合并策略是"只补缺失"让它侥幸没覆盖手写实现，但**不该依赖这种巧合**——已把它加入白名单（11 → 12），`gen-api` 现在完全不生成它。

> 这类隐患的特征：**当前测试全绿，但换一次构建顺序就可能翻车**。

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `bukkit-core` | 手写 12 个 `org.bukkit.**` | `java/rt/src/org/bukkit` | ✅ 自测：优先级序/ignoreCancelled/异常隔离全通过 |
| `bukkit-wire` | EV_BLOCK→Bukkit + 代理 Block/Server | `com/mcchajian/rt`、`java/demo` | ✅ `dispatched=4 cancelled=1` |
| `p5b-verifier` | 8 条断言（含白名单校验） | `scripts/verify-p5b.ps1` | ✅ 8/8 |

---

## 6. 尚未覆盖（P6 起点）

| 缺口 | 影响 |
| --- | --- |
| 只有 `BlockBreakEvent` 一种 Bukkit 事件 | 其他事件类型未映射 |
| `Block`/`Server`/`Plugin` 用**动态代理** | 反射调用开销、`instanceof` 语义与真实对象不同 |
| 无 `HandlerList` / 无 `Event#getHandlers` | 与真实 Bukkit 事件体系仍不同构 |
| 事件异步/线程语义 | 未实现 |
| `BlockBreakEvent` 的 `getPlayer()` 返回 null | 插件做权限判断会 NPE |

---

## 7. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast   # 见 [bukkit]/[demo] bukkit 行
powershell -File scripts/verify-p5b.ps1   # 8/8
powershell -File scripts/ci-local.ps1     # 14/14
```