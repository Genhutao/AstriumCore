// ============================================================================
//  方块更新传播 + 方块刻引擎（G1；纯 C++，经回调与 store 解耦）
//
//  职责：
//    - 方块变化后登记 6 邻居（±x/±y/±z），不立即递归；
//    - 待更新队列按登记顺序（FIFO）处理，同一 tick 内同坐标未处理期间去重；
//    - 延迟刻（方块刻）用最小堆，delay_ticks=0 表示"下一 tick"；
//    - 同一 tick 内同一坐标最多处理 K 次，超限计入 dropped（防无限递归）；
//    - 引擎不持有世界：读经 iface->get_state，写经 iface->set_state，
//      且一定"先读旧值再写"（observer 拿到的是写前的前值）；
//    - 相同输入序列 -> 相同应用顺序（无随机、无哈希表迭代依赖）。
//
//  设计边界（诚实声明）：
//    * 给定 iface 只有 get/set，没有任何方块行为信息，引擎无法凭空算出"邻居该变成
//      什么状态"。因此本模块内置的传播只做两件事：
//        (1) 未设置规则（默认）时：对每个待更新坐标 read + observer 通知
//            （old_state == new_state 的 recheck 事件），**不写世界**；
//        (2) 设置了规则钩子（mc_world_updates_set_rule）时：read -> rule 计算
//            -> 变化且 set_state 成功才算 applied -> observer(old,new)。
//      真实红石 / 连接形状 / 流体 / 重力等语义尚未实现，见下方 TODO。
//    * 引擎在"自己写成功"后会像调用方 notify 一样自动登记该坐标的 6 邻居
//      （这就是"传播"）；因此规则若总是返回不同状态会形成递归，由 K 次上限截断。
//    * TODO(G2+)：真实方块行为规则表（红石供电、栅栏/墙连接形状、沙砾下落、
//      流体流动、作物生长）。当前没有硬编码任何假语义。
//    * 线程模型：单线程。不可跨线程并发调用；若上层多线程，需外部加锁。
//    * 越界坐标：notify/schedule 的邻居若 x±1 超出 int32 范围则直接跳过（不 UB），
//      调用方提供的 get_state 必须自己把越界世界坐标读成 0(air)。
// ============================================================================
#pragma once

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// ---------------------------------------------------------------------------
// 调用方提供的世界访问接口（与 store 解耦，便于单测）
// ---------------------------------------------------------------------------
typedef struct mc_world_iface {
    void* ctx;
    // 读方块状态；世界坐标越界/未装载时调用方必须返回 0（air）。
    uint32_t (*get_state)(void* ctx, int x, int y, int z);
    // 写方块状态（仅用于传播产生的更改）；返回非 0 表示已应用。
    int (*set_state)(void* ctx, int x, int y, int z, uint32_t state);
} mc_world_iface;

// ---------------------------------------------------------------------------
// 生命周期
// ---------------------------------------------------------------------------
// 初始化。capacity 必须是 2 的幂（建议 4096），范围 [1, 1<<18]。
// 返回 0 成功；-1 参数非法或内存不足。若已初始化，会先内部 shutdown 再重建
// （便于单测重置）。
int mc_world_updates_init(uint32_t capacity);

// 释放全部内存（幂等；可重复调用）。调用后所有接口安全返回空/0。
void mc_world_updates_shutdown(void);

// ---------------------------------------------------------------------------
// 登记
// ---------------------------------------------------------------------------
// 方块 (x,y,z) 由 old_state 变为 new_state 后调用：登记它的 6 邻居（不递归）。
// 返回本次新登记的邻居数（0..6，越界坐标/去重/队满不计）；未初始化返回 -1。
int mc_world_updates_notify(int x, int y, int z, uint32_t old_state, uint32_t new_state);

// 排一个延迟刻（方块刻）。delay_ticks=0 表示"下一 tick"：
//   - tick 之外排刻：due = last_tick + delay_ticks（从未 tick 过时 last_tick 视为 -1，
//     即第一次 tick 就是"下一 tick"）；
//   - tick 处理中排刻：due = last_tick + 1 + delay_ticks（保证 delay=0 落在下一 tick）。
// 返回 0 成功；-1 未初始化；-2 延迟堆满（已计入 stats.dropped）。
int mc_world_updates_schedule(int x, int y, int z, uint32_t delay_ticks, uint32_t kind);

// ---------------------------------------------------------------------------
// 观察者：每处理一条待更新 / 到期方块刻触发一次。
//   old_state = 处理前的世界值（调 get_state 得到）；
//   new_state = 若本条目真正写入成功则为新值，否则等于 old_state
//               （表示 recheck 通知 / 写被世界拒绝，没有状态变化）。
// 注意：observer 内可以安全调用 notify/schedule（同 tick 内继续处理）。
// ---------------------------------------------------------------------------
typedef void (*mc_update_observer)(void* obs_ctx, int x, int y, int z,
                                   uint32_t old_state, uint32_t new_state);

// 执行一个 tick：先处理到期延迟刻（按 due、登记序），再按 FIFO 处理待更新队列。
// 处理期间新登记的条目在同一 tick 内继续处理（直到队列空 / 触发递归上限）。
// 返回本 tick 实际写入成功的变化数（未设规则时为 0）。
// iface 或 iface->get_state 为 NULL 时安全 no-op（返回 0，队列保持不变）。
uint32_t mc_world_updates_tick(uint64_t tick_index, const mc_world_iface* iface,
                               mc_update_observer obs, void* obs_ctx);

// ---------------------------------------------------------------------------
// 遥测
// ---------------------------------------------------------------------------
typedef struct mc_world_update_stats {
    uint64_t notified;   // 累计登记成功数（含引擎写成功后自动传播的邻居登记）
    uint64_t applied;    // 累计写入成功数（set_state 返回非 0）
    uint64_t scheduled;  // 累计延迟刻登记成功数
    uint64_t dropped;    // 丢弃数：队列满 / 延迟堆满 / 递归超限 / 访问计数表不可扩
    uint32_t pending;    // 当前待处理 = 待更新队列长度 + 延迟堆长度
} mc_world_update_stats;

void mc_world_updates_stats(mc_world_update_stats* out);

// ---------------------------------------------------------------------------
// 扩展（不属于原规格，但为满足"写经 set_state 且先读后写"所必需）：
// 可选的方块行为规则钩子。未设置（NULL）时 tick 只投递 recheck 通知、不写世界。
//   cur_state   = 目标坐标当前状态（引擎已通过 get_state 读过）
//   cause_old / cause_new = 触发本次更新的源方块变化；方块刻条目两者均为 0
//   kind        = schedule 时传入的 kind；邻居更新为 0
// 返回目标坐标希望变成的状态；返回 cur_state 表示"无需改变"。
// 规则必须是确定性的（引擎的确定性依赖它）。
typedef uint32_t (*mc_update_rule)(void* rule_ctx, int x, int y, int z,
                                   uint32_t cur_state, uint32_t cause_old,
                                   uint32_t cause_new, uint32_t kind);

void mc_world_updates_set_rule(mc_update_rule rule, void* rule_ctx);

// ---------------------------------------------------------------------------
//  多规则表（G2 红石体系新增，纯增量；不改变 set_rule 的既有语义）
//
//  为什么需要：引擎原本只有 1 个规则槽，而"红石体系"天然由多条互不重叠的
//  规则组成（火把支撑 / 红石线传播 / 灯响应 / 按钮复位），且它们必须在同一个
//  tick 里按固定顺序参与同一条待更新条目。做法是把 1 个槽扩成 N（上限
//  MC_WORLD_UPDATES_MAX_RULES=8）个槽：
//    - 求值顺序 = 注册顺序（确定性）；
//    - 每个坐标依次调用：某条规则返回 != cur_state 即**胜出并停止**，
//      其余规则本次不再参与（同一坐标只允许一种方块行为写回）；
//    - 返回 cur_state 的规则视为"本规则不插手"，继续交给下一条。
//  因此 MAX_RULES=1 时与旧的单规则语义逐字节一致。
//  安装顺序由宿主决定（main.cpp 先火把支撑、再红石规则）。
//  返回值：>=0 分配的槽位号；-1 未初始化 / rule == nullptr / 槽位已满。
// ---------------------------------------------------------------------------
#define MC_WORLD_UPDATES_MAX_RULES 8u
int mc_world_updates_add_rule(mc_update_rule rule, void* rule_ctx);

// 已注册规则条数（诊断用；未初始化返回 0）。
uint32_t mc_world_updates_rule_count(void);

// 引擎是否已初始化（1/0）。供上层安装规则前做前置校验（不靠"规则数"猜）。
int mc_world_updates_ready(void);

// 最近一次 mc_world_updates_tick 的 tick_index 基准；*has_tick 写 1/0。
// 供"在规则回调里决定延迟刻绝对到期 tick"使用（见 schedule_at）。
uint64_t mc_world_updates_current_tick(int* has_tick);

// ---------------------------------------------------------------------------
//  按**绝对到期 tick** 排一个延迟刻（G2 红石体系新增，纯增量）
//
//  due_tick 与 mc_world_updates_tick 的 tick_index 同口径：due <= 当次 tick_index
//  即在当次 tick 执行。与 mc_world_updates_schedule 的关系：
//    schedule     = "相对上次 tick 基准"的延迟语义（同 tick 内 / 非 tick 内会 +1），
//                   适合宿主自己的方块刻；
//    schedule_at  = 把到期 tick 写死，适合"动作发生在连接线程、由 tick 线程泵入"
//                   的红石交互（按钮 20 tick 复位）：20 就是真实 20 个 tick，
//                   不受"上次 tick 是第几 / 当前是否在 tick 内"猜测影响。
//  返回 0 成功；-1 未初始化 / 坐标越界；-2 延迟堆满（已计入 stats.dropped）。
// ---------------------------------------------------------------------------
int mc_world_updates_schedule_at(int x, int y, int z, int64_t due_tick, uint32_t kind);

// ---------------------------------------------------------------------------
// 内置最小真实规则：立地火把（minecraft:torch）失去下方支撑 → 变成空气。
//
//  这是引擎规则钩子（mc_world_updates_set_rule）的第一个真实用例，也是"方块刻引擎
//  真的接进 tick 循环"的可观测语义：破掉火把下方的方块 → 火把所在坐标被登记为
//  待更新 → 规则读到"下方 BlockRegistry flags 不含 MC_REG_FLAG_SOLID" → 返回 air
//  → 引擎经 iface->set_state 写世界（applied +1）→ 宿主广播 Block Update(0x08)
//  并重发该区块（带新光照）。
//
//  诚实边界（绝不假装完整 vanilla）：
//    · 只处理**立地**火把（block 名 "torch"）；wall_torch 需要朝向属性（state 的
//      properties 不在当前 C ABI 里），不实现、不伪造；
//    · "支撑"用 BlockRegistry 的 MC_REG_FLAG_SOLID 近似 vanilla 的 sturdy face
//      （完整语义还需方向性形状遮挡，见 light.h 同款简化声明）；
//    · 注册表里找不到 torch 时安装失败（返回 -1），绝不安装一条假规则。
//  store 用于规则读取目标坐标周围的世界状态（与 iface 用的是同一个 store）。
// 返回 0 = 安装成功；-1 = 注册表缺失 torch / store 为空。
// ---------------------------------------------------------------------------
struct mc_chunk_store;
int mc_world_updates_install_torch_support_rule(struct mc_chunk_store* store);

// 同一 tick 内单坐标最大处理次数（超出计入 dropped）。
#define MC_WORLD_UPDATES_RECURSION_LIMIT 8u

#ifdef __cplusplus
}  // extern "C"
#endif
