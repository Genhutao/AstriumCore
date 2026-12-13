# P4b 交付记录 · 事件桥 + 方块实体

> 日期：2026-12-09 · 门禁：**P4b 通过 7/7** · CI 扩为 **12 步**
> 执行方式：3 智能体并行（C++ 事件 / Java 消费 / 方块实体）+ 1 验收 + 集成复跑

---

## 1. 结论

| P4b 判据 | 结果 | 实测 |
| --- | --- | --- |
| 每 tick 一条 EV_TICK | ✅ | `[events] tick=40` |
| 方块写 → EV_BLOCK | ✅ | `block=4`（tick 0/10/20/30 各一次写） |
| 消费计数 | ✅ | `consumed=44`（40 + 4） |
| 无丢包 | ✅ | `dropped=0` |
| EV_TICK 携带世界哈希 | ✅ | 装载世界时 `b=0x1194D730C7995FD2`；未装载为 0 |
| 方块实体 | ✅ | fixture `total=0`（真实为空）；合成档 `total=3 / with_items=2 / with_text=1` |
| 回归 | ✅ | G1 9/9、G3a 8/8、P3a/b/c、P4a 全绿 |

---

## 2. 事件协议落地（未改 ABI v1）

| 字段 | 偏移 | 用途 |
| --- | --- | --- |
| `events_pushed` | 24 | C++ release 发布 |
| `events_consumed` | **104（reserved[1]）** | Java release 发布 |
| `events_dropped` | **112（reserved[2]）** | C++ 累计丢包 |

- `EV_TICK(1)`：`a=tick`、`b=` 世界哈希低 64 位（装载时缓存到 world 头 reserved 区，未装载为 0）
- `EV_BLOCK(2)`：`a=index`、`b=state` —— `begin_tick` 提交覆盖层时**每条应用记录一条**
- 环满 → **丢弃并计数**，绝不覆盖未消费记录

**Java 侧 0 分配**：复用 768 个 long 的缓冲，`drain(long[], int)` 读 `[consumed, pushed)`，处理后 flush `consumed`。

---

## 3. 一个被智能体拦下的真实冲突

`main.cpp` 原本在 `begin_tick` 之后**又手动推了一条 EV_TICK**。若 `begin_tick` 也推（契约要求），每 tick 会有 2 条 → Java 读到 80 而不是 40。

| 方案 | 内容 | 取舍 |
| --- | --- | --- |
| A（采纳） | 删除 host 的手动 push，`begin_tick` 唯一生产者 | 语义最干净 |
| B（否决） | 在 `push_event` 里做"同 tick 去重" | 会让事件语义长期含糊 |

事故如果留到验收，会表现为"计数翻倍"，但更糟的是**去重逻辑会永久留在核心里**。智能体主动上报冲突、拒绝自行绕过——这正是契约先行的价值。

---

## 4. 方块实体

| 项 | 结果 |
| --- | --- |
| fixture（真实存档） | `total=0`（4×4 区域 16 区块的 `block_entities` 全为空） |
| 合成档（真实 NBT + 注入 3 条） | `total=3 with_items=2 with_text=1`，sample `chest x=1 y=-60 z=2 items=3` |
| 解析字段 | `id`、`x/y/z`、容器 `Items` 计数、告示牌 `front_text.messages`（兼容旧 `Text1..4`） |

**fixture 为 0 是真实结果**：智能体独立解码核对了 676 个区块的 `block_entities`，全部为空。于是它自己构造了合成档补测非零路径——这是"允许为 0 但必须证明解析没坏"的正确做法。

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `events-native` | 事件生产 + 丢包 | `bridge.cpp`、`worldload.cpp` | ✅ 44/44，丢包 10/10 验证 |
| `events-java` | EventRing + 消费 | `java/rt/src`、`java/demo/src` | ✅ 0 分配，`consumed=44` |
| `block-entities` | 方块实体 | `blockentity.cpp` | ✅ 合成档 3 条 |
| `p4b-verifier` | 7 条断言 | `scripts/verify-p4b.ps1` | ✅ 7/7 |

集成方：裁决 EV_TICK 冲突（方案 A）、删 host 重复 push、两次 CLI 参数扩展、接 CI 第 12 步。

---

## 6. 尚未覆盖

| 缺口 | 影响 | 下一步 |
| --- | --- | --- |
| 事件 → Bukkit 事件对象 | 现在是自定义事件环，尚未映射到 `PlayerJoinEvent` 等 | P5：事件字典 + Java 分发 |
| 方块实体内容展开 | 只有计数，无物品/文本内容 | P4c |
| 区块池 → Java 视图 | `WorldView` 仍读 64³ | P5 |
| 区块卸载/动态加载 | 只装载不淘汰 | P5 |

---

## 7. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast        # [events] tick=40 block=4 consumed=44 dropped=0
.\build\native\msvc-x64-debug\mcchajian_host.exe --store-load "fixtures\world-20261209\region" --store-area 4 --blockentities
powershell -File scripts/verify-p4b.ps1   # 7/7
powershell -File scripts/ci-local.ps1     # 12/12
```