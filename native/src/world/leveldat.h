// ============================================================================
//  level.dat 解析（gzip 压缩的 NBT；世界元数据）
//
//  数据来源：<world>/level.dat —— 单条 gzip member 包裹的 NBT（大端）。
//  顶层固定是 { Data: { ... } }，本模块只取世界时间 / 天气 / 出生点 / 种子等
//  元数据字段，其余标签原样跳过（NBT 树由 bridge/nbt.* 通用实现解析，本模块
//  复用它，不重复实现 NBT 编解码）。
//
//  兼容两种 level.dat 字段布局（真实存档两种都出现过）：
//    - 经典（≤1.21 常见）：
//        Time(Long) / DayTime(Long) / RandomSeed(Long) /
//        GameRules{ doDaylightCycle: String "true"|"false" } /
//        rainTime / raining / thunderTime / thundering /
//        SpawnX / SpawnY / SpawnZ / SpawnAngle /
//        LevelName(String) / version(Int) / DataVersion(Int)
//    - 新式（本仓库实测 Paper 1.21.11 存档）：
//        game_rules{ minecraft:advance_time: Byte 0|1, ... } /
//        spawn{ pos: IntArray[3], pitch: Float, yaw: Float, dimension: String } /
//        WorldGenSettings{ seed: Long, ... } /
//        Version{ Name: String, Id: Int, ... } / DataVersion(Int)
//  两套字段都存在时以经典字段优先（经典字段是显式规范名），其次新式。
//
//  失败语义（**绝不返回"全 0 看起来正常"的成功**）：
//    - 文件不存在 / 读失败        -> MC_LEVELDAT_ERR_IO
//    - 不是合法 gzip（含截断）    -> MC_LEVELDAT_ERR_GZIP
//    - 解压后不是合法 NBT         -> MC_LEVELDAT_ERR_NBT
//    - 顶层缺 Data 或 Data 非复合 -> MC_LEVELDAT_ERR_DATA
//    - Data 复合为空（字段全丢）  -> MC_LEVELDAT_ERR_DATA
//  失败时 out->valid=0、out->error 写明原因，函数返回对应负错误码。
//  单个字段缺失**不算**失败：对应 has_* = 0，值置为安全默认（调用方据此决定
//  是"保持晴天/不下雨"还是回退）。
//
//  线程模型：无全局状态，纯函数 + 调用方持有的 out（结构体内无堆内存，
//  因此 mc_leveldat_free() 只需清零，幂等）。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>
#include "gameplay_rules.h"

#ifdef __cplusplus
extern "C" {
#endif

// ------------------------------------------------------------------ 错误码
#define MC_LEVELDAT_OK        0
#define MC_LEVELDAT_ERR_ARG  -1  // path/out 为空
#define MC_LEVELDAT_ERR_IO   -2  // 打开/读取失败
#define MC_LEVELDAT_ERR_GZIP -3  // gzip 头/体/CRC/长度非法（含截断）
#define MC_LEVELDAT_ERR_NBT  -4  // 解压后不是合法 NBT 树
#define MC_LEVELDAT_ERR_DATA -5  // 缺 Data 标签，或 Data 不是 Compound

// 固定缓冲区容量（超长名字按 NUL 结尾截断，不失败）。
#define MC_LEVELDAT_LEVEL_NAME_CAP    128
#define MC_LEVELDAT_VERSION_NAME_CAP  64
#define MC_LEVELDAT_ERROR_CAP         256

// ------------------------------------------------------------------ 解析结果
// 所有 has_* 是"文件里是否存在该字段"的显式标记；字段缺失时值为安全默认：
//   time/day_time = 0、daylight_cycle = 1（原版默认 true）、天气 = 0（晴天）、
//   spawn = (0,0,0)、seed = 0。
typedef struct mc_leveldat {
    int32_t valid;                          // 1 = 解析成功；0 = 失败（看 error）
    char    error[MC_LEVELDAT_ERROR_CAP];   // 失败原因（UTF-8，NUL 结尾）

    // ---- 时间 ----
    int64_t time;                // Data.Time：世界总时间（tick）
    int32_t has_time;
    int64_t day_time;            // Data.DayTime：原始值（可能是未取模的大数）
    int32_t has_day_time;

    // ---- 昼夜循环 ----
    int32_t has_daylight_cycle;
    int32_t daylight_cycle;      // 1 = 推进昼夜（GameRules.doDaylightCycle / advance_time）

    // ---- 天气 ----
    int64_t rain_time;           // 距下次下雨/放晴的 tick 数
    int32_t has_rain_time;
    int64_t thunder_time;        // 距下次打雷/停雷的 tick 数
    int32_t has_thunder_time;
    int32_t raining;             // 0/1
    int32_t has_raining;
    int32_t thundering;          // 0/1
    int32_t has_thundering;
    int64_t clear_weather_time;  // 服务端强制晴天剩余 tick
    int32_t has_clear_weather_time;

    // ---- 出生点 ----
    int32_t spawn_x;
    int32_t spawn_y;
    int32_t spawn_z;
    int32_t has_spawn_pos;       // SpawnX/Y/Z 齐全，或 spawn.pos[3] 存在
    double  spawn_angle;         // 度（SpawnAngle / spawn.yaw）
    int32_t has_spawn_angle;

    // ---- 种子 ----
    int64_t random_seed;         // RandomSeed / WorldGenSettings.seed
    int32_t has_random_seed;

    // ---- 名称 / 版本 ----
    char    level_name[MC_LEVELDAT_LEVEL_NAME_CAP];
    int32_t has_level_name;
    char    version_name[MC_LEVELDAT_VERSION_NAME_CAP];
    int32_t version_id;
    int32_t has_version;         // 经典 version 或新式 Version.Id 存在
    int32_t data_version;        // DataVersion
    int32_t has_data_version;
    int32_t has_difficulty;
    int32_t difficulty;
    int32_t has_difficulty_locked;
    int32_t difficulty_locked;

    // ---- 运行期 gamerules（round 145：启动加载 / 关停写回）----
    // 新式 game_rules 键（minecraft:pvp / block_drops / mob_drops / spawn_mobs /
    // random_tick_speed / advance_weather / fire_spread_radius_around_player /
    // keep_inventory / immediate_respawn）；旧式 GameRules 字符串亦兼容读取。
    // has_*=0 表示存档未写该规则 -> 调用方保持运行期默认（不覆盖）。
    // do_fire_tick：从 fire_spread_radius_around_player(Int) 投影：-1 或 >0 为 true、0 为 false。
    int32_t has_pvp;              int32_t pvp;
    int32_t has_do_tile_drops;    int32_t do_tile_drops;
    int32_t has_do_mob_loot;      int32_t do_mob_loot;
    int32_t has_do_mob_spawning;  int32_t do_mob_spawning;
    int32_t has_random_tick_speed; int32_t random_tick_speed;
    int32_t has_do_weather_cycle; int32_t do_weather_cycle;
    int32_t has_do_fire_tick;     int32_t do_fire_tick;
    int32_t has_keep_inventory;   int32_t keep_inventory;
    int32_t has_immediate_respawn; int32_t immediate_respawn;
    // round 146：minecraft:max_block_modifications(Int) / 旧式 commandModificationBlockLimit；
    // 仅接受 >=1 的值（无效值视为缺失，保持默认 32768）。
    int32_t has_max_block_modifications; int32_t max_block_modifications;
} mc_leveldat;

// 解析 path 指向的 level.dat（gzip NBT）。
// 返回 MC_LEVELDAT_OK(0) 成功；否则负错误码，并已写 out->error。
// out 会被整体覆盖（先清零再填），调用方无需预先初始化。
// 失败后 out 内所有数值字段均为 0、valid=0 —— 调用方必须检查返回值。
int mc_leveldat_load(const char* path, mc_leveldat* out);
// Optional spawn.pitch output, zero for legacy data. Keep the old C struct layout.
int mc_leveldat_load_with_pitch(const char* path, mc_leveldat* out, double* pitch);
// Additional gameplay outputs leave the original mc_leveldat layout unchanged.
int mc_leveldat_load_gameplay(const char* path, mc_leveldat* out, double* pitch,
                              int* fire_radius, mc_gameplay_values* gameplay);

// 释放/清空（结构体无堆分配，等价于清零；nullptr 安全，可重复调用）。
void mc_leveldat_free(mc_leveldat* out);

// 失败原因（valid=1 或 out 为空时返回 ""；否则返回 out->error，永不为 nullptr）。
const char* mc_leveldat_error(const mc_leveldat* out);

#ifdef __cplusplus
}

#include <array>

struct mc_nbt_tag;
namespace mc::flat {
constexpr int kHeight = 384;
enum class Completion { none, existing, missing };
struct Preset {
    std::array<std::uint16_t, kHeight> layers{};
    std::int32_t data_version = 0; // zero when this generator cannot be reproduced
    bool structures_disabled = false;
    bool classic_754 = false;
};

Preset load_preset(const char* region_dir);
// Checks modern early-chunk NBT before generation and again before writeback.
bool can_complete(mc_nbt_tag* root, int cx, int cz, const Preset& preset);
}
#endif
