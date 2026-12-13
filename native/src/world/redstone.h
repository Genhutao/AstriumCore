// ============================================================================
//  最小可用红石体系（G2）—— 在既有方块刻引擎（world/blockupdates）之上加"规则"
//
//  设计原则（铁律：不伪造、数据溯源到权威）：
//    * 引擎（blockupdates）不重写：只新增多规则槽 + 绝对到期 tick 排刻（纯增量），
//      本模块把红石行为注册成规则；
//    * 所有算法/参数来自 paper-1.21.11.jar 反汇编（net.minecraft.world.level
//      .block.RedStoneWireBlock / redstone.RedstoneWireEvaluator /
//      DefaultRedstoneWireEvaluator / SignalGetter / RedstoneLampBlock /
//      LeverBlock / ButtonBlock / RedstoneTorchBlock / PoweredBlock），
//      并已用真实 Paper 1.21.11 服务端（build/tmp/redstone/oracle_*.py）对拍；
//    * state id 映射来自 reference/mcdata/blocks.json 生成的注册表（混合进制
//      编解码，doc: docs/contracts/registry-state-v1.md），安装期做往返自检，
//      不自洽就**拒绝安装**（绝不安装假规则）。
//
//  权威参数（反汇编实测，全部有出处）：
//    - REDSTONE_MAX_LEVEL = 15，每格衰减 1（Redstone.SIGNAL_MAX / MASK=15；
//      DefaultRedstoneWireEvaluator.calculateTargetStrength 与
//      RedstoneWireEvaluator.getIncomingWireSignal 的 max(0, max-1)）；
//    - 红石线相邻电源 = 15；随后每格 -1；0 停止（15 格传播距离）；
//    - 红石线功率计算 = max(getBestNeighborSignal(15 短路),
//      getIncomingWireSignal)，而 getBestNeighborSignal 期间红石线自身不发光
//      （RedStoneWireBlock.shouldSignal=false）—— 所以"线→线"必须走衰减路径；
//    - 连接形状 = RedStoneWireBlock.getConnectionState：先按 6 邻域缺失补 SIDE
//      （上坡返回 UP），再叠加 vanilla 的"拐角补桩"规则（无南北连接 → 东西补
//      SIDE；无东西连接 → 南北补 SIDE；dot 保持 dot）；
//    - 红石线发射信号 getSignal：direction==DOWN → 0；UP → power；
//      水平方向只有该侧连接（SIDE/UP）才给 power（RedStoneWireBlock.getSignal）；
//    - 红石灯：收到 >=1 信号 → lit=true（立即）；失去信号 → scheduleTick(4)
//      （RedstoneLampBlock.neighborChanged），4 tick 后 tick() 复核仍无信号才灭；
//    - 拉杆：powered ? 15 : 0 对全部方向（LeverBlock.getSignal）；
//      getDirectSignal 只在"连接的朝向"给 15（FaceAttachedHorizontalDirectionalBlock
//      .getConnectedDirection：floor→UP / ceiling→DOWN / wall→FACING）；
//    - 按钮：stone_button = 20 tick 复位、木质按钮 = 30 tick（Blocks 静态初始化
//      new ButtonBlock(BlockSetType.STONE, 20, ...) / (OAK, 30, ...)）；
//    - 红石火把/墙火把：lit && direction != UP (墙火把是 != FACING) → 15；
//      getDirectSignal 只有 DOWN 方向给 15（RedstoneTorchBlock / WallTorch）；
//    - 红石块（PoweredBlock）：getSignal = 15 对全部方向。
//
//  明确否决（**没做**，且绝不假装做了）：
//    1. 中继器（repeater）：延迟档位 + 锁存/定向语义是一套独立状态机；本模块
//       只把它当作"连接目标/信号源"参与红石线形状与信号查询（形状照 vanilla
//       getConnectingSide 的 FACING 判定），但**不实现**它的电平/延迟/锁存。
//    2. 比较器（comparator）：同上（容器读数、比较/减法模式、侧向输入全不做）。
//    3. 观察者（observer）：朝向检测 + 2 tick 脉冲 + 需要方块更新事件流，不做；
//       仅参与红石线 shouldConnectTo 的朝向判定。
//    4. 活塞/粘性活塞：需要推动方块实体 + 移动中的方块实体/碰撞/动画，属于
//       "方块实体搬运"的独立子系统，不做。
//    5. 准连接性（quasi-connectivity）：不做（它只是活塞/投掷器/发射器的输入
//       语义，活塞本身已否决）。
//    6. 红石线的完整"爬墙/跨台阶"形状：只实现 vanilla getConnectingSide 的
//       水平 + 简单上坡（UP 形状）；支撑面用 BlockRegistry SOLID 近似
//       isFaceSturdy（完整方向性形状遮挡未建模）。
//    7. 与流体/光照的交互：不做。
//    8. 拉杆/按钮/火把的"失去支撑掉落"：不做（火把支撑已有 torch 规则；拉杆/
//       按钮/墙火把的 attach 校验未实现，属已知遗留）。
//    9. Bukkit PlayerInteractEvent / BlockRedstoneEvent：交互不派发 Bukkit 事件
//       （事件管道只从 EV_BLOCK2/EV_BLOCK_PLACE 派生，Java 侧改动越出写域）。
//   10. 红石灯/火把的**服务端光照发射**（state 级 emission）：light.cpp 的
//       emission 表是 block 级（redstone_lamp emitLight=0），state 级 emission
//       需要改 light.cpp（越出写域），本模块不做；客户端仍收到 lit=true 的
//       真实 Block Update(0x08)。
//
//  线程模型：规则/排刻只在 tick 线程（blockupdates 引擎）；玩家右键交互发生在
//  连接线程 —— 它只做 (a) store 写（apply_silent + 与网络层同一把 store 写锁）、
//  (b) 压入无锁以外的小环形（本模块内部 mutex），由 tick 线程的
//  mc_redstone_tick_pump() 消费并排"20 tick 后按钮复位"的绝对到期刻。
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
    MC_REDSTONE_KIND_LAMP_OFF_CHECK = 2u  // 红石灯关断复核（vanilla 4 tick 延迟）
};

// 安装红石规则（在 mc_world_updates_init + 火把支撑规则之后调用）。
// 做的事：解析注册表里的元件 state 布局并做往返自检 → 注册 3 条规则
//        （红石线传播 / 红石灯响应 / 按钮复位），拉杆无邻居规则（开关只由交互驱动）。
// 返回 0 成功；-1 前置条件缺失（引擎未初始化 / store 为空 / 注册表缺元件 /
// state 映射自检失败）。**任何一项不自洽都整体失败**，不装半套假规则。
int mc_redstone_install(struct mc_chunk_store* store);

// 是否已安装（诊断）。
int mc_redstone_is_ready(void);

// 右键交互（连接线程调用）：
//   拉杆 → powered 取反；按钮 → 若未按下则按下并登记 20 tick 复位。
//   返回 1 = 该坐标是可交互红石元件且已消费本次右键（*out_new = 切换后的 state，
//   可能等于原 state：按钮已按下时 vanilla 也是"消费但不动作"）；
//   返回 0 = 不是拉杆/按钮（调用方按原来的"放块"路径处理）。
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
    uint32_t press_pending;     // 尚未被 tick 泵消费的按下登记数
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

// 验收探针（宿主 env 门控调用）：在 store 的已装载区块里搭场景跑规则，
// 打印 [redstone-probe] 行（场景状态 + 性能），并把改过的格子恢复原状。
// 返回 0 成功；-1 无 store / 未安装 / 找不到可用空域。
int mc_redstone_probe_run(struct mc_chunk_store* store);

#ifdef __cplusplus
}
#endif
