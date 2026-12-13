# P8b-4a 交付记录 · storeSet 下调用（插件写经 C++）

> 日期：2026-12-09 · CI 扩为 **23 步** · 本轮补齐了"attach 模式写不产生事件"的缺口

---

## 1. 补的是什么缺口

| 模式 | 写路径（改前） | 事件 |
| --- | --- | --- |
| 非挂载 | `McBlock.setType` → `WorldView.setState` → C++ 覆盖层 | ✅ `EV_BLOCK`(type=2) |
| **挂载** | `McBlock.setType` → `StoreView.setState`（**纯 Java 写镜像**） | ❌ **C++ 看不见** |

所以 P8b-3 的 `bl2=3` 只来自 `--store-emit` 的人造种子，**插件的真实写入不产生任何事件**。

## 2. 增量：一个 JNI 下调用

```
Java: NativeBridge.storeSet(x,y,z,state) → C++: mc_jni_storeSet → mc_store_set（入覆盖层）
host: 每 tick 前 mc_store_commit → EV_BLOCK2
```

- 代价：每次写 ≈30 ns（JNI 下行）。写是低频路径（每 tick 个位数），可接受；**读仍是 0 JNI**。
- `McBlock.setType`（挂载）：先派发 `BlockPlaceEvent`（P6b 语义不变）→ `storeSet` → **再** `StoreView.setState` 保证读己之写。

## 3. 实测：事件第一次由**真实写入**驱动

| 项 | 改前 | 改后 |
| --- | --- | --- |
| 挂载 `bl2` | 3（仅种子） | **6**（3 种子 + 3 次真实写） |
| 挂载 `[events] block` | 3 | **0**（demo 写不再走 64³ 覆盖层） |
| 挂载 `[bukkit.json] dispatched` | 8 | **10** |
| 非挂载 | — | **逐字不变**（全部既有行） |

```
[events]  tick=5 block=0 consumed=5 dropped=0 cancelled=0
[events2] bl2=6 consumed=11 sample=(1,-64,1);(5,-59,5);(63,63,63)
[bukkit.json] {"listeners":5,"dispatched":10,"cancelled":1,"exceptions":0}
```

## 4. 非挂载侧零变化

智能体用 diff 证明：非挂载 `40 --fast` 的**全部既有行逐字不变**（`[events] tick=40 block=4 consumed=44`、`[events2] bl2=0 sample=`、`[bukkit.json] 5/10/3/0`…）。写路由只在 `StoreView.isAttached()` 时切换。

---

## 5. 契约与门禁同步（一次性）

`verify-p8b3.ps1` 的 attach 段基线需要整体更新（这是**唯一**受影响的旧门禁）：

| 断言 | 旧 | 新 |
| --- | --- | --- |
| `[events]` | `tick=5 block=3 consumed=8 cancelled=1` | `tick=5 block=0 consumed=5 cancelled=0` |
| `[events2]` | `bl2=3` | `bl2=6` |
| `[bukkit.json]` | `dispatched=8 cancelled=0` | `dispatched=10 cancelled=1` |

更新后 `verify-p8b3` 回到 **7/7**。

> 注意：脚本里有**三处**独立硬编码（行常量、字段断言、`$MountDispatchedExpect`）。只改行常量会让断言继续红——这类"多处同源常量"是门禁维护的常见坑。

---

## 6. 现在的能力边界

| 能做 | 不能做 |
| --- | --- |
| 插件写入 → C++ 覆盖层 → `EV_BLOCK2` → Java 事件（**真实坐标**） | demo 之外的真实玩家/实体写 |
| attach 与非挂载双路径互不干扰 | 退役 64³（仍在用） |
| 读 0 JNI、写 1 次 JNI | 写回 `.mca`（持久化） |

---

## 7. 剩余（P8b-5/6）

| 步 | 内容 |
| --- | --- |
| 5 | 退役 64³（降级为只读自检工具）；`WorldView` 仅保留给非挂载测试 |
| 6 | 集中迁移 g3a/p5a/p6b 的坐标与 `prev` 基线（`prev=20802` → 真实 state） |

---

## 8. 复现

```powershell
$H = ".\build\native\msvc-x64-debug\mcchajian_host.exe"
& $H --store-attach "fixtures\world-20261209\region" --store-area 4 --store-emit 5 --fast | Select-String 'events'
& $H 40 --fast | Select-String 'events'
powershell -File scripts/verify-p8b3.ps1 -SkipBuild -NoRegress   # 7/7（5.3s）
powershell -File scripts/ci-local.ps1                            # 23/23
```