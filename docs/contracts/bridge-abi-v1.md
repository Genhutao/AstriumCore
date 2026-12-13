# Bridge ABI v1（冻结）

> 状态：**冻结** · 冻结日期 2026-12-09 · 版本号 1
> 权威定义：`native/include/mcchajian/bridge/abi.h`
> 变更规则：版本号 +1、全量回归、架构签字（见 `多Agent协作规划.md` §3）

## 1. 内存布局

```
base + 0     : mc_bridge_header（128 B，全 uint64 字段）
base + 128   : 命令环 ring（capacity × 32 B，capacity 为 2 的幂）
base + ...   : 事件环 events（capacity × 32 B）
```

头部偏移（字节，全部固定）：

| 偏移 | 字段 | 写入方 |
| --- | --- | --- |
| 0 | `abi_version` | 创建时 |
| 8 | `total_bytes` | 创建时 |
| 16 | `tick_index` | 宿主 `begin_tick` |
| 24 | `events_pushed` | 宿主 |
| 32 | `commands_pushed` | Java（release 发布） |
| 40 | `commands_consumed` | 宿主（release 发布） |
| 48 | `event_capacity` | 创建时 |
| 56 | `event_offset` | 创建时 |
| 64 | `ring_capacity` | 创建时 |
| 72 | `ring_offset` | 创建时 |
| 80 | `ring_record_size` | 创建时（=32） |
| 88 | `heartbeat_us` | 宿主（可选） |
| 96–127 | 保留 | —— |

## 2. 记录格式

命令 `mc_command`（Java → C++）：`op(8) a(8) b(8) seq(8)`

| op | 含义 | a | b |
| --- | --- | --- | --- |
| 1 `CMD_LOG` | P0 冒烟：宿主打印并丢弃 | tick | 0 |

事件 `mc_event`（C++ → Java）：`type(8) a(8) b(8) reserved(8)`

| type | 含义 | a |
| --- | --- | --- |
| 1 `EV_TICK` | 每 tick 一个 | tick |

## 3. 并发协议

- **单生产者 / 单消费者**：Java 只在自己的 tick 线程写命令环；宿主只在 upcall 返回后消费。
- **发布**：生产者写完整记录后，`commands_pushed = tail + 1`（release）。
- **消费**：宿主读 `commands_pushed`（acquire），逐条读记录，最后 `commands_consumed = head`（release）。
- **容量**：环形下标用位与 `seq & (capacity - 1)`；容量必须为 2 的幂。
- **背压**：环满时 Java 侧 `submit()` 返回 `-1`（不阻塞、不覆盖）。

## 4. JNI 面（P0 唯一允许的跨边界调用）

类 `com.mcchajian.rt.NativeBridge`，由宿主用 `RegisterNatives` 绑定（**不使用 `System.loadLibrary`**）：

| Java 方法 | 签名 | 语义 |
| --- | --- | --- |
| `abiVersion()` | `()I` | 返回 `MC_BRIDGE_ABI_VERSION` |
| `readTicks()` | `()J` | 返回 `header.tick_index`（JNI 下行，证明桥可达） |
| `submit(op,a,b)` | `(JJJ)J` | 写命令环，返回 `seq`；满则 `-1` |

## 5. Java 侧启动契约

```java
package com.mcchajian.rt;

public interface McPlugin { void onTick(long tick); String name(); }

public final class Bootstrap {
    public static void start(long baseAddress);  // C++ 调用：校验 ABI、加载插件
    public static void onTick(long tick);        // C++ 每 tick 上调用（upcall）
    public static void shutdown();               // C++ 退出前调用（可选）
}
```

宿主调用顺序：

```
bridge_create → RegisterNatives → Bootstrap.start(base) → 循环 { begin_tick; Bootstrap.onTick; drain_commands } → Bootstrap.shutdown → destroy
```

## 6. 验收（G1）

| # | 判据 | 证据 |
| --- | --- | --- |
| 1 | C++ 创建 JVM 并加载插件 | 宿主输出 `[host] plugin=...` |
| 2 | 插件收到 tick | Java 输出 `pluginTicks=N` |
| 3 | 插件调到 native API 并取到值 | Java 输出 `nativeReadTicks=N-1` |
| 4 | Java 命令被宿主消费 | 宿主输出 `commands_drained=N/20` |
| 5 | ABI 一致 | 两侧 `abi_version` 均为 1 |
| 6 | 收尾干净 | 进程退出码 0，总耗时 < 30s |