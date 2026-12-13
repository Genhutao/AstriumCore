# Bukkit 事件子集 v3（P6b 增量）

> 状态：**冻结** · 2026-12-09 · 不改 C++ 事件协议；继续用 Java 侧合成/触发

---

## 1. 增量

| 项 | 变化 |
| --- | --- |
| `org.bukkit.event.block.BlockPlaceEvent` | 手写：`extends BlockEvent implements Cancellable`；构造 `(Block placed, Block placedAgainst, Player)`；`getBlockPlaced()/getBlockAgainst()/getPlayer()` |
| `org.bukkit.Location` | 从生成物改为**手写真实类**（生成壳的构造器抛异常，无法实例化）：`(World,x,y,z)`、`(World,x,y,z,yaw,pitch)`；`getX/Y/Z`、`getBlockX/Y/Z`、`getWorld`、`getYaw/Pitch`、`clone`、`distance`、`add` |
| `Player` 句柄 | **仍用动态代理**（`org.bukkit.entity.Player` 是生成的大接口），但 `getLocation()` 返回**真实 `Location`**（世界为 null） |
| `Block#setType(Material)` | 语义升级：先触发 `BlockPlaceEvent`；被取消则**不写入**（返回 false 语义由调用方判 `WorldView` 值） |

> `World` 仍不可用（生成的大接口），`Location.getWorld()` 返回 null —— 明确写进限制。

## 2. 输出与基线

```
[bukkit] listeners=3 dispatched=6 cancelled=2 exceptions=0
[demo] place event=BlockPlaceEvent cancelled=1
[demo] place-revert coord=3,5,5 ok=1
```

计数来源：

| 事件 | 次数 | 取消 |
| --- | --- | --- |
| `BlockBreakEvent`（来自 4 条 EV_BLOCK） | 4 | 1（既有 P5a/P5b 逻辑） |
| `PlayerJoinEvent`（tick 0 合成） | 1 | 0 |
| `BlockPlaceEvent`（tick 5 `setType` 触发） | 1 | **1** |

`listeners` 3 = `onBreak` + `onJoin` + `onPlace`。

**既有 `[events]` 行不变**（`tick=40 block=4 consumed=44 dropped=0 cancelled=1`）。

## 3. 验收（P6b）

| # | 判据 |
| --- | --- |
| 1 | `[bukkit] listeners=3 dispatched=6 cancelled=2 exceptions=0` |
| 2 | `[demo] place event=BlockPlaceEvent cancelled=1` |
| 3 | `[demo] place-revert coord=3,5,5 ok=1`（世界值未被改变：取消生效） |
| 4 | `[demo] join ...`、`[demo] bukkit ...`、`[events]`、`[demo] revert`、`[world] tickcommit` 全部不变 |
| 5 | 两次运行一致 |
| 6 | 回归：g1/g3a/p5a/p5b/p6a 全绿（-NoRegress） |

## 4. 白名单

新增两项 → **15 项**：

```
org.bukkit.Location
org.bukkit.event.block.BlockPlaceEvent
```