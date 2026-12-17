// ============================================================================
//  /tick 控制：世界 tick 冻结 / 单步 / 冲刺 / 目标速率
//
//  语义（诚实声明）：
//    * freeze   —— hold（对外服务）tick 循环暂停"世界/游戏 tick"：不执行方块刻、光照 flush、
//                  begin_tick（事件/时间/实体/网络世界同步）、不推进 tick 号；但 JVM tick 与
//                  网络命令仍被服务（/tick unfreeze、/tick step、聊天、/stop 等照常响应）。
//                  main 启动阶段固定 --ticks 的初始化 tick 不归 /tick 管。
//    * step N   —— 仅在冻结时有效：继续执行 N 个真实世界 tick 后自动回到冻结。
//    * sprint T —— 未冻结时有效：连续 T 个世界 tick 不等待节拍（尽快执行），结束后从当前
//                  时刻重新对齐 20 TPS 节拍（不积压欠账）。
//    * rate R   —— 目标 tick 速率 1..10000（默认 20）：hold 循环节拍周期 = 1e6/R 微秒。
//  状态为进程级（宿主主线程 tick 循环读写；JNI 只在 JVM tick 线程/命令线程访问）。
// ============================================================================
#pragma once

#include <cstdint>

namespace mcchajian::host::tickctl {

/** 快照（/tick query 与诊断用）。 */
struct Snapshot {
    bool frozen;
    int rate;             // 目标 tick 速率（1..10000，默认 20）
    int sprint_remaining; // 还剩多少冲刺 tick
    int pending_steps;    // 冻结期间还欠多少单步 tick
};

Snapshot snapshot();

bool frozen();
int rate();
int sprint_remaining();
int pending_steps();

void set_frozen(bool value);
/** 设置目标速率（夹取到 1..10000）。 */
void set_rate(int value);
/** 安排冲刺（ticks<=0 忽略；冻结时拒绝，由命令层先校验）。 */
void sprint(int ticks);
/** 冻结时追加单步 tick（ticks<=0 忽略）。 */
void step(int ticks);

/** 本次循环是否应执行一个真实世界 tick（未冻结，或冻结但仍有单步待执行）。 */
bool should_run_world_tick();
/** 一个真实世界 tick 执行完毕后调用：消耗单步 / 递减冲刺计数。 */
void note_world_tick_done();
/** 是否处于冲刺 tick（用于 tick 循环决定不等待节拍）。 */
bool sprinting();

/** 复位到初始状态（关闭/自测用）。 */
void reset();

} // namespace mcchajian::host::tickctl
