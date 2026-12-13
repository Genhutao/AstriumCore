# storeSet 下调用（P8b-4a）

> 状态：**冻结** · 2026-12-09 · 目的：让 attach 模式的插件写**经 C++**，从而产生 `EV_BLOCK2` 事件；非挂载路径完全不变

---

## 1. 现状与缺口

| 模式 | 写路径 | 事件 |
| --- | --- | --- |
| 非挂载 | `McBlock.setType` → `WorldView.setState` → C++ 覆盖层 → `EV_BLOCK`(type=2) | ✅ |
| 挂载 | `McBlock.setType` → `StoreView.setState`（**纯 Java 写镜像**） | ❌ C++ 看不见 |

所以 attach 模式的写**不产生任何事件**。P8b-3 的 `bl2=3` 只来自 `--store-emit` 的人造种子。

## 2. 增量：一个 JNI 下调用

```java
// com.mcchajian.rt.NativeBridge
public static native int storeSet(int x, int y, int z, int state);   // 返回 1=入队成功
```

C++ 侧：`mc_jni_storeSet(env, cls, jint x, jint y, jint z, jint state)`：
- 取得 host 登记的 `mc_chunk_store*`（单例；未挂载返回 0）
- 转调 `mc_store_set(...)`（入覆盖层，不提交）
- 提交发生在 `mc_bridge_begin_tick` 或 host 显式调用（本步保持"host 每 tick 前 commit"）

**代价**：每次写约 30 ns（JNI 下行）。写操作是低频路径（每 tick 个位数），可接受；读仍是 0 JNI。

## 3. host 侧接线

- host 保存 `mc_chunk_store* g_store`（`--store-attach` 时设置）
- `mc_jni_storeSet` 从该单例取 store
- 每 tick 循环开始前调用 `mc_store_commit(g_store)`（若已挂载），使上一 tick 的写入在下一 tick 生效并发事件

## 4. Java 侧

- `NativeBridge.storeSet(...)` 声明 + RegisterNatives 注册（host 加第 4 个方法）
- `McBlock.setType`：**挂载时**改为 `NativeBridge.storeSet(x,y,z,state)`（不再直写镜像）；失败回退 `StoreView.setState`（保证可用）
- `StoreView.getState` 读镜像不变（镜像由 C++ 在装载时生成；写入是否同步到镜像是本步的**待决问题**）

> 待决：C++ 写的是 store 段，Java 读的是**装载时的镜像副本**——两者不会自动同步。
> **v1.1 修订（2026-12-09，审计 A 级发现）**：`storeSet` 返回 0（覆盖层满/未挂载）时，Java 侧**不得**写镜像，必须直接返回并累加 `StoreView.drops()`。
> 原方案"无论成功与否都写镜像"会让镜像与 store **永久分叉**。现方案：成功才写镜像（读己之写保持）；失败则丢弃并计数。
>
> 本步采用最小方案：`storeSet` 成功后，Java 侧**同时写镜像**（保持读己之写），C++ 写 store（保持事件与哈希）。
> 一致性由"两边都写同一个值"保证；镜像与 store 的长期统一留待 P8b-5（退役镜像，改直读 store）。

## 5. 验收（P8b-4a）

| # | 判据 |
| --- | --- |
| 1 | 挂载运行时，demo 的 tick 写产生 `EV_BLOCK2`（`bl2` 从 3 变为 **3 + 写入次数**） |
| 2 | 非挂载运行**逐字不变**（所有既有行） |
| 3 | `storeSet` 下调用次数 = 写入次数（可用计数器打印） |
| 4 | `storeSet` 失败（未挂载）返回 0，不崩 |
| 5 | 回归：除 p8b3（基线随 attach 写变化）外全绿；p8b3 需同步更新 attach 段基线 |

## 6. 不做

- 不改 demo 的写点坐标与次数（只改底层路径）
- 不退役 64³、不动非挂载事件路径
- 不让镜像改直读 store（P8b-5）