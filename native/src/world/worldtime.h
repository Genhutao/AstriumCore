// ============================================================================
//  世界时间 / 天气状态机（tick 级；与网络层解耦）
//
//  职责（纯状态机，不碰 socket / 不碰 store）：
//    - 双时间字段（对齐 vanilla / Bukkit，两者**不是**同一个数）：
//        game_time     = 原版 gameTime（level.dat `Time`），每 tick 恒 +1，
//                        不受 doDaylightCycle 影响；
//        day_time_total= 原版 dayTime 总数（level.dat `DayTime`），仅当
//                        doDaylightCycle 为真时 +1（**永不取模回绕**）；
//        day_time      = day_time_total mod 24000（0..23999，仅用于查询/渲染）。
//      Bukkit 映射：World#getFullTime() → day_time_total；World#getTime() →
//      day_time；World#setFullTime(t) → day_time_total=t；World#setTime(t) →
//      CraftWorld.setTime 语义（把总数前进到「当日时刻 = t」）；World#getGameTime()
//      → game_time（JNI 见 native/src/host/jvm_host.cpp）。
//    - 天气推进：按 rainTime / thunderTime 倒计时切换 raining / thundering；
//      无天气数据（weather_known=0）时**保持晴天**、不自行造天气；
//      有 clearWeatherTime 时按"强制晴天"处理（倒计时期间冻结自然切换）；
//    - 查询：当前 dayTime / 总 dayTime / gameTime / 是否下雨 / 是否打雷 / 倒计时剩余 /
//      昼夜规则；
//    - 变化序列 change_seq：任何"不连续变化"（set* / 天气切换 / 规则切换）
//      都会 +1。网络层据此实现"每 N tick 或变化时发 Set Time 包"：
//      见 mc_worldtime_should_sync()。
//
//  明确不做（接线留给上层）：
//    - 不发 Set Time 包、不写 level.dat、不读系统时钟；
//    - 不引入随机数：vanilla 的 rainTime 初值是 12000 + rand(168000)，
//      本模块用固定 k*_START/STOP_TICKS 的确定性时长（可测试、可复现）；
//      需要真随机时由上层用 mc_worldtime_set_weather() 覆盖。
//    - 自然循环只切换 rain（下雨/放晴）；thundering 不随机自发起雷 ——
//      雷暴只由 level.dat 初值（thundering/thunderTime）或 set_weather()
//      驱动。vanilla 的雷暴随机起始尚未建模（不伪造）。
//
//  线程模型：单线程（一个世界一份状态，由宿主 tick 线程独占）；无全局状态。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#include "leveldat.h"

#ifdef __cplusplus
extern "C" {
#endif

// ------------------------------------------------------------------ 常量
// 一个游戏日的 tick 数（dayTime 取值 0..23999）。
#define MC_WORLD_TIME_DAY_TICKS 24000
// 天气切换的确定性时长（替代 vanilla 的随机区间，便于测试复现）：
//   开始下雨 / 开始打雷后持续 k*_START_TICKS；放晴 / 停雷后持续 k*_STOP_TICKS。
#define MC_WORLD_TIME_RAIN_START_TICKS    12000
#define MC_WORLD_TIME_RAIN_STOP_TICKS     168000
#define MC_WORLD_TIME_THUNDER_START_TICKS 12000
#define MC_WORLD_TIME_THUNDER_STOP_TICKS  168000
// Set Time 包建议的最大间隔（每 20 tick 一次；期间有变化会立即同步）。
#define MC_WORLD_TIME_SYNC_INTERVAL 20

// ------------------------------------------------------------------ 状态
typedef struct mc_worldtime {
    // dayTime 总数（Bukkit World#getFullTime() / Clientbound Set Time 的第 2 个 i64）。
    // **不是**原版 gameTime！原版两个字段是独立的：
    //   level.dat `Time`    = gameTime（每 tick +1，不受 doDaylightCycle 影响）→ game_time
    //   level.dat `DayTime` = dayTime 总数（daylight_cycle 推进）→ day_time_total
    // 字段名 `time` 是历史名：native/src/host/jvm_host.cpp 的 mc_jni_worldtimeFullTime
    // 直接读本字段并作为 NativeBridge.worldtimeFullTime()（= Bukkit getFullTime）返回，
    // 所以它的语义必须是「总 dayTime」。两个名字是同一存储（union），任一路径一致。
    union {
        int64_t time;              // JNI 兼容别名（= day_time_total）
        int64_t day_time_total;    // 权威名：总 dayTime（可为任意 int64，不归一化）
    };
    int64_t  game_time;            // 原版 gameTime（level.dat Time；单调 +1）
    int32_t  day_time;             // 0..23999 = day_time_total mod 24000（已取模）
    int32_t  daylight_cycle;       // 1 = 推进 dayTime；0 = 冻结 dayTime

    int32_t  weather_known;        // 1 = 有 level.dat 天气数据（倒计时有效）
    int32_t  raining;              // 0/1
    int32_t  thundering;           // 0/1（恒有 raining == 1 的不变式）
    int64_t  rain_time;            // 距下次下雨/放晴的 tick；0 = 不定时
    int64_t  thunder_time;         // 距下次打雷/停雷的 tick；0 = 不定时
    int64_t  clear_weather_time;   // 强制晴天剩余 tick；>0 时冻结自然切换

    int64_t  ticks;                // 本状态机累计 tick 次数（同步节奏用）
    uint64_t change_seq;           // 不连续变化计数（同步触发用，见 should_sync）
    int32_t  weather_cycle;        // 1 = 推进天气倒计时/自然切换（doWeatherCycle）；0 = 冻结
} mc_worldtime;

// ------------------------------------------------------------------ 生命周期
// 用 level.dat 解析结果初始化；ld 为 nullptr 或 ld->valid=0 时按"默认晴天 +
// doDaylightCycle=true + weather_cycle=true + time/dayTime=0"初始化（即无数据也不编造天气）。
// 字段缺失时的默认：dayTime 由 Time 推导（若有），否则 0；天气全 0（晴天）。
// 不会失败（wt 为空则安全返回）。
void mc_worldtime_init(mc_worldtime* wt, const mc_leveldat* ld);

// 便捷：直接读 level.dat 再初始化。
// 返回 MC_LEVELDAT_OK 成功；失败返回 level.dat 的负错误码（err 写原因），
// 且 wt 被重置为空数据默认状态（晴天），调用方可安全继续 tick。
int mc_worldtime_init_from_file(mc_worldtime* wt, const char* level_dat_path, char* err,
                                size_t err_cap);

// 重置为默认晴天 / 总 dayTime=0 / gameTime=0 / 与当前已加载数据无关（幂等）。
void mc_worldtime_reset(mc_worldtime* wt);

// ------------------------------------------------------------------ 推进
// 推进 1 tick / n tick（n<=0 安全无操作）。
void mc_worldtime_tick(mc_worldtime* wt);
// The host can veto a natural change before it is visible. The callback runs only
// when rain/thunder flags would change, on the thread that advances the clock.
// Return nonzero to accept. A weather edit by the callback takes precedence.
typedef int (*mc_weather_approval)(void* context, int32_t proposed_flags);
void mc_worldtime_tick_guarded(mc_worldtime* wt, mc_weather_approval approve, void* context);
void mc_worldtime_tick_n(mc_worldtime* wt, int64_t n);

// ------------------------------------------------------------------ 查询
// 总 dayTime（Bukkit World#getFullTime() / Set Time.i64#2；**不归一化**）；空 -> 0
int64_t mc_worldtime_full_time(const mc_worldtime* wt);
// 原版 gameTime（level.dat Time；Bukkit World#getGameTime()）；空 -> 0
int64_t mc_worldtime_game_time(const mc_worldtime* wt);
int32_t mc_worldtime_day_time(const mc_worldtime* wt);      // day_time_total mod 24000；空 -> 0
int32_t mc_worldtime_daylight_cycle(const mc_worldtime* wt);  // 1/0；空 -> 0
int32_t mc_worldtime_weather_cycle(const mc_worldtime* wt);   // doWeatherCycle：1/0；空 -> 0
int32_t mc_worldtime_raining(const mc_worldtime* wt);       // 1/0；空 -> 0
int32_t mc_worldtime_thundering(const mc_worldtime* wt);    // 1/0；空 -> 0
int32_t mc_worldtime_weather_known(const mc_worldtime* wt); // 1/0；空 -> 0
int64_t mc_worldtime_rain_time(const mc_worldtime* wt);     // 空 -> 0
int64_t mc_worldtime_thunder_time(const mc_worldtime* wt);  // 空 -> 0
int64_t mc_worldtime_clear_weather_time(const mc_worldtime* wt);  // 空 -> 0
int64_t mc_worldtime_ticks(const mc_worldtime* wt);         // 空 -> 0
uint64_t mc_worldtime_change_seq(const mc_worldtime* wt);   // 空 -> 0

// ------------------------------------------------------------------ 写入（同步 / 指令 / 测试）
// 设置「当日时刻」（Bukkit World#setTime）：按 CraftWorld.setTime 语义，把
// day_time_total **前进**到「当日时刻 = day_time mod 24000」（总数只增不减），
// game_time 不变；day_time 取模后同步；变化时 change_seq +1。
void mc_worldtime_set_day_time(mc_worldtime* wt, int64_t day_time);
// 设置总 dayTime（Bukkit World#setFullTime）：只写 day_time_total（及取模后的
// day_time），**绝不修改 game_time**；变化时 change_seq +1。
void mc_worldtime_set_full_time(mc_worldtime* wt, int64_t full_time);
// 开关昼夜推进。
void mc_worldtime_set_daylight_cycle(mc_worldtime* wt, int enable);
// doWeatherCycle：开关天气倒计时/自然切换推进（0=冻结当前天气与倒计时；默认 1）。
void mc_worldtime_set_weather_cycle(mc_worldtime* wt, int enable);
// 直接设置天气（weather_known 置 1）。thundering 隐含 raining；倒计时 <=0 表示
// "不定时"（保持当前天气）。变化时 change_seq +1。
void mc_worldtime_set_weather(mc_worldtime* wt, int raining, int thundering, int64_t rain_time,
                              int64_t thunder_time);
// 清雨清雷并清零所有倒计时。
void mc_worldtime_clear_weather(mc_worldtime* wt);

// Command modes shared with NativeBridge.worldtimeCommandWeather(int, int).
typedef enum mc_worldtime_weather_mode {
    MC_WORLD_TIME_WEATHER_CLEAR = 0,
    MC_WORLD_TIME_WEATHER_RAIN = 1,
    MC_WORLD_TIME_WEATHER_THUNDER = 2,
} mc_worldtime_weather_mode;

// Publish a validated Bukkit transition after both cancellable events have run.
// Flags: bit 0 rain, bit 1 thunder. Clear weather and active rain are exclusive.
int mc_worldtime_apply_weather(mc_worldtime* wt, int32_t flags, int64_t clear_time,
                               int64_t rain_time, int64_t thunder_time);

// Set the command's weather flags and duration together. Invalid mode or duration is a no-op.
void mc_worldtime_command_weather(mc_worldtime* wt, int32_t mode, int32_t duration);

// ------------------------------------------------------------------ 网络接线（Set Time 包）
// 返回 1 表示"现在应该发 Set Time 包"：
//   - 未同步过（last_sync_ticks < 0），或
//   - 距上次同步 >= interval_ticks（interval_ticks <= 0 时取默认 20），或
//   - change_seq != last_change_seq（期间发生了不连续变化：set*/天气切换）。
// 调用方同步后自行记录 wt->ticks 与 wt->change_seq。
int mc_worldtime_should_sync(const mc_worldtime* wt, int64_t last_sync_ticks,
                             uint64_t last_change_seq, int32_t interval_ticks);

#ifdef __cplusplus
}
#endif
