// ============================================================================
//  完整红石体系（G2→2026-12-15）—— 在既有方块刻引擎（world/blockupdates）之上加"规则"
//
//  设计原则（铁律：不伪造、数据溯源到权威）：
//    * 引擎（blockupdates）不重写：本模块把红石行为注册成规则；
//    * 算法/参数来自 J:/MC-chajian/build/tmp/decompiled（Paper 1.21.11 反编译 NMS）与
//      真实 Paper 1.21.11 服务端 oracle（tools/server-bench/redstone-oracle/）；
//    * state id 映射来自注册表（混合进制编解码），安装期做往返自检与元数据摘要校验，
//      不自洽就**拒绝安装**（绝不安装假规则）；
//    * 方块元数据（piston 推力反应 / block-entity）
//      来自 Paper 运行时探针 build/redstone-oracle/block_meta.txt（tools/server-bench/
//      redstone-oracle/run_oracle.py meta），嵌入为表并用名字哈希校验顺序。
//    * 六向 FULL / CENTER / RIGID 支撑与红石导电性按实际 state 取值（ShapeProbe）。
//
//  已实现（对照反编译逐条）：
//    - 红石线：15 级衰减、连接形状（含上坡 UP、拐角补桩、trapdoor/hopper 支撑）、
//      支撑掉落、右键 cross/dot 切换；
//    - 红石灯：点亮立即 / 熄灭 4 tick 复核；
//    - 铜灯（4 种氧化程度及涂蜡变体）：放置和邻居变更复核六向供电，仅上升沿翻转
//      lit，断电保留亮灭；不传导强信号。未实现翻转音效及自然氧化；
//    - 拉杆/按钮：交互切换；按钮 stone=20 / wood=30 tick；失去支撑掉落；
//    - 红石火把/墙火把：信号源与失去支撑掉落（**不做** lit 反相/烧毁，见下方遗留）；
//    - 中继器：delay 1..4（=2/4/6/8 tick）、locked（侧向二极管输入）、定向输出、
//      放置 tick 1、右键循环 delay、短脉冲展宽（DiodeBlock.tick 的补偿排刻）；
//    - 比较器：compare/subtract、侧输入（非二极管：红石块/线功率/信号源强信号）、
//      读取 mc::containers 支持的容器（物品堆叠按 items.json）及方块状态读数：
//      各炼药锅、堆肥桶、蛋糕/蜡烛蛋糕、重生锚、蜂巢/蜂箱、末地传送门框、铜灯和
//      铜傀儡雕像；可隔一个导体读取，读数为 0 也覆盖普通输入。仅读取已有状态，
//      不在此实现进食、堆肥、给锚充能等改变状态的操作；
//      2 tick 延迟、输出信号缓存（无 BlockEntity 持久化，见遗留）、右键切模式；
//    - 观察者：朝向检测（缓存 front 状态）→ 2 tick 脉冲（2 tick 高 + 2 tick 低）；
//    - 活塞/粘性活塞：push 12 上限、不可推方块（obsidian/crying_obsidian/respawn_anchor/
//      reinforced_deepslate/硬度 -1/block-entity/推力反应 BLOCK/PUSH_ONLY 方向）、
//      DESTROY 方块破坏、slime/honey 粘连分支、收回（含粘性拉回）、准连接（QC）与
//      强信号穿导体；**即时结算**（不建 moving_piston 2 tick 动画/移动方块实体）；
//    - 光照：light_data.gen.h 已是 state 级 emission（lamp lit=15 / redstone torch=7），
//      由既有 light.cpp/play_light_mark_change 生效（本模块只做探针验证）。
//
//  明确遗留（未做/降级，绝不假装做了）：
//    1. 红石火把 lit 反相 + 8/60tick 烧毁 + 恢复：未实现（torch 只按当前 lit 状态当信号源；
//       失去支撑会掉落）；常规红石 torch 支路按 lit 静态处理；
//    2. moving_piston 动画/移动方块实体/活塞音效/BlockPistonExtend|RetractEvent：不做；
//       活塞移动同一 tick 直接落终态（最终状态与原版一致；动画中间态没有）；
//       被 DESTROY 的方块直接消失（不产生掉落实体/掉落物）；
//    3. 比较器输出信号无 BlockEntity 持久化：跨重启/重载后按输入即时重算（缓存表仅在进程内）；
//       双箱合并读数、唱片机、物品展示框等依赖方块实体或实体的特殊 analog 源未接；
//    4. 模组动态注册状态超出原版状态表时仍使用 SOLID 近似支撑和导电性。
//    5. Bukkit 事件：PlayerInteractEvent（右键红石元件）与 BlockRedstoneEvent 未派发
//       —— 事件管道在 Java 侧（Bootstrap.java）从 EV_BLOCK/EV_BLOCK_PLACE 派生，新增事件
//       类型需改 Java（不在本任务写域，已记录交接 lead）；不伪造任何 Bukkit 事件；
//    6. 其它电源：压力板/绊线/阳光传感器/探测铁轨/标靶/避雷针/陷阱箱等仍只作为"线连接形状"
//       的目标（source 列表），不产生信号（0）；
//    7. 活塞推方块实体/可移动 BE、移动中的方块（moving_piston）参与碰撞/光照：不做；
//       拉杆/按钮/墙火把失去支撑的掉落也不产生掉落物。
//
//  线程模型：规则/排刻只在 tick 线程（blockupdates 引擎）；玩家右键交互发生在
//  连接线程 —— 只做 store 读/状态计算，并通过小环形（mutex）把按钮复位/比较器同 tick
//  刷新交给 tick 线程的 mc_redstone_tick_pump()。世界变更（含引擎写回）经
//  mc_redstone_on_world_change 通知本模块（缓存/活塞 QC），由 tick 线程调用。
// ============================================================================
#pragma once

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

struct mc_chunk_store;

// 延迟刻 kind（引擎只透传，解释权在本模块）。
enum : uint32_t {
    MC_REDSTONE_KIND_BUTTON_RELEASE = 1u, // 按钮到点复位
    MC_REDSTONE_KIND_LAMP_OFF_CHECK = 2u, // 红石灯关断复核（vanilla 4 tick 延迟）
    MC_REDSTONE_KIND_REPEATER_TICK = 3u,  // 中继器延迟刻（delay*2 tick）
    MC_REDSTONE_KIND_COMPARATOR_TICK = 4u,// 比较器延迟刻（2 tick；交互切模式也同 kind）
    MC_REDSTONE_KIND_OBSERVER_TICK = 5u,  // 观察者 2 tick 脉冲
    MC_REDSTONE_KIND_PISTON_CHECK = 6u,   // 活塞 checkIfExtend（放置/QC/相邻更新）
    MC_REDSTONE_KIND_PISTON_WRITE = 7u,   // 活塞移动计划落盘（兜底排刻；计划表优先）
    MC_REDSTONE_KIND_LAMP_ON_CHECK = 8u,  // 灯放置后立即响应已存在信号（原版 getStateForPlacement lit）
    MC_REDSTONE_KIND_HOPPER_CHECK = 9u,   // 漏斗放置/被移动后重算 enabled（HopperBlock.onPlace/checkPoweredState）
    MC_REDSTONE_KIND_TORCH_TICK = 10u,    // 红石火把：反相 2 tick 延迟刻 / 烧毁 160 tick 恢复刻
    MC_REDSTONE_KIND_DAYLIGHT_TICK = 11u, // 阳光传感器：每 20 tick 更新 power
    MC_REDSTONE_KIND_PLATE_TICK = 12u,    // 压力板：实体踩踏/离开后重算 signal
    MC_REDSTONE_KIND_TORCH_RECOVER = 13u, // 红石火把烧毁后 160 tick 恢复刻（与反相刻分开以免误认领）
    MC_REDSTONE_KIND_TRIPWIRE_TICK = 14u, // 绊线/绊线钩：放置/实体触发/10 tick 复核/破坏重算
    MC_REDSTONE_KIND_PISTON_ANIM_FINAL = 15u // 活塞 moving_piston 动画：2 tick 后落终态
};

// 安装红石规则（在 mc_world_updates_init + 火把支撑规则之后调用）。
// 做的事：解析注册表里的元件 state 布局并做往返自检 → 注册 3 条规则
//        （红石线传播 / 红石灯响应 / 按钮复位），拉杆无邻居规则（开关只由交互驱动）。
// 返回 0 成功；-1 前置条件缺失（引擎未初始化 / store 为空 / 注册表缺元件 /
// state 映射自检失败）。**任何一项不自洽都整体失败**，不装半套假规则。
int mc_redstone_install(struct mc_chunk_store* store);

// 是否已安装（诊断）。
int mc_redstone_is_ready(void);
// Main-thread read of the supplied dimension. No rule registration or chunk creation.
int mc_redstone_has_neighbor_signal(struct mc_chunk_store* store, int x, int y, int z);

// 右键交互（连接线程调用）：
//   拉杆 → powered 取反；按钮 → 若未按下则按下并登记 20(stone)/30(wood) tick 复位；
//   中继器 → delay 1→2→3→4→1；比较器 → mode compare↔subtract（并触发同 tick 刷新）；
//   红石线（cross/dot）→ 形状切换。
//   返回 1 = 该坐标是可交互红石元件且已消费本次右键（*out_new = 切换后的 state，
//   可能等于原 state：按钮已按下/线形状不可变时 vanilla 也是"消费但不动作"）；
//   返回 0 = 不是可交互红石元件（调用方按原来的"放块"路径处理）。
int mc_redstone_interact(struct mc_chunk_store* store, int x, int y, int z,
                         uint32_t* out_new);

// tick 线程泵：消费连接线程登记的"按钮按下"，排"当前 tick + 20"的绝对到期刻。
// 必须在每个 server tick 调用（无论引擎队列是否为空）。
void mc_redstone_tick_pump(uint64_t tick_index);

// 遥测（tick 线程读；也允许诊断线程读，字段为累计值）。
typedef struct mc_redstone_stats {
    uint64_t wire_writes;       // 红石线规则实际写回次数
    uint64_t wire_evals;        // 红石线规则被调用次数（含无变化）
    uint64_t lamp_writes;       // 红石灯写回次数（含点亮/熄灭）
    uint64_t lamp_off_sched;    // 排"关断复核"延迟刻次数（被 dedupe 掉的不计）
    uint64_t lamp_off_dedup;    // 命中 dedupe 的次数
    uint64_t button_releases;   // 按钮复位写回次数
    uint64_t button_presses;    // 交互按下次数
    uint64_t interact_lever;    // 拉杆切换次数
    uint64_t repeater_writes;   // 中继器状态写回次数（含 locked/powered）
    uint64_t comparator_writes; // 比较器状态写回次数
    uint64_t observer_writes;   // 观察者状态写回次数
    uint64_t piston_extend;     // 活塞伸出次数
    uint64_t piston_retract;    // 活塞收回次数
    uint64_t support_drops;     // 失去支撑掉落次数（线/拉杆/按钮/火把等）
    uint64_t interact_repeater; // 中继器右键调延迟次数
    uint64_t interact_comparator; // 比较器右键切模式次数
    uint32_t press_pending;     // 尚未被 tick 泵消费的按下登记数
    // ---- round2（追加在末尾，保持既有字段偏移）----
    uint64_t torch_toggles;     // 红石火把 lit 翻转次数（反相/烧毁）
    uint64_t torch_burnouts;    // 红石火把烧毁次数（60 tick 内 8 次翻转）
    uint64_t daylight_writes;   // 阳光传感器 power 写回次数
    uint64_t plate_writes;      // 压力板状态写回次数
    uint64_t interact_daylight; // 阳光传感器右键切 inverted 次数
    // ---- round3（追加在末尾，保持既有字段偏移）----
    uint64_t tripwire_writes;      // 绊线状态写回次数（sides/powered/attached）
    uint64_t hook_writes;          // 绊线钩状态写回次数（attached/powered）
    uint64_t piston_anim_moves;    // moving_piston 中间态写入次数（动画开启时）
    uint64_t piston_anim_finalize; // moving_piston → 终态落盘次数
} mc_redstone_stats;
void mc_redstone_stats_get(mc_redstone_stats* out);

// ---------------------------------------------------------------------------
//  网络验收种子（宿主 env 门控 MCCHAJIAN_REDSTONE_NET_SEED=1 调用）
//
//  在固定坐标写入"拉杆 + 15 格红石线"（x=48 拉杆, x=49..63 线, y=-59, z=42；
//  fixture 世界该处为平坦草地/空气，见 build/tmp/redstone/net_redstone_test.py），
//  并对每个坐标 notify 方块刻引擎 —— 用于**真机客户端**验证：
//  右键拉杆（ON）-> 引擎下一 tick 把 15 格线功率算成 15..1 -> 0x08 Block Update
//  广播到客户端。
//  为什么需要种子：红石粉**物品**放置被 Java 层 item→block 映射拒绝
//  （Material.REDSTONE 非 block；映射生成器越出本任务写域），属已申报遗留；
//  本种子只用于验收"引擎/规则/广播"链路，不代表"红石粉可放置"已修。
//  返回 0 成功；-1 未安装 / store 为空 / 坐标未装载。
// ---------------------------------------------------------------------------
int mc_redstone_seed_net_demo(struct mc_chunk_store* store);

// ---------------------------------------------------------------------------
//  世界变更通知（tick 线程；连接线程的变更由 play_light_flush 批量通知）：
//  维护观察者 front 缓存、已知活塞表 + QC 重算排入、比较器输出缓存失效。
//  任何方块状态经权威写路径变化后调用；重复调用/未知坐标安全 no-op。
// ---------------------------------------------------------------------------
void mc_redstone_on_world_change(int x, int y, int z, uint32_t old_state,
                                 uint32_t new_state);

// 容器内容变化通知：复刻 Level.updateNeighbourForOutputSignal —— 对水平四向相邻
// （或其后方隔着导体的第二格）比较器执行一次 checkTickOnNeighbor（输出/缓存/供电
// 将变化 → 排 current_tick+2 的 COMPARATOR_TICK）。没有这条通知，箱子/熔炉内容变化
// 后比较器输出不会刷新（只在下一次方块变化时刷新）。
//   - mc_redstone_notify_container_change：tick 线程直接调用（熔炉 tick / 探针）。
//   - mc_redstone_queue_container_change：任意线程登记（连接线程的容器点击 commit）；
//     由 mc_redstone_tick_pump 在 tick 线程消费后按同一逻辑排刻。
void mc_redstone_notify_container_change(int x, int y, int z);
void mc_redstone_queue_container_change(int x, int y, int z);

// ---------------------------------------------------------------------------
//  round2：宿主接线（tick 线程调用；未接线时保持默认值，不伪造）
//    mc_redstone_set_day_time：每 tick 把 worldtime 的 day_time（0..23999，
//      已取模）传进来；阳光传感器按 20 tick 节拍用该值更新 power。默认 0。
//    mc_redstone_set_entities：每 tick 把在线玩家（或实体）坐标数组传入；
//      压力板在 mc_redstone_tick_pump / 规则里按"同格水平距块心 <0.7、
//      脚 y ∈ [块 y-0.01, 块 y+0.5)"计实体数并更新 pressed/power。
//      绊线按是否连接判定高度。最多 MC_LAYOUT_ENTITY_POOL_CAPACITY 个。
//      非线程安全：仅允许 tick 线程在 mc_redstone_tick_pump 之前调用
//      （内部有 mutex，但请勿跨线程依赖顺序）。传 count=0 清空。
// ---------------------------------------------------------------------------
void mc_redstone_set_day_time(int64_t day_time);
void mc_redstone_set_entities(const double* xs, const double* ys, const double* zs,
                              int count);

// 探针辅助：在给定坐标安全写入 state 并通知引擎 + 本模块（探针/测试用，返回 0 成功）。
int mc_redstone_probe_set(struct mc_chunk_store* store, int x, int y, int z,
                          uint32_t state);

// 验收探针（宿主 env 门控调用）：在 store 的已装载区块里搭场景跑规则，
// 打印 [redstone-probe] 行（场景状态 + 性能），并把改过的格子恢复原状。
// 返回 0 成功；-1 无 store / 未安装 / 找不到可用空域。
int mc_redstone_probe_run(struct mc_chunk_store* store);

#ifdef __cplusplus
}
#endif
