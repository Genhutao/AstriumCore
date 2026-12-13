# 用户实测 3 个 bug 的修复记录（2026-12-11）

## 用户报告（原文）
> "我看下来侧插火把有问题，红石整个体系有问题，指令有问题，全都不能用"

## 三个 bug 的定性 + 修复

### ① 侧插火把 —— ✅ 已修（`fix-place-face2`）
**根因**：`placeHeldBlock()` 只取 `defaultState`，**完全忽略 `face/yaw`**。
**改前实测证据**（同一探针对同一支撑方块 6 个面各放一次）：
```
face=1 → new_state=3169 (TORCH)
face=2 → new_state=3169
face=3 → new_state=3169
face=4 → new_state=3169
face=5 → new_state=3169
face=0 → new_state=3169
⇒ 6 个面全部 3169（立地火把），bug 实锤
```
**修复后**（真实协议客户端，含 `Set Compression`/zlib）：
| face | state | 含义 |
| --- | --- | --- |
| UP | 3169 | TORCH 立地 |
| NORTH | **3170** | WALL_TORCH[facing=north] |
| SOUTH | **3171** | WALL_TORCH |
| WEST | **3172** | WALL_TORCH |
| EAST | **3173** | WALL_TORCH |
| DOWN | **REJECTED** | 不扣物品（vanilla 语义） |

**拉杆**：`floor yaw=180 → 6571 (FLOOR,north)`、`wall face=NORTH → 6579 (WALL,north)`、`floor yaw=0 → 6573 (FLOOR,south)` —— **yaw 真生效**

**权威来源（铁律第四条）**：新探针 `tools/codegen/lootgen/probe/PlacementProbe.java` 真实调用 NMS `getStateForPlacement`（fake Level 用 `Unsafe.allocateInstance` 绕过构造器）
→ 导出 **24 物品 × 6 面 × 4 yaw 桶** → `reference/mcdata/placement_rules.json` + 生成的 `PlacementStateTable.java`
**反汇编依据**：`WallTorchBlock.getStateForPlacement` 遍历 `getNearestLookingDirections()` + `canSurvive`；`StandingAndWallBlockItem.getPlacementState` 按 `attachmentDirection` 在 standing/wall 间选

**性能**：place 235.1 µs → **231.3 µs**（快 2%）

**诚实边界**：规则是"面→state"映射，world-context 只模拟"空气世界 + 被点击方块实心"（玩家站方块旁放的常见场景）；`canSurvive` 以被点击方块为支撑

### ② 红石 —— 🟡 进行中（`redstone-minimal`）
**定性**：之前被 3 个 agent 判"明确否决"，理由是"需要完整 tick 状态机"。
**但否决理由已过期** —— `wire-blockupdates` 已把方块刻引擎接进 tick 循环：
```
6 邻居 FIFO 更新队列 + 去重表 + 延迟刻最小堆 + 同 tick 递归上限 K=8
+ mc_world_updates_install_torch_support_rule（已装 1 个真实规则）
性能：100/1000 活跃 = 28.9 / 233.2 µs
```
**所以红石不是做不到，是没人重算过成本。** 正在基于该引擎实现最小可用红石（红石线 15 级衰减 / 拉杆 / 按钮 / 红石灯）。

### ③ 指令 —— ✅ 已修（`fix-command-dispatch`）+ 🟡 视觉同步进行中
**根因（死代码）**：`play_command_dispatch_available()` 硬编码 `return false`：
```cpp
if (!play_command_dispatch_available(&why)) {   // 永远 true
    reply = "命令未实现（命令子系统未就绪）: /" + name;
    return true;      // ← 每次都从这里返回
}
// 注释自己写着"当前不可达"
```
**这个理由已过期** —— `command-exec` 早已交付 86 个命令 + 12 个真实执行器。

**修复后真实客户端实测**：
| 命令 | 客户端回执 | 状态真变 |
| --- | --- | --- |
| `/gamemode creative` | `Set own game mode to Creative mode` | SURVIVAL → **CREATIVE** |
| `/time set day` | `Set the time to 1000` | `world_time=6281→1000` + 客户端收 `0x6F` |
| `/tp 100 64 100` | `Teleported CmdProbe to 100, 64, 100` | 实体池坐标真变 |
| `/seed` | `Seed: [2357701890557313181]` | 真实 level.dat |
| `/list` / `/help` / `/nope` | vanilla 文案 | — |

`play stats: commands=7 executed=7 unavailable=0` —— **没有一条落到"未执行"分支**

**关键技术**：`CapturingCommandSender` 用 **Player 动态代理**包装 `McPlayer`，保证命令执行器里 `sender instanceof Player` 成立

**残留（进行中）**：`/gamemode` 客户端 HUD 不刷新（缺 `Player Info Update(0x44)` + `Abilities(0x3E)`）；`/tp` 客户端不动（缺 `Synchronize Player Position(0x46)`）

## 教训：这 3 个 bug 同属一类

**"看起来实现了，实际走的是默认/占位/死代码路径"** → 归纳成 8 个**缺陷原型**，见 `docs/缺陷原型与系统化审查.md`：
A 死代码路径 · B 默认值代替计算值 · C 单例代替按实体路由 · D 一次性/未调用 ·
E 先写后判 · F 无护栏 · G 局部最优 · H 子系统否决理由过期

**"H 类最容易被低估"** —— 否决理由随时间腐烂（红石就是例子）。
