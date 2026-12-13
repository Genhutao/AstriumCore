// ============================================================================
//  自动尺寸模型 —— 实现（B1，纯函数：无 I/O、无全局状态，可直接单测）
//
//  公式（与 docs 计划一致；total 为保守估计，允许父子区域重复计数）：
//    chunks   = store_area²
//    VIEW     = 64 + chunks*8 + chunks*24*8        （v2 段指针表：头 + 表 + 指针区）
//    cmdcap   = next_pow2(max(16384, players*512))
//    CMDRING  = 64 + cmdcap*32
//    evcap    = next_pow2(max(1024, chunks*24))
//    EVENTRING= evcap*32
//    entcap   = next_pow2(max(64, players*4))
//    ENTITY   = entcap*48
//    REGTABLE = 29671*2
//    DEFAULTSTATE = 1166*2
//    BRIDGE   = 128 + cmdcap*32 + evcap*32          （保守估计：头 + 命令环 + 事件环）
//    total    = 上述各项之和
//
//  校验：total > max_mb*1MiB -> ok=0，err 写明超出量与建议 max_mb；
//        容量覆盖值非 2 的幂 -> 向上取整并写 warn（继续出方案，不算失败）。
// ============================================================================
#include "layout.h"

#include <cstdarg>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>

namespace {

constexpr std::uint64_t kMiB            = 1024ULL * 1024ULL;
constexpr std::uint64_t kDefaultMaxMb   = 2048ULL;
constexpr std::uint64_t kRegStateCount  = 29671ULL; // stateId 数（registry-state-v1）
constexpr std::uint64_t kRegBlockCount  = 1166ULL;  // 方块数（registry-state-v1）
constexpr std::uint64_t kMinCmdCap      = 16384ULL;
constexpr std::uint64_t kMinEventCap    = 1024ULL;
constexpr std::uint64_t kMinEntityCap   = 64ULL;
constexpr std::uint64_t kCmdPlayersMul  = 512ULL;
constexpr std::uint64_t kEvChunksMul    = 24ULL;
constexpr std::uint64_t kEntPlayersMul  = 4ULL;
constexpr std::uint64_t kCmdRecordBytes = 32ULL;
constexpr std::uint64_t kEvRecordBytes  = 32ULL;
constexpr std::uint64_t kEntitySlot     = 48ULL;
constexpr std::uint64_t kCmdRingHeader  = 64ULL;
constexpr std::uint64_t kBridgeHeader   = 128ULL;
constexpr std::uint64_t kViewHeader     = 64ULL;
constexpr std::uint64_t kViewTableBytes = 8ULL;  // chunk table：每区块 8 B
constexpr std::uint64_t kViewPtrBytes   = 24ULL * 8ULL; // 每区块 24 段 × 8 B

// 向上取整到 2 的幂（0 -> 1）。溢出时返回 1<<63（调用方再按上限拒绝）。
std::uint64_t next_pow2(std::uint64_t v) noexcept {
    if (v <= 1ULL) {
        return 1ULL;
    }
    const std::uint64_t max_pow2 = 1ULL << 63;
    if (v > max_pow2) {
        return max_pow2;
    }
    --v;
    v |= v >> 1;
    v |= v >> 2;
    v |= v >> 4;
    v |= v >> 8;
    v |= v >> 16;
    v |= v >> 32;
    return v + 1ULL;
}

bool is_pow2(std::uint64_t v) noexcept {
    return (v != 0ULL) && ((v & (v - 1ULL)) == 0ULL);
}

// 带长度追踪的格式化追加（warn 可能多段）。
void append_format(char* buf, std::size_t cap, std::size_t* used, const char* fmt, ...) noexcept {
    if (*used >= cap) {
        return;
    }
    va_list ap;
    va_start(ap, fmt);
    const int n = std::vsnprintf(buf + *used, cap - *used, fmt, ap);
    va_end(ap);
    if (n <= 0) {
        return;
    }
    const std::size_t added = static_cast<std::size_t>(n);
    if (added >= cap - *used) {
        *used = cap - 1; // 截断：snprintf 已在 cap-1 处写 NUL
    } else {
        *used += added;
    }
}

// 取有效容量：override 优先（非 2 幂则向上取整 + warn）。
std::uint64_t resolve_capacity(const char* field, std::uint32_t override_value,
                               std::uint64_t automatic_cap, bool* use_auto,
                               char* warn, std::size_t warn_cap, std::size_t* warn_len) {
    *use_auto = (override_value == 0u);
    if (*use_auto) {
        return automatic_cap;
    }
    const std::uint64_t requested = static_cast<std::uint64_t>(override_value);
    if (is_pow2(requested)) {
        return requested;
    }
    const std::uint64_t rounded = next_pow2(requested);
    append_format(warn, warn_cap, warn_len,
                  "%s=%llu 不是 2 的幂，已向上取整为 %llu；", field,
                  static_cast<unsigned long long>(requested),
                  static_cast<unsigned long long>(rounded));
    return rounded;
}

// 容量溢出到 u64 的极端输入（players 极大）直接判错。
constexpr std::uint64_t kMaxAreaBytes = 1ULL << 63; // 单项 > 8 EiB 视为不可用

} // namespace

extern "C" int mc_shm_make_plan(const mc_shm_input* in, mc_shm_plan* out) {
    if (in == nullptr || out == nullptr) {
        return -1;
    }

    std::memset(out, 0, sizeof(*out));
    out->ok = 1;

    std::size_t warn_len = 0;
    out->warn[0] = '\0';
    out->err[0]  = '\0';

    const std::uint64_t area = static_cast<std::uint64_t>(in->store_area);
    if (area == 0ULL) {
        out->ok = 0;
        std::snprintf(out->err, sizeof(out->err),
                      "store_area=0 非法：必须 >= 1（area×area 为区块数）");
        return 0;
    }
    // store 视图上限 4096 区块（storeview 的 kMaxChunks），即 area <= 64。
    if (area > 64ULL) {
        out->ok = 0;
        std::snprintf(out->err, sizeof(out->err),
                      "store_area=%llu 超上限 64（store 视图最多 4096 区块）",
                      static_cast<unsigned long long>(area));
        return 0;
    }

    const std::uint64_t chunks = area * area;
    const std::uint64_t players = static_cast<std::uint64_t>(in->players);

    // ---- 各环容量（自动值） -------------------------------------------------
    const std::uint64_t auto_cmd = next_pow2(
        (players > (16384ULL / kCmdPlayersMul) ? players * kCmdPlayersMul : kMinCmdCap));
    const std::uint64_t auto_ev = next_pow2(
        (chunks > (kMinEventCap / kEvChunksMul) ? chunks * kEvChunksMul : kMinEventCap));
    const std::uint64_t auto_ent = next_pow2(
        (players > (kMinEntityCap / kEntPlayersMul) ? players * kEntPlayersMul : kMinEntityCap));

    bool cmd_auto = true;
    bool ev_auto  = true;
    bool ent_auto = true;
    const std::uint64_t cmdcap =
        resolve_capacity("cmd_cap_override", in->cmd_cap_override, auto_cmd, &cmd_auto,
                         out->warn, sizeof(out->warn), &warn_len);
    const std::uint64_t evcap =
        resolve_capacity("event_cap_override", in->event_cap_override, auto_ev, &ev_auto,
                         out->warn, sizeof(out->warn), &warn_len);
    const std::uint64_t entcap =
        resolve_capacity("entity_cap_override", in->entity_cap_override, auto_ent, &ent_auto,
                         out->warn, sizeof(out->warn), &warn_len);
    (void)cmd_auto;
    (void)ev_auto;
    (void)ent_auto;

    // ---- 各项字节数 ---------------------------------------------------------
    // 下标 = MC_LA_*；area_bytes[0] 未用，恒 0。
    out->area_bytes[MC_LA_VIEW] =
        kViewHeader + chunks * kViewTableBytes + chunks * kViewPtrBytes;
    out->area_bytes[MC_LA_CMDRING] = kCmdRingHeader + cmdcap * kCmdRecordBytes;
    out->area_bytes[MC_LA_EVENTRING] = evcap * kEvRecordBytes;
    out->area_bytes[MC_LA_ENTITY] = entcap * kEntitySlot;
    out->area_bytes[MC_LA_REGTABLE] = kRegStateCount * 2ULL;
    out->area_bytes[MC_LA_DEFAULTSTATE] = kRegBlockCount * 2ULL;
    out->area_bytes[MC_LA_BRIDGE] =
        kBridgeHeader + cmdcap * kCmdRecordBytes + evcap * kEvRecordBytes;
    // area_bytes[MC_LA_WORLD]：世界块不在自动尺寸模型内（公式未含），保持 0。

    // 极端输入保护：单项异常巨大直接判错（避免 total 失去意义）。
    for (int i = 1; i <= MC_LA_DEFAULTSTATE; ++i) {
        if (out->area_bytes[i] >= kMaxAreaBytes) {
            out->ok = 0;
            std::snprintf(out->err, sizeof(out->err),
                          "area kind=%d 单项字节数溢出（players=%llu 过大）",
                          i, static_cast<unsigned long long>(players));
            return 0;
        }
    }

    // ---- 合计与上限校验 -----------------------------------------------------
    std::uint64_t total = 0;
    for (int i = 1; i <= MC_LA_DEFAULTSTATE; ++i) {
        total += out->area_bytes[i];
    }
    out->total_bytes = total;

    std::uint64_t max_mb = in->max_mb;
    if (max_mb == 0ULL) {
        max_mb = kDefaultMaxMb;
        append_format(out->warn, sizeof(out->warn), &warn_len,
                      "max_mb=0，按默认 %llu MiB 处理；",
                      static_cast<unsigned long long>(kDefaultMaxMb));
    }
    const std::uint64_t limit = max_mb * kMiB;
    if (total > limit) {
        const std::uint64_t over = total - limit;
        const std::uint64_t over_mb = (over + kMiB - 1ULL) / kMiB;
        const std::uint64_t suggest_mb = (total + kMiB - 1ULL) / kMiB;
        out->ok = 0;
        std::snprintf(out->err, sizeof(out->err),
                      "total_bytes=%llu 超过上限 %llu MiB（超出 %llu 字节 ≈ %llu MiB）；"
                      "建议 max_mb>=%llu（当前 max_mb=%llu）",
                      static_cast<unsigned long long>(total),
                      static_cast<unsigned long long>(max_mb),
                      static_cast<unsigned long long>(over),
                      static_cast<unsigned long long>(over_mb),
                      static_cast<unsigned long long>(suggest_mb),
                      static_cast<unsigned long long>(max_mb));
        return 0;
    }

    out->ok = 1;
    return 1;
}
