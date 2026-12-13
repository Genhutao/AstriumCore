# 句柄统一 v1（P6d）

> 状态：**冻结** · 2026-12-09 · 目标：消掉 `getWorld()==null` 与"Player 是代理、Entity 是真实类"的不一致
> 2026-12-10 修订：按**实际实现**修订 `McWorld` 的出生点与世界元数据（时间/天气/种子）两类条目；
> 其余历史描述保持原文、本次未做逐条评审。另注：`McWorld` 未实现方法自 Task-121 起按
> 「禁止返回编造值」改为**诚实 UOE**（不再一律安全默认），该策略变化不改变本契约的句柄统一语义，
> 现状清单见 `docs/项目状态-2026-12-10.md` §六。

---

## 1. 增量

| 项 | 变化 |
| --- | --- |
| `com.mcchajian.rt.bukkit.McWorld` | **真实类** `implements org.bukkit.World`：`getName()="world"`、`getUID()` 固定、`getSpawnLocation()` **读真实 `level.dat` 的出生点**（经典 `SpawnX/SpawnY/SpawnZ`+`SpawnAngle`，新式 `spawn.pos`+`spawn.yaw`；无数据时回退本契约既有默认 `(0,64,0)`）、`getMinHeight()=-64`、`getMaxHeight()=320`、`getBlockAt(int,int,int)` 返回 `McBlock`；其余方法安全默认（不抛异常） |
| `McWorld` 世界元数据 | `getTime()`/`getFullTime()`/`hasStorm()`/`isThundering()`/`getSeed()` **真实实现**：读 `<world>/level.dat`（gzip NBT；经典 `Time`/`DayTime`/`raining`/`thundering`/`RandomSeed` 与新式 `game_rules`/`spawn`/`WorldGenSettings.seed` 两套字段都支持；路径取 `-Dmcchajian.levelDat`/`MCCHAJIAN_LEVEL_DAT`，或 `-Dmcchajian.worldDir`/`MCCHAJIAN_WORLD_DIR` + `/level.dat`）；读不到时**抛 UOE 并写明缺什么**（不返回 0/false 冒充数据）。注意读的是**磁盘快照**（存档最后保存值），不是每 tick 实时值。 |
| `com.mcchajian.rt.bukkit.McPlayer` | **真实类** `extends McEntity implements org.bukkit.entity.Player`：`getName()="McPlayer"`、`isOnline()=true`、`getWorld()` 返回 `McWorld`、`getLocation()` 的 world 非 null；其余方法安全默认 |
| `McEntity.getWorld()` | 返回所属 `McWorld`（构造时注入） |
| `Location.getWorld()` | 由 `McPlayer/McEntity` 构造时传入 → **不再为 null** |

`Player` 代理与 `BukkitBridge.PlayerHandler` 一并移除。

## 2. 输出（只新增行，不改既有行）

```
[world] handle=McWorld name=world min=-64 max=320
[player] handle=McPlayer name=McPlayer world=world loc=(3.5,5.0,5.5)
```

既有行**逐字不变**：`[demo] join player=McPlayer event=PlayerJoinEvent`、`[demo] bukkit ...`、`[demo] place ...`、`[demo] place-revert ...`、`[demo] damage ...`、`[demo] death ...`、`[entity] ...`、`[entity.json]`、`[bukkit]`、`[bukkit.json]`、`[events]`、`[demo] revert`、`[world] tickcommit`、`[hold] getType ...`、`G1-OK`。

事件计数**不变**（`[bukkit.json]` 仍 5/10/3/0，`[entity.json]` 仍 2/4/2/1/1）。

## 3. 验收（P6d）

| # | 判据 |
| --- | --- |
| 1 | `[world] handle=McWorld name=world min=-64 max=320` |
| 2 | `[player] handle=McPlayer name=McPlayer world=world loc=(3.5,5.0,5.5)` |
| 3 | `Location.getWorld()` 非 null（由 `[player]` 行体现；并在 spec 写明如何人工核验） |
| 4 | `[bukkit.json]`/`[entity.json]` 与 P6c 完全相同（**无新事件**） |
| 5 | 既有全部行逐字不变 |
| 6 | 两次运行一致 |
| 7 | 回归：g1/g3a/p5a/p5b/p6a/p6b/p6c 全绿（-NoRegress） |

## 4. 限制

- `McWorld.getBlockAt` 返回 `McBlock`（已存在），但**世界尺寸仍为 64³ 测试世界**，与 `chunk-store` 的真实世界未打通（P7 之后）
- 实体/玩家仍不在 C++ 世界内：位置只在 Java、无 AI/碰撞/持久化
- `Player` 的背包/经验/游戏模式等方法仍返回安全默认