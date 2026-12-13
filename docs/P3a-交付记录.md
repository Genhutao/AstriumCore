# P3a 交付记录 · 方块注册表 + Anvil 只读

> 日期：2026-12-09 · 门禁：**P3a 通过 7/7** · CI 扩为 **8 步（57.7 s）**
> 执行方式：2 实现智能体并行 + 1 验收智能体 + 集成复跑 · 期间修复第三方库阻塞 1 次

---

## 1. 结论

| P3a 判据 | 结果 | 实测 |
| --- | --- | --- |
| 注册表规模 | ✅ | 1,166 方块 / **29,671 状态** |
| 全量自检 | ✅ | `blocks=1166/1166 states=29671/29671 errors=0`，`stone=954`，`air=19` |
| 生成确定性 | ✅ | C++ 与 Java 产物两次生成 **SHA-256 一致** |
| 真实存档解码 | ✅ | `chunks=144 read=144 sections=3456 blocks=14,155,776` |
| 调色板全部命中 | ✅ | `unresolved=0` |
| 状态范围合法 | ✅ | `max_state=85 < 29671` |
| 语义自证（基岩层） | ✅ | `bedrock_ok=1` |
| 回归 | ✅ | G1 9/9、G3a 8/8 不回退 |

---

## 2. 注册表落地

| 产物 | 规模 | 说明 |
| --- | --- | --- |
| `native/gen/block_registry.gen.cpp` | 4,834 行 / 331 KB | names 池（1166×8B）、ranges（1166×12B）、attrs（1166×12B）、`state_to_block` u16[29671] ≈ **58 KB** |
| `java/rt/src/com/mcchajian/rt/BlockRegistry.java` | 1,810 行 / 94.6 KB | 名字数组 + HashMap + 6 个 int[1166]；**二分 ranges，零 JNI** |
| `tools/regigen/gen_registry.py` | 构建期工具 | 按 name 排序输出；头注释写数据源 sha256（`894b9267…8a47`） |

**为什么 Java 不用 JNI 查表**：29,671 项跨边界传输没有意义；Java 侧只服务 API 展示与事件参数（低频），热路径全在 C++。两边由**同一份数据源、同一排序**生成，因此天然一致。

**一处实现修正**：初版在 Java 里对"名字序"的 ranges 直接二分，而该数组并非按 state 升序，导致 state>0 全落到 air。改为对"按 minState 排序的索引数组"二分。这类"看起来对、全量错"的 bug 只有全量自检能抓。

---

## 3. Anvil 只读落地

```
_testserver/world/region/r.0.0.mca（真实 Paper 1.21.11 存档）
  ├─ 位置表 144 个非零项 → 全部解析成功
  ├─ 每区块 24 段（Y=-4..19）→ 3,456 段
  ├─ 全量解码 14,155,776 方块（含 air）
  ├─ 调色板：air / bedrock / dirt / grass_block → unresolved=0
  └─ 基岩层校验通过 → bedrock_ok=1
```

实现链：容器解析 → **miniz v3** 解压（zlib/gzip/raw/none）→ NBT 子集解析 → `sections/block_states/palette/data` → 位宽 `bits=max(4,ceil(log2 n))`、`perLong=64/bits`、`idx=(y*16+z)*16+x` → 名字 → 注册表 → defaultState。

**为什么 `bedrock_ok` 是强证据**：基岩层要求 Y 序、位宽、`perLong`、坐标序、调色板索引全部正确才可能整层一致——任一处错，底层就会混入泥土/空气。这是在缺少第二实现可比对时最硬的语义自证。

---

## 4. 契约 v1.1 修订（两处，均由实测暴露）

| 处 | 原文 | 修订 |
| --- | --- | --- |
| `anvil-read-v1` §4 | "y∈[-64,-60] 全为基岩" | 实测存档是**超平坦**（仅 y=-64 整层基岩）→ 改为"底部段世界 y=-64 整层 256 格全为 bedrock" |
| `registry-v1` §2 | "越界 → 0（air）" | 名字排序后 air 索引是 **19** → 改为"越界 → air 的块索引"，语义不变 |

> 契约不是一次写对的，是**被实测校正**的。这两处修订都记在文档里，避免下次有人按旧字面去实现。

---

## 5. 集成期修复的阻塞

**miniz 被 vendor 成了 v3 拆分版**（`miniz.c` 只是 zlib 兼容包装层），缺 8 个文件，整个 native 构建在 miniz 目标即失败。

| 处置 | 内容 |
| --- | --- |
| 补齐 | `miniz_common.h`、`miniz_tdef.{h,c}`、`miniz_tinfl.{h,c}`、`miniz_zip.{h,c}` |
| 手写 | `miniz_export.h`（上游由 CMake 生成；raw 拿到的是 404 文本，改为等价空定义 `MINIZ_EXPORT`/`MINIZ_NO_EXPORT`） |
| 解死锁 | 临时 stub `_anvil_stub.cpp` 让注册表侧能独立链接；anvil 落地后已删除 |

**教训**：vendor 第三方库时，"目录里有 .c/.h"不等于"能编译"——必须**立即做一次空构建验证**，否则阻塞会在并行下游才暴露。

---

## 6. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `registry-gen` | 注册表生成 + 自检 | `tools/regigen`、`native/gen`、`java/rt` | ✅ 1166/29671，selftest PASS |
| `anvil-reader` | Anvil 容器 + 解压 + NBT + 解码 | `native/src/bridge/anvil.cpp` | ✅ 144 区块 / bedrock_ok=1 |
| `p3a-verifier` | 7 条断言 | `scripts/verify-p3a.ps1`、`tools/verify` | ✅ 7/7 |

集成方：修 miniz、加临时 stub 与解死锁、写两个 CLI 分支、校正契约、把 P3a 接入 CI 第 8 步。

---

## 7. 尚未覆盖

| 缺口 | 影响 | 下一步 |
| --- | --- | --- |
| 方块属性（Properties） | 目前 palette → defaultState，**忽略 facing/waterlogged 等** | P3b：状态解析 |
| 区块写入世界 | 只解码进统计，未落到 64³ 世界 | P3b：区块池 + 坐标映射 |
| 差分框架 | 仍未与 Paper 双跑比对 | P3c：逐 tick 状态哈希 |
| 亮度/生物群系/高度图 | 未读取 | P4 |

---

## 8. 复现

```powershell
powershell -File scripts/gen-registry.ps1 -Verify   # 生成确定性
.\build\native\msvc-x64-debug\mcchajian_host.exe --reg-selftest
.\build\native\msvc-x64-debug\mcchajian_host.exe --anvil "_testserver\world\region\r.0.0.mca"
powershell -File scripts/verify-p3a.ps1            # 7/7
powershell -File scripts/ci-local.ps1              # 8/8（57.7s）
```