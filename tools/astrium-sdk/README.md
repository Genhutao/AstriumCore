# Astrium 原生插件 SDK（C ABI v1）

Astrium 的**第一支柱原生扩展**：插件是一个普通 DLL，导出 3 个 `extern "C"` 函数；
宿主在 tick 线程**直接调用 C 函数指针**派发事件 —— 不经过 JVM、不经过 Java 分发表、
不做参数封送。插件里可以调宿主的方块读写 / tick / 日志 API，全部是进程内直接调用。

```
Java 插件   ──► JNI 往返 + 封送           ≈ 90 ns/次   （任务给定基线）
影子类+分发表 ──► Java 分发表 + 转发       ≈ 75 ns/次   （任务给定基线）
原生插件    ──► C 函数指针直接调用        ≈ 2.5–3.4 ns/订阅者  （本仓库实测，见 §7）
```

> 铁律：**功能不因性能目标而删减**。做不到的能力保留接口 + 返回明确错误码
> （`ASTRIUM_ERR_NOT_IMPLEMENTED`），实现时只填实现、不改 ABI 版本。见 §4.2。
> **SIMD 批量 API（`ASTRIUM_CAP_SIMD_BATCH`）自 v1.1 起已实现**：读路径按区块/段
> 分组 + AVX2 连续同段向量化（可标量回退），返回码与逐元素状态见 §4.6。

---

## 1. 目录结构

```
native/include/astrium/plugin.h    稳定 C ABI（插件唯一需要包含的头）
native/src/astrium/host.{h,cpp}    宿主加载器 / 派发器 / 热重载 / 事件泵
native/src/astrium/bench.{h,cpp}   宿主侧派发 / block_get / 批量 API 微基准
native/src/astrium/batch.{h,cpp}   批量方块 API 内核（分组 + AVX2 读向量化 + 标量回退）
tools/astrium-sdk/
  build.ps1                        用 MSVC cl /LD 编译全部示例（/W4 /WX）
  sample/hello_plugin.c            订阅 BLOCK_BREAK，50% 概率取消
  sample/tick_plugin.c             每 tick 调 tick_index + block_get，统计
  sample/bench_plugin.c            基准用的空回调订阅者
  sample/batch_plugin.c            批量 API 样例：区域方块分布 + 错误码 + 写回校验
  sample/bad_abi.c                 负例：ABI=2
  sample/bad_noexports.c           负例：缺导出符号
  sample/bad_init.c                负例：init 返回 7
  out/                             构建产物（每个子目录都是一个合法的 --astrium-plugins 目标）
```

---

## 2. 快速开始

```powershell
# 1) 编译宿主（官方构建目录）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build-native.ps1

# 2) 编译示例插件（输出到 tools\astrium-sdk\out\*）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\astrium-sdk\build.ps1

# 3) 加载插件跑 40 tick
build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast `
    --astrium-plugins tools\astrium-sdk\out\good

# 4) 端到端方块事件演示（真实 store 写入 -> commit -> 派发 -> 取消 -> 回滚）
build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast `
    --store-attach fixtures\world-20261209\region --store-area 4 `
    --astrium-plugins tools\astrium-sdk\out\good --astrium-demo

# 5) 性能基准（不需要 JVM）
build\native\msvc-x64-debug\mcchajian_host.exe --store-load fixtures\world-20261209\region `
    --astrium-plugins tools\astrium-sdk\out\bench --astrium-bench 5000000

# 6) 批量 API 样例：扫描 16x16x8 区域统计方块分布（AVX2 快路径 + 逐格交叉验证）
build\native\msvc-x64-debug\mcchajian_host.exe 4 --fast `
    --store-attach fixtures\world-20261209\region --store-area 4 `
    --astrium-plugins tools\astrium-sdk\out\batch

# 7) 运行中热重载（tick 5 触发 disable -> FreeLibrary -> LoadLibrary -> init -> enable）
build\native\msvc-x64-debug\mcchajian_host.exe 10 --fast `
    --astrium-plugins tools\astrium-sdk\out\good --astrium-reload hello
```

预期在 stdout 看到（前缀统一 `[astrium-plugin]`）：

```
[astrium-plugin] abi=1 dir=tools\astrium-sdk\out\good
[astrium-plugin] load id=hello name="Hello Native Plugin" version=1.0.0 abi=1 file=hello_plugin.dll
[astrium-plugin] enable id=hello ok=1 subs=1
[astrium-plugin] block ev kind=break x=1 y=-60 z=1 prev=10 new=0 subs=1 cancelled=1
[astrium-plugin] cancel revert x=1 y=-60 z=1 state=10
[astrium-plugin] unload id=hello file=...\hello_plugin.dll freed=1
```

---

## 3. 最小插件（完整可编译）

```c
#include "astrium/plugin.h"

static const AstriumHostApi* g_api = NULL;

static void ASTRIUM_CALL on_break(void* user, AstriumEventKind kind, void* event) {
    AstriumBlockEvent* ev = (AstriumBlockEvent*)event;
    char msg[128];
    (void)user; (void)kind;
    (void)snprintf(msg, sizeof(msg), "break x=%d y=%d z=%d prev=%u",
                   (int)ev->x, (int)ev->y, (int)ev->z, (unsigned)ev->prev_state);
    g_api->log((AstriumHost*)g_api->host, ASTRIUM_LOG_INFO, msg);
    if (ev->cancellable) ev->cancelled = 1;   // 取消这次破块
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* api,
                                                           AstriumPluginInfo* info) {
    if (api == NULL || api->abi_version != ASTRIUM_ABI_VERSION) return -1;
    g_api = api;
    info->id = "minimal"; info->name = "Minimal"; info->version = "1.0.0";
    info->api_version = ASTRIUM_ABI_VERSION;
    // self 传 NULL：宿主按"当前正在被调用的插件"（线程局部）解析
    return api->subscribe(NULL, ASTRIUM_EV_BLOCK_BREAK, &on_break, NULL);
}

ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    (void)self; return 0;
}
ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self) {
    (void)self; return 0;
}
```

编译（注意是 **C**，不是 C++；`/utf-8` 不能省，头文件注释是 UTF-8）：

```powershell
cl /nologo /LD /W4 /WX /O2 /TC /utf-8 /I<native\include> minimal.c /Fe:minimal.dll
```

---

## 4. ABI v1 参考

### 4.1 插件必须导出 / 可选导出

| 导出 | 必需 | 语义 |
|---|---|---|
| `astrium_plugin_init(const AstriumHostApi*, AstriumPluginInfo*)` | ✅ | 填元信息、校验 `api->abi_version`、订阅事件。返回 0 成功 |
| `astrium_plugin_enable(AstriumPlugin* self)` | ✅ | tick 循环开始前调用一次 |
| `astrium_plugin_disable(AstriumPlugin* self)` | ✅ | 关停前调用一次（事件派发已停止；bridge/store 仍存活） |
| `astrium_plugin_set_self(AstriumPlugin* self)` | 可选 | 宿主在 init 成功、enable 之前调用，把稳定句柄交给插件 |

**`self` 参数怎么来**（ABI v1 的两种合法方式）：

1. **显式**：导出 `astrium_plugin_set_self` 保存句柄，之后 `subscribe(self, ...)`、
   `plugin_data_dir(self)` 都传它。回调之外也能用。
2. **隐式**：`self` 传 `NULL`。宿主在 init/enable/disable/**每个事件回调**期间维护
   "当前插件"线程局部状态，NULL 被解析成正在被调用的插件。
   严格只导出 3 个函数的插件用这一种。**回调之外**（如插件自建线程里）传 NULL 会
   返回 `ASTRIUM_ERR_NO_PLUGIN`。

**函数指针可空性**：宿主保证 `AstriumHostApi` 里所有函数指针在 `abi_version==1` 时
**非空**（插件可直接调用）。唯一例外是"已声明未实现"的能力：`query_capability()`
对未开放能力返回 `NULL`，返回的 `AstriumBatchApi` 内函数非空但返回
`ASTRIUM_ERR_NOT_IMPLEMENTED`。插件仍建议判空以兼容未来宿主。

**线程模型**：init/enable/disable/所有事件回调都在**宿主 tick 线程同步执行**。
回调必须非阻塞并在返回前结束；v1 不支持插件自建线程调用宿主 API；从回调里重入
`astrium_host_dispatch` 未定义。

### 4.2 ABI 演进（铁律：补功能不改 ABI 版本）

- `abi_version`（=1）：只在**不兼容**改动时 +1（改语义 / 删字段 / 改调用约定）。
- `abi_minor`（现为 **2**）：`AstriumHostApi` **末尾追加**字段 / 新增能力时 +1。旧插件按已知前缀读取，
  新插件用 `struct_size` 校验宿主提供多长；本头文件已按此布局冻结偏移（宿主侧有
  `static_assert` 固化）。
- `query_capability(host, id)` + `reserved[8]` 预留槽：能力型功能（SIMD 批量、
  异步 IO…）走这里。**v1 已占位**，实现时只填实现、不改版本。
- `ASTRIUM_CAP_SIMD_BATCH`（id=1）：`AstriumBatchApi`（`block_get_batch` /
  `block_set_batch`）。**v1.1 起已实现**（ABI 版本仍为 1、结构体仍 24 字节），
  语义/性能/错误码见 §4.6。
- `ASTRIUM_CAP_BATCH_STATUS`（id=2）：v1.1 **追加**的兼容能力（只加能力 id，
  不改 ABI 版本）：同一批量读写 + `int8` 逐元素状态输出。

### 4.3 事件

| kind | event 类型 | 可取消 |
|---|---|---|
| `ASTRIUM_EV_BLOCK_BREAK` (1) | `AstriumBlockEvent*` | ✅ `cancellable=1` |
| `ASTRIUM_EV_BLOCK_PLACE` (2) | `AstriumBlockEvent*` | ✅ |
| `ASTRIUM_EV_PLAYER_JOIN` (3) | `AstriumPlayerEvent*` | ❌ |
| `ASTRIUM_EV_PLAYER_LEAVE` (4) | `AstriumPlayerEvent*` | ❌ |
| `ASTRIUM_EV_TICK` (5) | `AstriumTickEvent*` | ❌ |

`AstriumBlockEvent` 的坐标是宿主 **64³ 世界窗口坐标**（x,z ∈ [0,64)，y ∈ [-64,64)），
`prev_state`/`new_state` 是注册表 stateId（0 = air）。取消语义：插件写
`cancelled = 1`，宿主在派发结束后检查并**静默回滚**本次写入（不再产生事件）。
`cancelled` 是输入输出字段：插件只写 1，不应写 0 覆盖别人结果。

> v1 现状（诚实说明）：方块事件由 store 提交产生的 `EV_BLOCK2` 驱动，事件里**没有
> 玩家归属**（`player_id = -1`）。玩家上下线走独立的 `ASTRIUM_EV_PLAYER_JOIN/LEAVE`
> （v1.2 起宿主真实派发，见 §12；`player_id` = 网络层真实实体 id、`name` = 真实玩家名）。
> Java 侧同时也有自己的 Bukkit 事件链路；原生插件的取消**只回滚 store 写入**，尚未与
> Java 事件链做统一裁决（双轨期，见 §9）。

### 4.4 宿主 API 表

| 字段 | 语义 |
|---|---|
| `abi_version` / `abi_minor` / `struct_size` | ABI 版本 / 兼容版本 / 本表字节数 |
| `host` | 不透明宿主指针，调其它 API 时原样传回 |
| `tick_index()` | 当前 tick（0-based，单调 +1） |
| `block_get(x,y,z)` | 读 stateId；越界/未装载返回 0（air），不报错 |
| `block_set(x,y,z,state)` | 立即写 + 提交；返回 1 成功 0 拒绝 |
| `world_seed(out)` | 成功返回 1。**v1 未提供世界种子来源，恒返回 0**（明确不支持，不伪造） |
| `log(level, msg)` | 日志（UTF-8，NUL 结尾）；宿主加 `[astrium-plugin] <id> LEVEL` 前缀 |
| `subscribe(self, kind, fn, user)` | 订阅；0 成功，负数为错误码 |
| `plugin_data_dir(self)` | 返回 `<plugins_dir>/<id>/data`（宿主拥有，已创建） |

### 4.6 批量方块 API（`ASTRIUM_CAP_SIMD_BATCH` / `ASTRIUM_CAP_BATCH_STATUS`，v1.1 已实现）

```c
const AstriumBatchApi* b = (const AstriumBatchApi*)
    api->query_capability(host, ASTRIUM_CAP_SIMD_BATCH);
int rc = b->block_get_batch(host, xyz, out, count);     // xyz = [x0,y0,z0, x1,y1,z1, ...]
int rc2 = b->block_set_batch(host, xyz, states, count);
```

| 项 | 说明 |
|---|---|
| 坐标数组 | 紧凑交错 `[x0,y0,z0, x1,y1,z1, ...]`（`3 * count` 个 `int32_t`） |
| `count` | 元素数；`0 ← count ≤ 2^20`，超过返回 `ASTRIUM_ERR_LIMIT` |
| 返回 0 | 全部元素成功 |
| `ASTRIUM_ERR_INVALID` | 指针为空 / `count>0` 而缓冲区为空 |
| `ASTRIUM_ERR_LIMIT` | count 超上限（写路径另有分配失败） |
| `ASTRIUM_ERR_RANGE(-6)` | 至少一个元素 y 越界（y ∉ [-64,319)）或 x/z 超世界域（±2^20） |
| `ASTRIUM_ERR_NOT_LOADED(-7)` | 至少一个元素所在区块不在 store 已装载范围内 |
| 出错时的缓冲区 | 仍处理所有可处理元素：无效元素 `get` 写 0（与 `block_get` 的 air 语义
一致）、`set` 不落盘；返回码是**按元素顺序的第一个**失败错误码 |
| 逐元素状态 | 用 `ASTRIUM_CAP_BATCH_STATUS`：`status[i]` 写出该元素 `0` 或错误码 |

**性能结构（为什么比逐格调用快）**：

1. **按区块分组**：同一次批量内缓存"当前区块的 24 个段指针"，跨区块才重新取；
   同区块内的逐格访问不再查 grid、不再调 store。
2. **按 section 分组**：段指针按 section 索引缓存，段内只算
   `local = ((y+64)&15)*256 + (z&15)*16 + (x&15)`，一次 `u16` 访问。
3. **AVX2 向量化（读）**：连续同段坐标（同一 y/z、x 从 16 对齐处连续 16 格，即
   "x 最快的区域扫描"）一次搬 32 字节（16 个 `u16`）。宿主运行时用
   `IsProcessorFeaturePresent(PF_AVX2)`（Windows）/ `__builtin_cpu_supports`
   （GCC/Clang）检测，**不支持则整条路径回退标量**，结果逐位一致；随机坐标走标量
   分组路径（整批先做一次"是否行扫描"探测，随机批不付逐格触发成本）。
4. **写路径并发语义（复用 fix-concurrency 的同一套机制）**：
   - 段已分配 -> 段内 2B 对齐原子写（store 契约："硬件原子、后写者赢"）；
   - 段未分配 -> 走 `mc_store_apply_silent`（store 的 **CAS 分配 + 发布前写入 +
     acq_rel 原子发布 + v2 指针槽刷新**，与 `block_set` 同一条分配/发布路径）；
   - 未装载区块 -> 明确 `ASTRIUM_ERR_NOT_LOADED`，不静默写。
   - **直写快路径不产生 `EV_BLOCK2` 事件**（批量 API 定位是读写热路径）。需要与
     `block_set` 一样的事件语义时用 commit 模式（见下）。

**路径开关（环境变量，便于对比/验收）**：

| 变量 | 取值 | 作用 |
|---|---|---|
| `ASTRIUM_BATCH_SIMD` | `scalar` / `avx2` | 强制读路径（默认自动检测；`avx2` 在无 AVX2 机器上仍回落标量） |
| `ASTRIUM_BATCH_SET_MODE` | `commit` | 批量写走 `mc_store_set` + 单次 `mc_store_commit`（会发 `EV_BLOCK2` 事件，慢一个数量级） |

**实测（本仓库 i5-12400F，Release，`--astrium-bench`，count=1000）**：

| 场景 | ns/格 | 说明 |
|---|---|---|
| `block_get_batch` 连续区域扫描（AVX2） | ≈0.7–1.0 | 判据目标 ≤1.5 |
| `block_get_batch` 同区块随机坐标（标量分组） | ≈1.8–2.5 | 随机索引无法向量化，靠分组缓存 |
| `block_set_batch` 直写快路径 | ≈2.5–3.5 | 判据目标 ≤3（受机器负载影响） |
| `block_set_batch` commit 模式（事件语义） | ≈35–50 | 对照：与 `block_set` 逐格 ~40+ ns/格 同量级 |
| 逐个 `block_get`（对照） | ≈4–5 | |

> `--astrium-bench` 会打印 `[astrium-bench] batch ...` 行：SIMD 是否检测/启用、
> 3 次采样、10000 随机坐标 `batch_get` vs 逐个 `block_get` 交叉验证（0 差异）、
> 越界/未装载/逐元素状态错误码、批量写后逐格读回一致性。

```c
// 逐元素状态示例（ASTRIUM_CAP_BATCH_STATUS）
const AstriumBatchStatusApi* bs = (const AstriumBatchStatusApi*)
    api->query_capability(host, ASTRIUM_CAP_BATCH_STATUS);
int8_t status[8];
int rc = bs->block_get_batch_status(host, xyz, out, status, 8);
// rc = 首个失败错误码；status[i] = 0 或该元素的 -6 / -7
```

### 4.5 所有权 / 跨 DLL 规则

- `AstriumPlugin*` / `AstriumHost*` 都是**宿主拥有**的不透明句柄；`disable` 返回后即失效。
- `AstriumPluginInfo` 里 3 个字符串由**插件**拥有，只要求 init 期间有效；宿主立即拷贝。
- `log(msg)` 的 msg 由插件拥有，仅回调期间有效；宿主立即拷贝。
- `plugin_data_dir()` 返回值由**宿主**拥有，插件不得 free。
- **没有跨模块 malloc/free**：v1 不提供分配 API，插件自己分配的内存自己释放。
- 插件**不得**保存 `event` 指针（只在本次回调有效）。

### 4.6 错误码

```c
#define ASTRIUM_OK 0
#define ASTRIUM_ERR_INVALID (-1)          // 参数非法
#define ASTRIUM_ERR_NOT_IMPLEMENTED (-2)  // 接口存在，当前实现未提供
#define ASTRIUM_ERR_VERSION (-3)          // ABI / 结构体版本不匹配
#define ASTRIUM_ERR_NO_PLUGIN (-4)        // self 无法解析
#define ASTRIUM_ERR_LIMIT (-5)            // 超出上限
```

---

## 5. 宿主加载器行为

- 扫描 `<dir>\*.dll`（**不递归**，按文件名排序 → 确定性），逐个：
  `LoadLibrary` → 解析 3 个必需导出 → `init` → **ABI 校验** → `set_self`(可选) →
  建数据目录 → `enable`。
- **单个插件失败只记日志并继续**，不影响其它插件、不崩溃：
  - 坏 DLL：`reject file=bad_dll.dll reason=LoadLibrary 失败: ... (GetLastError=193)`
  - 缺导出：`reason=缺少必需导出符号 astrium_plugin_init（不是 Astrium 插件 DLL？）`
  - ABI 不符：`reason=ABI 版本不匹配: 插件期望 api_version=2, 宿主提供 1（拒绝加载…）`
  - init 失败：`reason=astrium_plugin_init 返回 7（插件拒绝初始化）`
- 关停：**逆序** `disable` → 丢弃订阅 → `FreeLibrary`（日志 `freed=1` 表示成功）。
- 数据目录：`<plugins_dir>\<id>\data`，加载时创建。

### 热重载（已实现，非"不支持"）

`--astrium-reload <id>`（或直接调 `astrium_host_reload(id)`）在运行中执行
`disable → FreeLibrary → LoadLibrary → init → set_self → enable`，成功后事件订阅
重新建立。实测（tick 5 触发）：

```
[astrium-plugin] reload disable id=hello rc=0
[astrium-plugin] reload unloaded id=hello
[astrium-plugin] reload ok id=hello
[astrium-plugin] reload runtime id=hello rc=0 err=-
```

限制（明确写出来，不假装没有）：只能在 tick 边界调用（不能在事件派发中）；
**reload 失败时该插件已被卸载**（不会回滚到旧实例）——失败原因见
`astrium_host_last_error()`，可再次 `load_all` 或 reload 重试。
reload 成功后该插件位于内部插件列表末尾，**同一 kind 的派发顺序随之排到最后**
（事件语义不受影响，只影响多插件间相对顺序）。

---

## 6. 编译说明

- 插件用 **C** 编译（`/TC`）；C++ 也可以，但只能用 POD 跨边界，不要跨 DLL 传
  `std::string` / `std::vector` / 异常 / RTTI。
- MSVC：`cl /nologo /LD /W4 /WX /O2 /TC /utf-8 /I<native\include> x.c /Fe:x.dll`
- `/utf-8` 必需（头文件注释为 UTF-8；否则 cp936 下会报 C4819 且可能误解析）。
- `build.ps1` 自动 dot-source `scripts/env-cpp.ps1` 取 MSVC 环境；全部示例在
  `/W4 /WX` 下 **0 warning**（CI 判据）。
- 卸载：Windows 上 DLL 被 `FreeLibrary` 后即可删除；插件不要在被加载期间占用
  自身文件句柄。

---

## 7. 性能基准（实测）

命令：

```powershell
build\native\msvc-x64-debug\mcchajian_host.exe --store-load fixtures\world-20261209\region `
    --astrium-plugins tools\astrium-sdk\out\bench --astrium-bench 5000000
```

口径：`ns/op` = 单次 `astrium_host_dispatch`；`marginal` = 相对"0 订阅者地板"的
**每订阅者**边际成本（去掉一次宿主函数调用与循环开销）。

| 测量点 | Debug 构建（/Od，门禁用） | RelWithDebInfo（/O2） |
|---|---|---|
| dispatch 0 订阅（地板） | 3.97 ns | 2.76 ns |
| dispatch 1 订阅（合成） | 9.49 ns（边际 5.52） | 4.20 ns（边际 1.44） |
| dispatch 8 订阅（合成） | 27.98 ns（**边际 3.43 ns/订阅者**） | 20.24 ns（**边际 2.50 ns/订阅者**） |
| dispatch 1 订阅（**真实 DLL**，跨模块） | 9.49 ns（边际 5.51） | 3.19 ns（边际 0.43） |
| `block_get`（API 表指针 → `mc_store_get`，混合命中） | 11.38 ns | 5.17 ns |
| 对比 JNI 90 ns / 影子 75 ns | **26.2× / 21.9×** | **36.0× / 30.0×** |

- 目标"≤ 5 ns/订阅者"：实测 3.43 ns（Debug）/ 2.50 ns（Release），**达标**。
- 目标"2–5 ns"：8 订阅者边际 3.43/2.50 ns；单订阅者绝对 9.49/4.20 ns（含一次
  宿主函数调用与循环开销）；空派发地板 3.97/2.76 ns。
- 瓶颈分析（如实）：剩余成本主要是 (a) 每次 `astrium_host_dispatch` 的
  "初始化检查 + kind 范围检查 + vector 取址"，(b) 派发循环里的 TLS 写入
  （为了让回调里 `subscribe(NULL,...)`/`log` 能解析当前插件），(c) 间接调用本身。
  若未来要到 <2 ns，可做：单一扁平订阅数组 + 预计算 owner（把 TLS 写入降到
  每插件一次）、按 kind 的专用派发入口。这些是**优化项，不是功能削减**。
- 对照基线（JNI ≈ 90 ns、影子分发表 ≈ 75 ns）是**外部给定值**（任务/项目文档），
  本工具不重新测量，只用于算比值；本工具测量的只有原生路径。
- 数字随机器负载抖动（表中为多次运行的代表值），输出里带有 `ops`/`total_ns`，
  可自行复测。

---

## 8. 长驻/持续运行下的行为

- `--hold-seconds` 窗口内宿主仍按 20 TPS 继续 tick；原生插件在该窗口内**继续收到
  `ASTRIUM_EV_TICK`**（宿主在 hold 循环里同步派发），事件泵也继续工作。
- 关停顺序保证：先 `disable` 全部原生插件（bridge/store 仍存活）→ 再
  `DestroyJavaVM` → 最后销毁 bridge。插件在 `disable` 里可以安全调用 `block_get`。

---

## 9. 已知限制 / "有位置但未实现"清单（不粉饰）

| 项 | 状态 | 说明 |
|---|---|---|
| 事件派发 / 取消 / 回滚 | ✅ 已实现 | 见 §4.3、§7 |
| 加载失败隔离（坏 DLL / 缺导出 / ABI 不符 / init 失败） | ✅ 已实现 | 见 §5 |
| 热重载 | ✅ 已实现 | 见 §5；失败不回滚旧实例（明确语义） |
| `block_get` / `block_set` / `tick_index` / `log` / 数据目录 | ✅ 已实现 | |
| `world_seed` | ⚠️ 接口已留，v1 恒返回 0 | 世界块是 region 快照，暂无种子来源 |
| `ASTRIUM_CAP_SIMD_BATCH`（批量读写） | ✅ 已实现（v1.1，ABI 仍为 1） | 见 §4.6；读 AVX2 向量化 + 标量回退 |
| `ASTRIUM_CAP_BATCH_STATUS`（逐元素状态） | ✅ 已实现（v1.1 追加能力 id=2） | 见 §4.6 |
| 批量直写的事件语义 | ⚠️ 直写快路径不发 `EV_BLOCK2` | 需事件时用 `ASTRIUM_BATCH_SET_MODE=commit` |
| `player_id` 归属 | ⚠️ 固定 -1 | store 事件不带玩家信息 |
| 玩家事件（JOIN/LEAVE）派发接线 | ⚠️ 结构已定义，宿主侧尚未接线 | 接口/枚举已在 ABI 占位 |
| 插件自建线程调用宿主 API | ❌ v1 不支持 | 跨线程语义未定义，回调必须短 |
| 跨模块内存分配 | ❌ v1 不提供 | 刻意：避免 CRT 堆不一致 |
| 原生取消与 Java 事件链统一裁决 | ⚠️ 双轨期 | 原生取消只回滚 store 写入 |

---

## 10. 排错

| 现象 | 原因 / 处理 |
|---|---|
| `reject ... ABI 版本不匹配` | 插件用旧/新 SDK 编译；用 `ASTRIUM_ABI_VERSION` 校验并重新编译 |
| `reject ... 缺少必需导出符号` | 缺少 `extern "C"`（C++ 默认 name mangling）或没加 `/LD` |
| `reject ... LoadLibrary 失败 (GetLastError=193)` | 不是合法 PE（文件损坏 / 32 位 DLL 装进 64 位宿主） |
| `reject ... init 返回 N` | 插件 init 主动拒绝；检查 `api->abi_version` 与宿主是否一致 |
| 插件日志前缀 id 为 `-` | 在 `init` 里打印的日志：宿主此时还没拷贝元信息，属正常 |
| 回调里 `subscribe(NULL,...)` 返回 -4 | 不在宿主回调上下文；改用 `set_self` 显式句柄 |
| 编译报 C4819 / 乱码 | 忘了 `/utf-8` |
| `LNK1168 无法打开 mcchajian_host.exe` | 有正在运行的宿主进程占用文件；先结束进程再构建 |

---

## 11. 验收命令速查

```powershell
# ABI / 示例 / 构建（0 error 0 warning）
powershell -File scripts\build-native.ps1
powershell -File tools\astrium-sdk\build.ps1

# 正例 + 负例 + 混合目录（单个坏插件不影响好插件）
build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast --astrium-plugins tools\astrium-sdk\out\good
build\native\msvc-x64-debug\mcchajian_host.exe 2  --fast --astrium-plugins tools\astrium-sdk\out\bad-abi
build\native\msvc-x64-debug\mcchajian_host.exe 2  --fast --astrium-plugins tools\astrium-sdk\out\bad-noexports
build\native\msvc-x64-debug\mcchajian_host.exe 2  --fast --astrium-plugins tools\astrium-sdk\out\bad-init
build\native\msvc-x64-debug\mcchajian_host.exe 2  --fast --astrium-plugins tools\astrium-sdk\out\bad-dll
build\native\msvc-x64-debug\mcchajian_host.exe 6  --fast --astrium-plugins tools\astrium-sdk\out\mixed

# 端到端（真实 store + 取消回滚）
build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast `
    --store-attach fixtures\world-20261209\region --store-area 4 `
    --astrium-plugins tools\astrium-sdk\out\good --astrium-demo

# 性能 / 热重载（含批量 API：SIMD 检测 + 交叉验证 + ns/格）
build\native\msvc-x64-debug\mcchajian_host.exe --store-load fixtures\world-20261209\region `
    --astrium-plugins tools\astrium-sdk\out\bench --astrium-bench 5000000

# 批量 API 样例（区域方块分布 / 错误码 / 写回校验）
build\native\msvc-x64-debug\mcchajian_host.exe 4 --fast `
    --store-attach fixtures\world-20261209\region --store-area 4 `
    --astrium-plugins tools\astrium-sdk\out\batch
build\native\msvc-x64-debug\mcchajian_host.exe 10 --fast `
    --astrium-plugins tools\astrium-sdk\out\good --astrium-reload hello

# 默认运行输出不变（不发任何 astrium 行）
build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast | Select-String "astrium-plugin"
```

---

## 12. v1.2：玩家 JOIN/LEAVE + 实体池 -> 影子 Entity 自动绑定

> 只增不改：`ASTRIUM_ABI_VERSION` 仍为 **1**，`AstriumHostApi` 布局/字节数不变
> （`static_assert` 全部保留）；新增的兼容面只有 `abi_minor 1 -> 2`、能力 id 3、
> 以及**已在 v1 枚举里但从未派发**的 `ASTRIUM_EV_PLAYER_JOIN/LEAVE` 的实现落地。

### 12.1 事件（插件侧零 ABI 变化）

| kind | 何时派发 | event |
|---|---|---|
| `ASTRIUM_EV_PLAYER_JOIN` (3) | 网络层 join 后的第一个宿主 tick | `AstriumPlayerEvent{player_id=真实 entity_id, name=真实玩家名}` |
| `ASTRIUM_EV_PLAYER_LEAVE` (4) | 网络层断开后的第一个宿主 tick | 同上 |

派发线程 = 宿主 tick 线程（与其它事件一致）；`player_id` 不再是 `-1`。

### 12.2 宿主 API（`native/src/astrium/host.h`）

```c
// 线程安全：网络连接线程调用，只入队（不阻塞、不派发）
void astrium_host_player_join(int32_t entity_id, const char* name);   // 进 PLAY
void astrium_host_player_move(int32_t entity_id, double x,y,z);       // 被接受的移动/首帧位置
void astrium_host_player_leave(int32_t entity_id, const char* name);  // 断开

// tick 线程（幂等）：
void astrium_host_player_sync(void);  // 应用队列 -> 写实体池 -> 派发 JOIN/LEAVE
void astrium_host_entity_sync(void);  // 实体池活跃槽 -> 影子 Entity 自动 bind

// 诊断：影子层读回坐标（Entity.getX/getY/getZ 同一 curated handler + 同一绑定）
int  astrium_host_entity_shadow_position(int slot, double* x, double* y, double* z);
void* astrium_host_entity_shadow(int slot);
```

**`main.cpp` 不需要改**：宿主每 tick 已经调用 `astrium_host_set_tick_index()`，
该函数内部以"每 tick 一次"的幂等方式调用 `player_sync + entity_sync`。
需要显式调用时（更直观）在 tick 循环里加两行，重复调用幂等：

```cpp
astrium_host_set_tick_index(tick_index);
astrium_host_player_sync();   // 可选：显式（幂等）
astrium_host_entity_sync();   // 可选：显式（幂等）
```

### 12.3 能力 `ASTRIUM_CAP_ENTITY_POOL`（id = 3，`abi_minor = 2`）

```c
const AstriumEntityApi* ent =
    (const AstriumEntityApi*)api->query_capability(host, ASTRIUM_CAP_ENTITY_POOL);
ent->player_count(host);                          // 在线玩家数（网络层已 join）
ent->player_at(host, i, &AstriumPlayerState);     // 位置/血量/池槽/绑定状态 + 名字
ent->capacity(host);                              // 实体池容量（64）
ent->state(host, slot, &AstriumEntityState);      // 任意实体池槽的只读快照
ent->shadow(host, slot);                          // 已自动绑定的影子 Entity 指针
ent->shadow_position(host, slot, &x, &y, &z);     // 影子层读回坐标（失败返回 0）
```

**不伪造约定**：没有收到网络层首帧位置（`has_position=0`）的玩家不会进实体池
（`slot=0xFFFFFFFF`）；影子层布局缺失 / 绑定失败时 `shadow()/shadow_position()`
明确失败，不返回 0,0,0。

### 12.4 实体池 -> 影子 Entity 自动绑定

`astrium_host_entity_sync()` 每 tick 遍历实体池 64 个活跃槽：

1. 布局可用时（`directives/codegen` 生成物存在）为每槽分配一次影子 Entity 对象
   （`mc_shadow_obj_alloc(1216)`，`net/minecraft/world/entity/Entity`）；
2. `mc_shadow_dispatch_bind_entity(obj, slot)` 自动绑定；槽被 despawn/复用（`uid` 变化）
   时自动解绑/重绑；
3. 宿主 shutdown 时解绑并释放自己分配的对象。

因此 Java 侧**不再需要**手动 `ShadowDispatch.bindEntity(...)`，`Entity.getX/getY/getZ`
对活跃实体池槽直接返回池内真实坐标。

### 12.5 自测（无需真实客户端）

```powershell
# 合成一条"join -> move -> leave"序列（环境变量默认关闭，默认输出不变）
$env:ASTRIUM_SELFTEST_PLAYER='1'
build\native\msvc-x64-debug\mcchajian_host.exe 8 --fast `
    --astrium-plugins tools\astrium-sdk\out\players

# 一键验收（加入、离开、实体池坐标、刻边界发布、绑定、影子坐标、确定性）
powershell -File tools\astrium-sdk\run-player-events.ps1
```

期望关键行：

```
[astrium-plugin] entity_sync bound=2/64 layout_bytes=1216
[astrium-plugin] player ev kind=join id=1001 name="SelftestPlayer" subs=1
[astrium-plugin] player INFO [player] sync tick=2 id=1001 name=SelftestPlayer slot=1 \
    pos=(12.50,64.00,7.25) health=20.00 bound=1 shadow_get_xyz=(12.50,64.00,7.25) shadow_ok=1
[astrium-plugin] player ev kind=leave id=1001 name="SelftestPlayer" subs=1
```

### 12.6 网络层接线（`native/src/net/acceptor.cpp`，由网络层 owner 落地）

宿主 exe 导出三个入口（`dumpbin /exports mcchajian_host.exe` 可见），桥侧用
`native/src/astrium/host.h` 末尾的 `astrium_host_lookup_player_*()` 运行期解析
（bridge → exe 不能静态链接；解析失败返回 NULL，接线代码判空即可）：

1. **进 PLAY**：`Acceptor::serve_client` 里 CONFIGURATION→PLAY 的槽登记之后
   （`register_play_player(index, slot); play_runtime.registered = true;` 之后）：

   ```cpp
   if (const auto join = astrium_host_lookup_player_join()) { join(slot->entity_id, slot->name.c_str()); }
   if (const auto move = astrium_host_lookup_player_move()) {
       move(slot->entity_id, play_runtime.position.x,
            play_runtime.position.y, play_runtime.position.z);   // 首帧真实位置
   }
   ```

2. **断开**：`Acceptor::serve_client` 结尾清理里
   （`unregister_play_player(index, play_runtime.slot); play_runtime.registered = false;` 之后）：

   ```cpp
   if (const auto leave = astrium_host_lookup_player_leave()) {
       leave(play_runtime.slot->entity_id, play_runtime.slot->name.c_str());
   }
   ```

3. **移动**（可选，`astrium_host_player_sync` 需要真实坐标）：`handle_play_move` 里
   `++runtime.move_accepted;` 之后：

   ```cpp
   if (runtime.slot && const auto move = astrium_host_lookup_player_move()) {
       move(runtime.slot->entity_id, runtime.position.x,
            runtime.position.y, runtime.position.z);
   }
   ```

接线后跑：

```powershell
build\native\msvc-x64-debug\mcchajian_host.exe 200 --net-port 25565 --fast `
    --astrium-plugins tools\astrium-sdk\out\players
# Python/真实客户端登录 -> 应看到 player INFO [player] join/leave + sync 行
```

### 12.7 官方客户端验收

设置 `ASTRIUM_PLAYER_PROBE_QUERY_ONLY=1` 可关闭逐刻快照日志。探针仍在每刻读取 `player_at()`、`state()` 和 `shadow_position()`，逐值比对坐标，并汇总每名玩家的采样数、Z=0 跨界次数和快照错误数。双客户端夹具通过 `--player-plugin --player-plugin-query-only` 启用该模式。[探针源码](sample/player_plugin.c)

1.21.11 的双客户端夹具按 PLAY 报文的实体 ID 核对加入和离开事件，并将探针记录的玩家坐标与实体池影子坐标、客户端移动报文对照。两名玩家各完成六次跨区域移动，所有 1,866 条查询均通过。宿主在刻边界同步玩家坐标，网络线程收到的后续移动在下一刻发布。[双客户端夹具](../../build/tmp/server-play-bench/run_two_players.py) · [验收结果](../../build/tmp/server-play-bench/boundary-player-plugin-02/summary.json)
