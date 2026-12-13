// ============================================================================
//  Astrium 原生插件 ABI v1 —— 稳定 C 接口（纯 C，无 JVM / 无 STL / 无 RTTI）
//
//  设计目标
//  1) 插件 = 一个 DLL，导出 3 个 extern "C" 函数；事件调用 = 直接 C 函数指针调用，
//     不经过 JNI、不经过 Java 分发表、不跨语言封送 —— 目标 2–5 ns/次。
//  2) 二进制稳定：本头文件 + astrium.dll 的 loading 约定构成 ABI v1。
//     任何不兼容改动必须把 ASTRIUM_ABI_VERSION +1，宿主拒绝加载不匹配的插件。
//  3) 跨 DLL 安全：只传 POD（整数 / 裸指针 / 固定大小 char 数组），
//     **绝不让 std::string / std::vector / 异常 / RTTI 跨模块边界**。
//     内存所有权见下面「所有权与生命周期」。
//  4) 可测：所有句柄不透明，插件只经 AstriumHostApi 函数表访问宿主。
//
//  调用线程模型（v1）
//  - 宿主是单线程（tick 线程）模型：init / enable / disable / 事件回调全部在
//    宿主 tick 线程同步执行。插件回调必须**非阻塞**并且在调用返回前结束。
//  - 插件**不得**自建线程调用宿主 API（v1 未定义跨线程语义）；
//    确有后台需求请把工作切块，在后续 tick 回调里推进。
//  - 从回调里重入 `astrium_host_dispatch` 未定义（宿主不阻止，但会破坏事件顺序）。
//
//  所有权与生命周期
//  - `AstriumPlugin` / `AstriumHost` 都是**宿主拥有**的不透明句柄；插件只持有指针，
//    disable 返回后这些指针立即失效（宿主随即可能 FreeLibrary 本插件）。
//  - 字符串：`AstriumPluginInfo` 里的 3 个字符串由**插件**拥有（通常是静态字面量），
//    只要求在 init 调用期间有效；宿主在 init 返回前逐字节拷贝。
//  - `astrium_host_api.log(msg)` 的 msg 由插件拥有，仅回调期间有效；宿主立即拷贝。
//  - `astrium_host_api.plugin_data_dir(self)` 的返回值由**宿主**拥有，生命周期 =
//    本插件从 init 到 disable；插件不得 free。
//  - 宿主**从不** free 插件分配的内存；插件也**从不** free 宿主返回的指针。
//    （v1 没有跨模块内存分配 API，这是刻意的：避免 CRT 堆不一致。）
//
//  ABI 演进策略（**铁律：未来补功能不改 ABI 版本**）
//  - `abi_version` 只在不兼容改动时 +1（改字段语义 / 删除字段 / 改调用约定）。
//  - 兼容性改动一律**追加**：只允许在 `AstriumHostApi` 末尾追加字段，旧插件按已知
//    前缀读取；新插件用 `struct_size` 校验宿主提供了多长。追加时 `abi_minor` +1。
//  - 能力型功能（SIMD 批量 API、异步 IO 等）走 `query_capability(id)`：宿主返回
//    能力结构指针或 NULL（未提供）。**v1 已预留槽位与接口声明**，实现时只填实现，
//    不改 ABI 版本。
//  - 预留槽 `reserved[8]` 在 v1 恒为 NULL，供后续兼容扩展直接占用。
//
//  错误码约定（所有 int 返回值）
//  - 0 = 成功；负数 = 失败。宿主/插件应优先识别 ASTRIUM_ERR_NOT_IMPLEMENTED，
//    它表示"接口存在但当前实现未提供"，调用方不得当作崩溃或未定义行为。
//
//  函数指针可空性（**明确约定**）
//  - 宿主保证：`AstriumHostApi` 中所有函数指针在 `abi_version == 1` 时**非空**；
//    `api` 本身也非空。插件**可以**直接调用而无需判空。
//    例外（能力型接口）：`query_capability(id)` 对未知/未开放能力返回 NULL。
//    v1.1 起 `ASTRIUM_CAP_SIMD_BATCH` / `ASTRIUM_CAP_BATCH_STATUS` 已实现；
//    未来新增能力若仅占位，仍按"结构体非空、函数返回 ASTRIUM_ERR_NOT_IMPLEMENTED"
//    的约定处理（调用方以返回值为准，不得当作崩溃）。
//  - 但插件仍应判空以兼容未来宿主（ABI v2 可能置空弃用字段）：这是防御性建议，
//    不是 v1 的要求。
//  - 插件侧导出：`astrium_plugin_init` / `astrium_plugin_enable` /
//    `astrium_plugin_disable` **必须**导出且非空；宿主缺一个即拒绝加载。
//  - 可选导出：`astrium_plugin_set_self`（见下）可以没有，宿主按存在与否调用。
//
//  `self` 参数与两种取句柄方式
//  - `subscribe` / `plugin_data_dir` 需要一个 `AstriumPlugin*`。ABI v1 提供两种方式：
//    a) 显式：插件导出可选函数
//         ASTRIUM_PLUGIN_EXPORT void astrium_plugin_set_self(AstriumPlugin* self);
//       宿主在 init 成功后、enable 之前调用它，插件保存句柄。
//    b) 隐式：`self` 传 NULL。宿主在调用 init/enable/disable/事件回调期间维护
//       "当前插件" 线程局部状态，NULL 被解析成正在被调用的那个插件。
//    两种都合法；b) 让严格只导出 3 个函数的插件也能工作。示例插件两种都有演示。
//  - 在宿主回调**之外**调用控制面 API（subscribe / plugin_data_dir）会失败：
//    显式句柄方式可用于回调之外；NULL 方式只在回调内有效。
// ============================================================================
#ifndef ASTRIUM_PLUGIN_H
#define ASTRIUM_PLUGIN_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// ---------------------------------------------------------------- ABI 版本
// 宿主与插件各自声明期望版本；不相等即拒绝加载（宿主明确报错，不做猜测降级）。
#define ASTRIUM_ABI_VERSION 1u
// 兼容性版本：只在 AstriumHostApi 末尾追加字段 / 新增能力时 +1（不破坏旧插件）。
// v1 → v2：追加能力 ASTRIUM_CAP_ENTITY_POOL（实体池 / 玩家位置查询）。只加能力 id，
//           不改任何既有结构体布局，abi_version 仍为 1。
#define ASTRIUM_ABI_MINOR_VERSION 2u

// 统一错误码（所有返回 int 的接口）。
#define ASTRIUM_OK 0
#define ASTRIUM_ERR_INVALID (-1)          // 参数非法
#define ASTRIUM_ERR_NOT_IMPLEMENTED (-2)  // 接口存在，但当前实现未提供
#define ASTRIUM_ERR_VERSION (-3)          // ABI / 结构体版本不匹配
#define ASTRIUM_ERR_NO_PLUGIN (-4)        // self 无法解析
#define ASTRIUM_ERR_LIMIT (-5)            // 超出上限（订阅数 / 缓冲区）
// v1.1 批量 API 的元素级错误码（追加宏；结构体布局不变，abi_version 仍为 1）
#define ASTRIUM_ERR_RANGE (-6)            // 坐标越界：y ∉ [-64,319]，或 x/z 超出世界域
#define ASTRIUM_ERR_NOT_LOADED (-7)       // 目标区块未装载（不在 store 已装载范围内）

// 调用约定：Windows x64 只有一种，显式写 __cdecl 让 32 位构建也保持一致。
#if defined(_WIN32)
#define ASTRIUM_CALL __cdecl
#define ASTRIUM_PLUGIN_EXPORT __declspec(dllexport)
#else
#define ASTRIUM_CALL
#define ASTRIUM_PLUGIN_EXPORT __attribute__((visibility("default")))
#endif

// ---------------------------------------------------------------- 不透明句柄
// 由宿主创建/销毁，插件只能持有指针，不能解引用（内容布局不对外）。
typedef struct AstriumPlugin AstriumPlugin;
typedef struct AstriumHost AstriumHost;

// ---------------------------------------------------------------- 枚举
// 日志级别（数值冻结，便于宿主按位过滤 / 转发）。
typedef enum {
    ASTRIUM_LOG_TRACE = 0,
    ASTRIUM_LOG_INFO = 1,
    ASTRIUM_LOG_WARN = 2,
    ASTRIUM_LOG_ERROR = 3
} AstriumLogLevel;

// 事件种类（数值冻结；宿主按 kind 分桶派发）。
typedef enum {
    ASTRIUM_EV_BLOCK_BREAK = 1,  // event = AstriumBlockEvent*
    ASTRIUM_EV_BLOCK_PLACE = 2,  // event = AstriumBlockEvent*
    ASTRIUM_EV_PLAYER_JOIN = 3,  // event = AstriumPlayerEvent*
    ASTRIUM_EV_PLAYER_LEAVE = 4, // event = AstriumPlayerEvent*
    ASTRIUM_EV_TICK = 5          // event = AstriumTickEvent*
} AstriumEventKind;

// 所有事件 kind 的上界 + 1（宿主内部分桶数组用；新 kind 追加在这里之前）。
#define ASTRIUM_EV_KIND_COUNT 6

// ---------------------------------------------------------------- 事件结构
// 方块事件。坐标是**世界窗口坐标**：与宿主 64³ 世界块同一坐标空间
// （x,z ∈ [0,64)，y ∈ [-64,64)）。state 是注册表 stateId（0 = air）。
// cancellable: 1 = 插件可取消（写 cancelled=1）。
// cancelled  : 插件写 1 表示取消。宿主在派发结束后统一读取：
//              - BLOCK_BREAK 被取消 -> 该方块保持原状（宿主回滚本次写入）
//              - BLOCK_PLACE 被取消 -> 放弃本次放置（宿主回滚本次写入）
// 注意：cancelled 是**输入输出**字段；插件只应写 1，不应写 0（不重置他人结果）。
typedef struct {
    int32_t  x, y, z;
    uint16_t prev_state, new_state;
    int32_t  player_id;
    int32_t  cancellable; // 1 = 插件可取消
    int32_t  cancelled;   // 插件写 1 = 取消
} AstriumBlockEvent;

// 玩家事件。name 是 NUL 结尾 UTF-8，最长 63 字节 + NUL；超长由宿主截断并保证 NUL。
typedef struct {
    int32_t player_id;
    char    name[64];
} AstriumPlayerEvent;

// Tick 事件（ASTRIUM_EV_TICK）。tick_index 与宿主 tick 同源（0-based，单调 +1）。
typedef struct {
    uint64_t tick_index;
} AstriumTickEvent;

// ---------------------------------------------------------------- 回调
// user 是订阅时传入的插件私有指针（宿主原样回传，不解引用）。
// kind 与 event 的配对见 AstriumEventKind 注释。event 指针只在本次回调内有效，
// 插件不得保存。
typedef void (ASTRIUM_CALL *AstriumEventFn)(void* user, AstriumEventKind kind, void* event);

// ---------------------------------------------------------------- 宿主 API 表
// 插件持有本表指针（生命周期 = 进程内宿主实例；可缓存，不必每次找）。
// 全部字段在 ABI v1 中非空（见头注释「函数指针可空性」）。
typedef struct AstriumHostApi {
    uint32_t abi_version; // 宿主实现的 ABI 版本（= ASTRIUM_ABI_VERSION）
    void*    host;        // 不透明宿主指针；调函数时原样传回

    // 当前 tick 序号（0-based；单调 +1）
    uint64_t (ASTRIUM_CALL *tick_index)(AstriumHost*);

    // 读方块 stateId。越界 / 未装载 -> 0（air），不报错。
    uint16_t (ASTRIUM_CALL *block_get)(AstriumHost*, int32_t x, int32_t y, int32_t z);

    // 写方块 stateId（立即生效；不推进 tick）。返回 1 = 成功，0 = 拒绝。
    // 在事件回调里写方块是允许的，但**不要**在同一 tick 里对同一坐标反复写。
    int (ASTRIUM_CALL *block_set)(AstriumHost*, int32_t x, int32_t y, int32_t z, uint16_t state);

    // 世界种子。成功返回 1 并写 *out；无世界 / 未装载返回 0（*out 不动）。
    int (ASTRIUM_CALL *world_seed)(AstriumHost*, uint64_t* out);

    // 日志。msg 需 NUL 结尾 UTF-8；宿主拷走后加前缀转发。
    void (ASTRIUM_CALL *log)(AstriumHost*, AstriumLogLevel, const char* msg);

    // 订阅事件。self 见头注释「self 参数与两种取句柄方式」。
    // 返回 0 = 成功；<0 = 失败（kind 非法 / 订阅数超限 / self 无法解析）。
    // 同一插件重复订阅同一 kind 是允许的（会调用多次）。
    int (ASTRIUM_CALL *subscribe)(AstriumPlugin* self, AstriumEventKind kind,
                                  AstriumEventFn fn, void* user);

    // 本插件的数据目录（宿主保证存在、绝对或相对可用的 UTF-8 路径，NUL 结尾）。
    // 返回 NULL = 失败（self 无法解析）。目录形如 <plugins_dir>/<id>/data。
    const char* (ASTRIUM_CALL *plugin_data_dir)(AstriumPlugin* self);

    // ---------------- 以下为 v1.1 兼容追加（旧插件按前缀读取，可完全忽略） ------------
    // 兼容性版本（= ASTRIUM_ABI_MINOR_VERSION）。新增追加字段 / 能力时递增。
    uint32_t abi_minor;
    // 本结构体的实际字节数（宿主填写）。插件可校验：
    //   if (api->struct_size < offsetof(AstriumHostApi, plugin_data_dir)) return -3;
    uint32_t struct_size;
    // 能力查询：返回能力结构指针，未提供返回 NULL（不是错误，IRON RULE：
    // 能力集在 ABI 里有位置；v1 对未实现能力返回一个"接口存在但函数返回
    // ASTRIUM_ERR_NOT_IMPLEMENTED"的结构，或 NULL 表示该能力未开放）。
    const void* (ASTRIUM_CALL *query_capability)(AstriumHost*, uint32_t capability_id);
    // 预留槽：v1 恒为 NULL。后续兼容扩展可直接占用（占满 8 个后再走 abi_minor+1）。
    void* reserved[8];
} AstriumHostApi;

// 宿主 API 表在 ABI v1 的字节数。插件可在 init 里做运行期防御（可选）：
//   if (api->abi_version != ASTRIUM_ABI_VERSION) return -1;
#define ASTRIUM_HOST_API_BYTES (sizeof(AstriumHostApi))

// ---------------------------------------------------------------- 能力（capability）
// 能力 id 冻结：新增能力只能追加 id，不复用（追加 id 不需要 abi_version / abi_minor 变更）。
#define ASTRIUM_CAP_SIMD_BATCH 1u    // 批量方块读写（读路径含 AVX2 向量化，可标量回退）
#define ASTRIUM_CAP_BATCH_STATUS 2u  // v1.1 追加：同上 + 逐元素状态输出（见 AstriumBatchStatusApi）

// ---------------------------------------------------------------- 批量方块 API
// 分组 + SIMD 的批量读写（v1.1 起**已实现**；只填实现，未改 ABI 版本）。
// 约定：
//   xyz   : 紧凑坐标数组 [x0,y0,z0, x1,y1,z1, ...]（3 * count 个 int32）
//   out   : count 个 uint16 state（get）
//   states: count 个 uint16 state（set）
//   count : 元素个数，0 <= count <= 1<<20（> 上限返回 ASTRIUM_ERR_LIMIT）
//
// 返回值（**元素级错误的聚合**：按元素顺序返回第一个失败元素的错误码）
//   0                     = 全部元素成功
//   ASTRIUM_ERR_INVALID   = xyz / out / states 为空，或 count>0 而缓冲区为空
//   ASTRIUM_ERR_LIMIT     = count 超上限（写路径还可能在 store 分配失败时返回）
//   ASTRIUM_ERR_RANGE     = 至少一个元素的 y 越界或 x/z 超出世界域
//   ASTRIUM_ERR_NOT_LOADED= 至少一个元素的区块不在 store 已装载范围内
//   出错时仍读写**所有能处理**的元素：无效元素 get 写 out=0（与 block_get 的 air
//   语义一致）、set 不落盘；`out`/`states` 缓冲区长度始终按 count 计算。
//   需要"逐个元素"的状态请用 ASTRIUM_CAP_BATCH_STATUS（status[i] 写出每个元素的
//   0 / 错误码），基础 API 的返回值是聚合结果。
//
// 语义
//   - get：结果与逐个 block_get 逐位一致（越界/未装载区块在 block_get 返回 0，
//     批量里对应元素 out=0 且聚合返回明确错误码 —— 不静默吞掉）。
//   - set：默认直写快路径 —— 已分配段直接写段内 u16（store 契约的 2B 对齐原子写），
//     未分配段走 store 的 CAS 分配 + 原子发布路径（与 block_set 同一套并发机制），
//     因此写完立即能被 block_get / get 读回。**直写快路径不产生 EV_BLOCK2 事件**；
//     需要与 block_set 一样的事件语义时用 commit 模式（宿主环境变量
//     ASTRIUM_BATCH_SET_MODE=commit，走 mc_store_set + 单次 commit）。
//   - SIMD：读路径对"连续同段坐标"（同一 y/z、x 从 16 对齐处连续 16 格）走 AVX2
//     一次搬 16 个 u16；宿主运行时检测 AVX2（Windows IsProcessorFeaturePresent /
//     GCC __builtin_cpu_supports），不支持则整条路径回退标量，结果一致。
//     每批只做一次"开头是否为连续同段行"的探测：是 -> AVX2 变体；否 -> 纯标量
//     变体（随机坐标不执行任何 AVX2 指令、也不付逐格触发成本）。
//     宿主环境变量 ASTRIUM_BATCH_SIMD=scalar|avx2 可强制路径（基准/对比用）。
typedef struct AstriumBatchApi {
    uint32_t abi_version;
    uint32_t struct_size;
    int (ASTRIUM_CALL *block_get_batch)(AstriumHost*, const int32_t* xyz, uint16_t* out,
                                        uint32_t count);
    int (ASTRIUM_CALL *block_set_batch)(AstriumHost*, const int32_t* xyz, const uint16_t* states,
                                        uint32_t count);
} AstriumBatchApi;

// v1.1 追加能力（ASTRIUM_CAP_BATCH_STATUS）：与 AstriumBatchApi 相同的批量读写，
// 额外输出逐元素状态，满足"不静默 0、可定位具体无效元素"的调用需求。
//   status: count 个 int8。0 = 该元素成功；<0 = 该元素的错误码（ASTRIUM_ERR_RANGE /
//           ASTRIUM_ERR_NOT_LOADED；整批不可用时为 ASTRIUM_ERR_NOT_LOADED）。
//   返回值：与 AstriumBatchApi 相同的聚合错误码。
typedef struct AstriumBatchStatusApi {
    uint32_t abi_version;
    uint32_t struct_size;
    int (ASTRIUM_CALL *block_get_batch_status)(AstriumHost*, const int32_t* xyz, uint16_t* out,
                                               int8_t* status, uint32_t count);
    int (ASTRIUM_CALL *block_set_batch_status)(AstriumHost*, const int32_t* xyz,
                                               const uint16_t* states, int8_t* status,
                                               uint32_t count);
} AstriumBatchStatusApi;

// ---------------------------------------------------------------- 插件元信息
// 由插件在 astrium_plugin_init 里填写。字符串由插件拥有（静态字面量最省事），
// 宿主在 init 返回前拷贝。
//   id      : 必填，[A-Za-z0-9._-]{1,63}，同一目录内唯一（用于数据目录 / reload）。
//   name    : 必填，显示名（UTF-8）。
//   version : 必填，插件版本（任意可读字符串，UTF-8）。
//   api_version: 插件编译时针对的 ABI；必须 == ASTRIUM_ABI_VERSION，否则宿主拒绝。
typedef struct {
    const char* id;
    const char* name;
    const char* version;
    uint32_t    api_version; // 插件期望的 ABI
} AstriumPluginInfo;

// ---------------------------------------------------------------- 插件必须导出的 3 个函数
// 全部返回 0 = 成功，非 0 = 失败（宿主记日志并跳过该插件，不影响其它插件）。
//
// 1) init：填写 info；订阅事件；校验 api->abi_version。此时**还没** enable，
//    宿主尚未进入 tick 循环。
//    注意：v1 的 init 没有 self 参数 —— 需要句柄请用可选 set_self（见下）。
ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* api,
                                                           AstriumPluginInfo* info);
// 2) enable：宿主开始 tick 之前调用一次；订阅也可以放在这里（此时 self 已可用）。
ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self);
// 3) disable：宿主关停前调用一次（事件派发已停止）；插件在这里收尾。
ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin* self);

// ---------------------------------------------------------------- 可选导出
// 若插件导出本函数，宿主在 init 成功后、enable 之前调用一次，把稳定句柄交给插件。
// 不导出也完全合法：此时插件给控制面 API 传 NULL 即可（宿主用线程局部当前插件解析）。
ASTRIUM_PLUGIN_EXPORT void ASTRIUM_CALL astrium_plugin_set_self(AstriumPlugin* self);

// ============================================================================
//  v1.2 兼容追加：ASTRIUM_CAP_ENTITY_POOL（实体池 / 玩家位置查询）
//
//  背景（只增不改）：
//   - `ASTRIUM_EV_PLAYER_JOIN/LEAVE` 自 ABI v1 起已在枚举里，但宿主此前从未派发
//     （player_id 恒为 -1）；v1.2 起宿主在 tick 边界派发**真实**的 join/leave：
//     `AstriumPlayerEvent.player_id` = 网络层真实实体 id（> 0），`name` = 真实玩家名。
//   - `ASTRIUM_EV_TICK` 只带 tick_index，没有"每个玩家在哪"的信息；本能力让插件在
//     TICK 回调里主动查询在线玩家 / 实体池，位置与血量都是宿主实体池里的**真实值**
//     （与 Java 侧 `Entity.getX/getY/getZ` 同源，同一份 48B/槽的池布局）。
//
//  语义与"不伪造"约定：
//   - `player_count()/player_at()` 只返回**已登记**的在线玩家（网络层 join 之后、
//     leave 之前）。没有真实位置数据（网络层还没上报首帧移动）时 `has_position=0`，
//     此时该玩家**不会**被塞进实体池，`slot=0xFFFFFFFF`（不编造 0,0,0 坐标）。
//     网络移动在宿主刻边界发布，`player_at()` 与实体池使用同一批已发布的玩家坐标。
//   - `state()/shadow()/shadow_position()` 直接读实体池（契约 entity-pool-v1 §2.1）。
//     空槽/越界返回 0 / NULL；`shadow_position()` 走影子层分发表里
//     `Entity.getX/getY/getZ` 的 curated handler（与 Java ShadowDispatch 同一 handler、
//     同一实体池绑定），失败返回 0 并把原因写给宿主日志，**不返回假的 0.0**。
//   - 槽内 `uid` 是该实体池槽当前的 id（0 = 空槽）。槽被 despawn 后复用会让 uid 变化；
//     影子对象由宿主 tick 自动重绑，插件只用 `bound` 判断当前是否已绑定。
//
//  线程模型：与其它事件一致 —— 只在宿主 tick 线程（TICK/PLAYER_* 回调内）调用。
// ============================================================================
// 能力 id 3（追加，不复用旧 id；追加 id 不需要改 abi_version）。
#define ASTRIUM_CAP_ENTITY_POOL 3u

// 实体池槽状态（entity-pool-v1 §2.1 的只读快照；48B/槽 → 本结构 56B 便于插件使用）。
typedef struct {
    uint32_t slot;      // 实体池槽号（0 .. capacity-1）
    uint32_t uid;       // 槽内 id（0 = 空槽；非 0 = 活跃实体，实体池契约的 "id"）
    int32_t  type;      // 0 = PLAYER, 1 = ZOMBIE（entity-pool-v1 冻结值）
    int32_t  dead;      // 0 = 存活, 1 = 死亡（entity-pool-v1 冻结值）
    double   x, y, z;   // 池内真实坐标
    double   health;    // 池内真实血量
    int32_t  bound;     // 1 = 该槽已有宿主自动绑定的影子 Entity 对象
    int32_t  reserved;  // 0
} AstriumEntityState;

// 在线玩家快照（PLAYER_JOIN/LEAVE 的 player_id 与 name 与之同源）。
typedef struct {
    int32_t  player_id;   // 网络层真实实体 id（AstriumPlayerEvent.player_id 同值）
    uint32_t slot;        // 实体池槽号；0xFFFFFFFF = 尚无位置/未入池
    uint32_t has_position;// 1 = x/y/z 是从网络层收到的真实位置
    uint32_t bound;       // 1 = 该玩家槽的影子 Entity 已自动绑定
    double   x, y, z;     // 真实坐标（has_position=1 时有效）
    double   health;      // 池内真实血量
    char     name[64];    // NUL 结尾 UTF-8（与 AstriumPlayerEvent.name 同源）
} AstriumPlayerState;

// 实体池 / 玩家查询能力表（ASTRIUM_CAP_ENTITY_POOL）。
// 所有函数在 abi_version == ASTRIUM_ABI_VERSION 时非空；返回值 0 = 失败/空，
// 1 = 成功。失败不编造数据（越界/空槽/无影子层时明确返回 0）。
typedef struct AstriumEntityApi {
    uint32_t abi_version;
    uint32_t struct_size;
    // 实体池容量（当前实现恒为 64，仍走函数以免插件硬编码）。
    uint32_t (ASTRIUM_CALL *capacity)(AstriumHost*);
    // 读一个实体池槽：返回 1 = 活跃（out 已填充），0 = 空槽/越界（out 不填）。
    int (ASTRIUM_CALL *state)(AstriumHost*, uint32_t slot, AstriumEntityState* out);
    // 该槽已自动绑定的影子 Entity 对象指针；NULL = 无绑定/未编译影子层。
    void* (ASTRIUM_CALL *shadow)(AstriumHost*, uint32_t slot);
    // 影子层读回坐标（Entity.getX/getY/getZ 同一 handler + 同一绑定）。
    // 返回 1 = 成功（*x/*y/*z 为真实值），0 = 未绑定/影子层缺失（不填假值）。
    int (ASTRIUM_CALL *shadow_position)(AstriumHost*, uint32_t slot,
                                        double* x, double* y, double* z);
    // 在线玩家数（网络层已 join、尚未 leave）。
    uint32_t (ASTRIUM_CALL *player_count)(AstriumHost*);
    // 第 index 个在线玩家快照：返回 1 = 成功（out 已填充），0 = index 越界。
    int (ASTRIUM_CALL *player_at)(AstriumHost*, uint32_t index, AstriumPlayerState* out);
} AstriumEntityApi;

#ifdef __cplusplus
} // extern "C"
#endif

#endif // ASTRIUM_PLUGIN_H
