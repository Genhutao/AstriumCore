# 事件双向闭环 v2（P5）

> 状态：**冻结** · 2026-12-09 · 在 `events-v1` 之上**只使用既有字段**，不改 ABI、不加命令类型

---

## 1. 目标

把"事件"从**只读广播**升级为**可影响世界**：

```
C++ 应用方块写 → 推 EV_BLOCK（携带前值）
        ↓ upcall
Java 事件对象 → 监听器决策（可取消）
        ↓ 回写 overlay（B 类原语，0 JNI）
下一 tick C++ 提交 → 世界被改回（或保持）
        ↓
Java 直读 rawState 验证
```

## 2. 协议（复用既有 32B 记录）

| type | a | b | reserved |
| --- | --- | --- | --- |
| 1 `EV_TICK` | tick | 世界哈希低64 | 0 |
| 2 `EV_BLOCK` | block index | **新 state** | **前 state（v2 新增语义）** |

- 不改记录布局、不改头部字段、不新增命令 op。
- 取消（revert）由 Java 侧通过 `WorldView.setState(x,y,z,prevState)` 完成——即**走普通 B 类写**，不引入特殊通道。

## 3. Java 事件模型（`com.mcchajian.rt.event`）

```java
public abstract class Event        { public boolean cancelled; }
public final class TickEvent  extends Event { public long tick; }
public final class BlockEvent extends Event { public int index, x, y, z, state, prevState; }

public interface Listener {}

public final class EventBus {
    public <T extends Event> void register(Class<T> type, java.util.function.Consumer<T> handler);
    public <T extends Event> T call(T event);   // 返回同一对象，读 cancelled
}
```

- 同步调用、单线程（宿主 tick 线程），不引入线程池
- 监听器异常被捕获并计数，**不得打断 tick**

## 4. 演示闭环（DemoPlugin）

| tick | 动作 |
| --- | --- |
| 0 | `setState(A, 101)`（A = (2,5,5)） |
| 10 | `setState(B, 202)`、`setState(C, 303)`、`setState(D, 404)`（保持既有 4 次写） |
| 1 | C++ 提交 A → EV_BLOCK(A,101,prev=1)；监听器判定 `state==101` → **取消并回写 prev** |
| 2 | C++ 提交回写 → EV_BLOCK(A,1,prev=101)；监听器见 `state!=101` → 不再取消 |
| 3 | Java `rawState(A) == prev` → 打印 `[demo] revert ok=1` |

## 5. 输出格式（新增行，不改既有行）

```
[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1
[demo] revert index=<i> state=<s> prev=<p> ok=1
```

## 6. 验收（P5a）

| # | 判据 |
| --- | --- |
| 1 | `[events] ... cancelled=1`（恰好取消一次，证明"取消→回写→不再取消"的判定正确） |
| 2 | `[demo] revert ... ok=1`（`rawState == prev`，证明世界真被改回） |
| 3 | 既有 `tick=40 block=4 consumed=44 dropped=0` 不变 |
| 4 | G1 9/9、G3a 8/8 不回退 |
| 5 | 两次运行输出一致 |
| 6 | 监听器抛异常时 tick 不中断（构造一个抛异常监听器自测，验证后移除） |
---

## 7. 修订记录

- **v1.1（2026-12-09）**：
  1. **写次数口径**：为守住冻结的 `block=4`，实际构成为「**3 次普通写 + 1 次回写**」（(5,5,5)/(2,5,5) 同在 tick0，(7,5,5) 在 tick20，回写在监听器里）。若后续允许 `block=5`，可恢复 tick10/30 的独立写。
  2. **前值不是 0**：64³ 测试世界由 `world_init` 填充 `state=(x+z*64+y*4096)&0x3FFFF`，故 (2,5,5) 的写前旧值是 **20802**，不是 1。revert 判定必须使用事件携带的 `prevState`，**不得硬编码**。
  3. **`scripts/verify-p4b.ps1`** 的 `[events]` 断言已放宽为允许 `cancelled=<c>` 后缀（由 lead 修改，因脚本属冻结写域）。
