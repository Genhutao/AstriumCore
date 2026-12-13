# 事件系统深修（Paper 比对 Top 2/3）— 2026-12-11 00:20

## 修复前（最危险的静默缺失）
> **458 个事件类，只有 5 种真的派发**
> **450+ 种监听器注册成功、永不回调** —— 插件以为监听上了，实际静默失效
> `PlayerJoinEvent` 只在 tick0 合成一次，真实进服不触发 → join 类插件静默失效

## 修复后

### HandlerList 真实实现（Paper 1.21.11 语义，javap 反汇编）
- `org/bukkit/event/HandlerList.java`：`allLists/getHandlerLists/bakeAll/unregisterAll()/unregisterAll(Plugin|Listener)/register/registerAll/bake/getRegisteredListeners`
- 6 个 `EventPriority` 分槽（EnumMap 自然序 LOWEST→MONITOR）；`bake()` 摊平成有序数组；注册/注销只失效缓存
- 重复登记抛 ISE；`ignoreCancelled` 在 `callEvent` 里真实生效
- `org/bukkit/plugin/RegisteredListener.java`；`EventException`；`Event$Result`
- `SimplePluginManager.call(Event)` 只遍历已 bake 数组 → **派发路径 0 排序 / 0 分配**

### 真实派发事件（12 种，新增 7 种）
`PlayerJoinEvent` / `PlayerQuitEvent` / `PlayerMoveEvent` / `PlayerInteractEvent` /
`BlockBreakEvent` / `BlockPlaceEvent` / `AsyncPlayerChatEvent` / `PlayerCommandPreprocessEvent` /
`WorldLoadEvent` / `WorldSaveEvent` / `WorldUnloadEvent` / `ServerLoadEvent`

**真实进服触发链路**：
```
C++ 连接线程 PlayerRegistry.onJoin
→ 无锁入队
→ Bootstrap.onTick 的 tick 线程 PlayerEventDispatcher.pump()
→ SimplePluginManager.call(PlayerJoinEvent)     ← 守住"tick 线程单生产者"契约
```

### 明确否决（不再静默失败）
| 类 | 处置 |
| --- | --- |
| ~360 个生成壳事件类（`ChunkLoad/ChunkUnload/StructureGrow/InventoryClick/WorldInit`…）| 注册期抛 ISE "HandlerList 不可用（stub）" |
| 41 个无自有静态 `getHandlerList` 的具体事件 | 注册期明确否决 + 缺什么（玩家生命状态机/实体战斗协议源/容器点击协议/chunk ticket/worldgen/多世界）|
| `PlayerChatEvent`（废弃同步聊天）| 明确否决（真实补发接线点在 chat 子系统，写域外）|
| 抽象基类 | 注册即 ISE |

### 性能
- **0 监听器派发（全路径 1,000,000 次）：6.4–8.8 ns/事件**（判据 ≤100 ns，派发路径 0 分配）
- 100 监听器：注册+bake 一次性 25.6 µs；派发 **534–723 ns/事件**（顺序 LOWEST→MONITOR 校验通过）

### 验证
```
[probe] handlerlist priority_order=[LOWEST, LOW, NORMAL, HIGH, HIGHEST, MONITOR] ok=1
[probe] handlerlist ignoreCancelled ok=1 normalFired=2 ignoreFired=1
[probe] handlerlist duplicate_throws=1
[probe] handlerlist bakeAll=ok lists=15
[demo] join player=Alice event=PlayerJoinEvent
[probe] event=PlayerJoinEvent player=Alice priority=MONITOR handlers=2
[probe] event=PlayerQuitEvent player=Alice reason=DISCONNECTED
```

## 遗留（诚实）
1. `PlayerMoveEvent` 每玩家每 tick 合并为最后位置（服务端最终位置语义）
2. `PlayerQuitEvent` 在 tick 线程派发时玩家已 `markOffline`（真实 CraftBukkit 是离线前）
3. tick0 合成 Join 保留（门禁冻结基线依赖），与真实进服事件并存
4. `PlayerInteract` 破块侧无 `entity_id` → 仅"恰好 1 名在线玩家"时派发（0/多人不猜身份）
