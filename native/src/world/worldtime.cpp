// ============================================================================
//  世界时间 / 天气状态机实现（规格见 worldtime.h）
//
//  计时口径（与 vanilla 一致的部分）：
//    - worldTime（gameTime）每 tick +1，不受 doDaylightCycle 影响；
//    - dayTime 仅当 doDaylightCycle 时 +1，到 24000 归 0；
//    - 天气只在 weather_known=1（level.dat 带天气数据）时推进，否则永久晴天。
//  与 vanilla 不同的部分（确定性优先，便于测试与复现）：
//    - 天气切换时长用固定常量（vanilla 用随机区间 12000..180000）；
//      需要随机时由上层调用 mc_worldtime_set_weather() 覆盖。
//  不变式：thundering=1 时必然 raining=1；raining=0 时 thundering 必为 0。
// ============================================================================
#include "worldtime.h"

#include <cstdio>
#include <cstring>

namespace {

constexpr int64_t kDayTicks = MC_WORLD_TIME_DAY_TICKS;

// 任意 int64 -> [0, 23999]（负数也正确回绕）。
int32_t normalize_day_time(int64_t v) {
    int64_t m = v % kDayTicks;
    if (m < 0) {
        m += kDayTicks;
    }
    return static_cast<int32_t>(m);
}

// 下雨/放晴切换：新一个周期的倒计时按"当前天气"取确定性时长。
void toggle_rain(mc_worldtime* wt) {
    wt->raining = wt->raining != 0 ? 0 : 1;
    wt->rain_time = (wt->raining != 0) ? MC_WORLD_TIME_RAIN_START_TICKS
                                       : MC_WORLD_TIME_RAIN_STOP_TICKS;
    if (wt->raining == 0 && wt->thundering != 0) {
        // 放晴即停雷（不变式）。
        wt->thundering = 0;
        wt->change_seq++;
    }
    if (wt->raining == 0) {
        wt->thunder_time = 0;
    }
    wt->change_seq++;
}

// 打雷/停雷切换：只有下雨时才可能打雷。
void toggle_thunder(mc_worldtime* wt) {
    if (wt->raining == 0) {
        // 不下雨：不可能打雷；清掉倒计时等待下一次下雨。
        if (wt->thundering != 0 || wt->thunder_time != 0) {
            wt->thundering = 0;
            wt->thunder_time = 0;
            wt->change_seq++;
        }
        return;
    }
    wt->thundering = wt->thundering != 0 ? 0 : 1;
    wt->thunder_time = (wt->thundering != 0) ? MC_WORLD_TIME_THUNDER_START_TICKS
                                             : MC_WORLD_TIME_THUNDER_STOP_TICKS;
    wt->change_seq++;
}

int32_t weather_flags(const mc_worldtime& wt) {
    return wt.raining | (wt.thundering << 1);
}

bool same_weather(const mc_worldtime& a, const mc_worldtime& b) {
    return a.weather_known == b.weather_known && a.weather_cycle == b.weather_cycle &&
           a.raining == b.raining && a.thundering == b.thundering &&
           a.clear_weather_time == b.clear_weather_time && a.rain_time == b.rain_time &&
           a.thunder_time == b.thunder_time;
}

void advance_weather_timers(mc_worldtime* wt) {
    if (wt->rain_time > 0 && --wt->rain_time == 0) toggle_rain(wt);
    if (wt->thunder_time > 0 && --wt->thunder_time == 0) toggle_thunder(wt);
}

// A cancelled natural transition keeps its old flags. Re-arm only expired
// clocks for their current phase so a veto does not fire again every tick.
void postpone_weather_timers(mc_worldtime* wt) {
    if (wt->rain_time > 0 && --wt->rain_time == 0) {
        wt->rain_time = wt->raining ? MC_WORLD_TIME_RAIN_START_TICKS : MC_WORLD_TIME_RAIN_STOP_TICKS;
    }
    if (wt->thunder_time > 0 && --wt->thunder_time == 0 && wt->raining) {
        wt->thunder_time = wt->thundering ? MC_WORLD_TIME_THUNDER_START_TICKS
                                        : MC_WORLD_TIME_THUNDER_STOP_TICKS;
    }
}

}  // namespace

extern "C" {

void mc_worldtime_init(mc_worldtime* wt, const mc_leveldat* ld) {
    if (wt == nullptr) {
        return;
    }
    std::memset(wt, 0, sizeof(*wt));
    wt->daylight_cycle = 1;  // 原版默认：推进昼夜
    wt->weather_cycle = 1;   // 原版默认：doWeatherCycle=true（推进天气倒计时/自然切换）

    if (ld == nullptr || ld->valid == 0) {
        // 无数据：不编造天气 —— 默认晴天、天气倒计时关闭（保持晴天）。
        return;
    }

    // ---- 时间 ----
    // vanilla：gameTime 读 level.dat `Time`；dayTime 总数读 `DayTime`（缺失时按
    // 老存档语义回退到 Time）。两者独立，绝不能混用（Bukkit getGameTime vs
    // getFullTime 是不同字段）。
    wt->game_time = (ld->has_time != 0) ? ld->time : 0;
    if (ld->has_day_time != 0) {
        wt->day_time_total = ld->day_time;  // 原始值（可大于 24000，不归一化）
    } else if (ld->has_time != 0) {
        // 老存档只有 Time：dayTime 按原版语义取 Time。
        wt->day_time_total = ld->time;
    } else {
        wt->day_time_total = 0;
    }
    wt->day_time = normalize_day_time(wt->day_time_total);
    wt->daylight_cycle = (ld->has_daylight_cycle != 0) ? (ld->daylight_cycle != 0 ? 1 : 0) : 1;

    // ---- 天气 ----
    const bool weather_present = (ld->has_rain_time != 0) || (ld->has_thunder_time != 0) ||
                                 (ld->has_raining != 0) || (ld->has_thundering != 0) ||
                                 (ld->has_clear_weather_time != 0);
    wt->weather_known = weather_present ? 1 : 0;
    if (!weather_present) {
        return;  // 保持晴天
    }

    wt->raining = (ld->has_raining != 0 && ld->raining != 0) ? 1 : 0;
    wt->thundering = (ld->has_thundering != 0 && ld->thundering != 0) ? 1 : 0;
    wt->rain_time = (ld->has_rain_time != 0 && ld->rain_time > 0) ? ld->rain_time : 0;
    wt->thunder_time = (ld->has_thunder_time != 0 && ld->thunder_time > 0) ? ld->thunder_time : 0;
    wt->clear_weather_time =
        (ld->has_clear_weather_time != 0 && ld->clear_weather_time > 0) ? ld->clear_weather_time
                                                                        : 0;

    // 不变式修正。
    if (wt->thundering != 0) {
        wt->raining = 1;
    }
    if (wt->clear_weather_time > 0) {
        // Restore the flags independently of the delays. A frozen world can contain
        // plugin-set rain and thunder timers even while the sky is forced clear.
        wt->raining = 0;
        wt->thundering = 0;
    }
}

int mc_worldtime_init_from_file(mc_worldtime* wt, const char* level_dat_path, char* err,
                                size_t err_cap) {
    if (wt == nullptr) {
        return MC_LEVELDAT_ERR_ARG;
    }
    mc_leveldat ld;
    const int rc = mc_leveldat_load(level_dat_path, &ld);
    if (rc != MC_LEVELDAT_OK) {
        if (err != nullptr && err_cap > 0) {
            std::snprintf(err, err_cap, "%s", ld.error[0] != '\0' ? ld.error : "level.dat 解析失败");
        }
        // 解析失败也给出"默认晴天"状态，调用方可继续 tick（不编造天气）。
        mc_worldtime_init(wt, nullptr);
        return rc;
    }
    mc_worldtime_init(wt, &ld);
    if (err != nullptr && err_cap > 0) {
        err[0] = '\0';
    }
    return MC_LEVELDAT_OK;
}

void mc_worldtime_reset(mc_worldtime* wt) {
    mc_worldtime_init(wt, nullptr);
}

void mc_worldtime_tick(mc_worldtime* wt) {
    mc_worldtime_tick_guarded(wt, nullptr, nullptr);
}

void mc_worldtime_tick_guarded(mc_worldtime* wt, mc_weather_approval approve, void* context) {
    if (wt == nullptr) {
        return;
    }
    wt->ticks++;
    wt->game_time++;  // 原版 gameTime：恒 +1（不受 doDaylightCycle 影响）

    if (wt->daylight_cycle != 0) {
        // dayTime **总数** +1（永不回绕）；day_time 只是它的 0..23999 取模视图。
        ++wt->day_time_total;
        wt->day_time = normalize_day_time(wt->day_time_total);
    }

    if (wt->weather_known == 0) {
        return;  // 无天气数据：保持晴天
    }
    if (wt->weather_cycle == 0) {
        return;  // doWeatherCycle=false：冻结天气倒计时与自然切换（vanilla advanceWeatherCycle 门控）
    }
    if (wt->clear_weather_time > 0) {
        --wt->clear_weather_time;
        // Vanilla sets a one-tick delay for both timers while the sky is clear.
        if (wt->raining == 0) {
            wt->rain_time = 1;
            wt->thunder_time = 1;
        }
        return;
    }
    if (approve != nullptr && (wt->rain_time == 1 || wt->thunder_time == 1)) {
        const mc_worldtime before = *wt;
        mc_worldtime proposal = before;
        advance_weather_timers(&proposal);
        if (weather_flags(proposal) != weather_flags(before)) {
            const bool accepted = approve(context, weather_flags(proposal)) != 0;
            // The listener saw the previous weather and can change delays or
            // freeze natural cycling. Never publish a stale transition over it.
            if (!same_weather(*wt, before)) return;
            if (!accepted) {
                postpone_weather_timers(wt);
                return;
            }
        }
    }
    advance_weather_timers(wt);
}

void mc_worldtime_tick_n(mc_worldtime* wt, int64_t n) {
    if (wt == nullptr || n <= 0) {
        return;
    }
    for (int64_t i = 0; i < n; ++i) {
        mc_worldtime_tick(wt);
    }
}

int64_t mc_worldtime_full_time(const mc_worldtime* wt) {
    // Bukkit World#getFullTime()：**总 dayTime**（level.dat `DayTime`），不是 gameTime。
    return wt != nullptr ? wt->day_time_total : 0;
}

int64_t mc_worldtime_game_time(const mc_worldtime* wt) {
    // 原版 gameTime（level.dat `Time`）；Bukkit World#getGameTime()。
    return wt != nullptr ? wt->game_time : 0;
}

int32_t mc_worldtime_day_time(const mc_worldtime* wt) {
    return wt != nullptr ? wt->day_time : 0;
}

int32_t mc_worldtime_daylight_cycle(const mc_worldtime* wt) {
    return wt != nullptr ? (wt->daylight_cycle != 0 ? 1 : 0) : 0;
}

int32_t mc_worldtime_weather_cycle(const mc_worldtime* wt) {
    return wt != nullptr ? (wt->weather_cycle != 0 ? 1 : 0) : 0;
}

int32_t mc_worldtime_raining(const mc_worldtime* wt) {
    return wt != nullptr ? (wt->raining != 0 ? 1 : 0) : 0;
}

int32_t mc_worldtime_thundering(const mc_worldtime* wt) {
    return wt != nullptr ? (wt->thundering != 0 ? 1 : 0) : 0;
}

int32_t mc_worldtime_weather_known(const mc_worldtime* wt) {
    return wt != nullptr ? (wt->weather_known != 0 ? 1 : 0) : 0;
}

int64_t mc_worldtime_rain_time(const mc_worldtime* wt) {
    return wt != nullptr ? wt->rain_time : 0;
}

int64_t mc_worldtime_thunder_time(const mc_worldtime* wt) {
    return wt != nullptr ? wt->thunder_time : 0;
}

int64_t mc_worldtime_clear_weather_time(const mc_worldtime* wt) {
    return wt != nullptr ? wt->clear_weather_time : 0;
}

int64_t mc_worldtime_ticks(const mc_worldtime* wt) {
    return wt != nullptr ? wt->ticks : 0;
}

uint64_t mc_worldtime_change_seq(const mc_worldtime* wt) {
    return wt != nullptr ? wt->change_seq : 0;
}

void mc_worldtime_set_day_time(mc_worldtime* wt, int64_t day_time) {
    if (wt == nullptr) {
        return;
    }
    // CraftWorld.setTime(long)：不是「把总数改成 t」，而是把总数**前进**到
    // 「当日时刻 = t mod 24000」：
    //   full = full + floorMod(t - full, 24000)
    // 这样 getFullTime() 的日计数保持不变、只移动当日相位（game_time 不动）。
    // （javap CraftWorld.setTime 反汇编：getFullTime() + (t - getFullTime()) % 24000，
    //   负数补偿后 setFullTime(...)。）
    const int64_t now = wt->day_time_total;
    int64_t delta = (day_time - now) % kDayTicks;
    if (delta < 0) {
        delta += kDayTicks;
    }
    const int64_t next_total = now + delta;
    const int32_t next_day = normalize_day_time(next_total);
    if (next_total != wt->day_time_total || next_day != wt->day_time) {
        wt->day_time_total = next_total;
        wt->day_time = next_day;
        wt->change_seq++;
    }
}

void mc_worldtime_set_full_time(mc_worldtime* wt, int64_t full_time) {
    if (wt == nullptr) {
        return;
    }
    // Bukkit World#setFullTime(long) → CraftWorld.setFullTime → ServerLevel.setDayTime：
    // **只写总 dayTime**，game_time（原版 gameTime）绝不能被改写（否则世界总 tick
    // 数回退、level.dat `Time` 被劫持）。线缆上 Set Time.i64#2 也发这个总数。
    const int32_t next_day = normalize_day_time(full_time);
    if (full_time != wt->day_time_total || next_day != wt->day_time) {
        wt->day_time_total = full_time;
        wt->day_time = next_day;
        wt->change_seq++;
    }
}

void mc_worldtime_set_daylight_cycle(mc_worldtime* wt, int enable) {
    if (wt == nullptr) {
        return;
    }
    const int32_t next = enable != 0 ? 1 : 0;
    if (next != wt->daylight_cycle) {
        wt->daylight_cycle = next;
        wt->change_seq++;
    }
}

void mc_worldtime_set_weather_cycle(mc_worldtime* wt, int enable) {
    if (wt == nullptr) {
        return;
    }
    const int32_t next = enable != 0 ? 1 : 0;
    if (next != wt->weather_cycle) {
        wt->weather_cycle = next;
        wt->change_seq++;
    }
}

void mc_worldtime_set_weather(mc_worldtime* wt, int raining, int thundering, int64_t rain_time,
                              int64_t thunder_time) {
    if (wt == nullptr) {
        return;
    }
    wt->weather_known = 1;
    wt->raining = raining != 0 ? 1 : 0;
    wt->thundering = thundering != 0 ? 1 : 0;
    if (wt->thundering != 0) {
        wt->raining = 1;  // 不变式：打雷必然下雨
    }
    wt->rain_time = rain_time > 0 ? rain_time : 0;
    wt->thunder_time = (wt->raining != 0 && thunder_time > 0) ? thunder_time : 0;
    wt->change_seq++;
}

void mc_worldtime_clear_weather(mc_worldtime* wt) {
    if (wt == nullptr) {
        return;
    }
    wt->weather_known = 1;
    wt->raining = 0;
    wt->thundering = 0;
    wt->rain_time = 0;
    wt->thunder_time = 0;
    wt->clear_weather_time = 0;
    wt->change_seq++;
}

int mc_worldtime_apply_weather(mc_worldtime* wt, int32_t flags, int64_t clear_time,
                               int64_t rain_time, int64_t thunder_time) {
    if (wt == nullptr || (flags != 0 && flags != 1 && flags != 3) ||
        clear_time < 0 || rain_time < 0 || thunder_time < 0 ||
        clear_time > INT32_MAX || rain_time > INT32_MAX || thunder_time > INT32_MAX ||
        (clear_time > 0 && flags != 0)) {
        return 0;
    }
    wt->weather_known = 1;
    wt->raining = flags & 1;
    wt->thundering = (flags >> 1) & 1;
    wt->clear_weather_time = clear_time;
    wt->rain_time = rain_time;
    wt->thunder_time = thunder_time;
    wt->change_seq++;
    return 1;
}

void mc_worldtime_command_weather(mc_worldtime* wt, int32_t mode, int32_t duration) {
    if (wt == nullptr || duration < 1) {
        return;
    }
    switch (mode) {
        case MC_WORLD_TIME_WEATHER_CLEAR:
            mc_worldtime_clear_weather(wt);
            wt->clear_weather_time = duration;
            break;
        case MC_WORLD_TIME_WEATHER_RAIN:
        case MC_WORLD_TIME_WEATHER_THUNDER:
            wt->clear_weather_time = 0;
            mc_worldtime_set_weather(wt, 1, mode == MC_WORLD_TIME_WEATHER_THUNDER,
                                     duration, duration);
            break;
        default:
            break;
    }
}

int mc_worldtime_should_sync(const mc_worldtime* wt, int64_t last_sync_ticks,
                             uint64_t last_change_seq, int32_t interval_ticks) {
    if (wt == nullptr) {
        return 0;
    }
    int64_t interval = interval_ticks > 0 ? interval_ticks : MC_WORLD_TIME_SYNC_INTERVAL;
    if (last_sync_ticks < 0) {
        return 1;  // 从未同步过
    }
    if (wt->change_seq != last_change_seq) {
        return 1;  // 期间有不连续变化
    }
    return (wt->ticks - last_sync_ticks) >= interval ? 1 : 0;
}

}  // extern "C"
