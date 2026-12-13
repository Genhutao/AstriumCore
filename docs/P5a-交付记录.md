# P5a 交付记录 · 事件双向闭环

> 日期：2026-12-09 · 门禁：**P5a 通过 7/7** · CI 扩为 **13 步**
> 执行方式：2 实现智能体并行 + 1 验收智能体 + 集成复跑

---

## 1. 结论：事件第一次能**改变世界**

```
[demo] revert index=20802 state=20802 prev=20802 ok=1
[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1
```

| 判据 | 结果 |
| --- | --- |
| 事件携带前值 | ✅ `prev=20802`（来自事件，非硬编码） |
| 监听器可取消 | ✅ `cancelled=1` |
| 取消真的改了世界 | ✅ `rawState == prev`（`ok=1`） |
| 不震荡 | ✅ 恰好取消 1 次（回写产生的第二条 `b=prev` 不再命中条件） |
| 无丢包 | ✅ `dropped=0` |
| 回归 | ✅ G1 9/9、G3a 8/8、P3/P4 全绿 |

---

## 2. 闭环时序（真实执行）

| tick | 发生 |
| --- | --- |
| 0 | 插件写 `(5,5,5)=12345`、`(2,5,5)=101`（同 tick 两次 B 类写） |
| 1 | C++ 提交 → `EV_BLOCK(20802, 101, prev=20802)`；监听器 `state==101` → `cancelled=true` + `setState(20802)` 入覆盖层 |
| 2 | C++ 提交回写 → `EV_BLOCK(20802, 20802, prev=101)`；监听器 `state!=101` → 不取消（避免震荡） |
| 3 | `WorldView.rawState(2,5,5) == 20802` → `[demo] revert ok=1` |

**整条链路 0 次 JNI**：事件走内存环，回写走 overlay（B 类原语），验证走 `Unsafe` 直读。

---

## 3. 一个关键数字：prev 为什么是 20802

64³ 测试世界由 `world_init` 填充 `state = (x + z*64 + y*4096) & 0x3FFFF`，所以 (2,5,5) 的写前旧值是 **20802**，不是 0 也不是 1。

智能体的第一版按契约字面写死 `prev=1`，被我拦下——**前值必须来自事件携带的 `reserved`**。这不是细节：如果硬编码，测试只证明"我们改回去了"，而不是"我们按事件携带的真实前值改回去了"。

契约已修订（events-v2 v1.1）：明确"revert 判定必须用事件携带的 prevState，不得硬编码"。

---

## 4. 写次数与 `block=4` 的口径

取消回写本身会产生一条 `EV_BLOCK`。为守住冻结基线 `block=4`：

```
3 次普通写（tick0 两次 + tick20 一次） + 1 次回写 = 4 条 EV_BLOCK
```

代价是 tick10/30 的独立写被挤掉。若后续允许 `block=5`，可恢复。

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `events-prev` | `EV_BLOCK.reserved` = 旧 state | `bridge.cpp` | ✅ 链式旧值跟踪（同批重复 index 取前一条新值） |
| `events-bus` | 事件模型 + 总线 + 闭环演示 | `java/rt/src`、`java/demo/src` | ✅ `cancelled=1`、`revert ok=1` |
| `p5a-verifier` | 7 条断言（含"非真空"验证） | `scripts/verify-p5a.ps1` | ✅ 7/7 |

集成方：拦截 `prev=1` 硬编码、放宽 P4b 断言以兼容 `cancelled=` 后缀、契约 v1.1、接 CI 第 13 步。

---

## 6. 尚未覆盖

| 缺口 | 影响 | 下一步 |
| --- | --- | --- |
| 事件映射到 Bukkit 事件类型 | 现在是自定义 `BlockEvent`，不是 `org.bukkit.event.block.BlockBreakEvent` | P5b：事件字典 + 生成的事件类 |
| 监听器注册走插件 API | 现在是 `Bootstrap.eventBus()`，不是 `PluginManager` | P5b |
| 事件优先级 / ignoreCancelled | 未实现 | P5b |
| 区块池 → Java 视图 | `WorldView` 仍读 64³ | P5c |

---

## 7. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast | Select-String 'events|revert'
powershell -File scripts/verify-p5a.ps1     # 7/7
powershell -File scripts/ci-local.ps1       # 13/13
```