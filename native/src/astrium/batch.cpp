// ============================================================================
//  Astrium 批量方块 API 内核实现（ASTRIUM_CAP_SIMD_BATCH / ASTRIUM_CAP_BATCH_STATUS）
//
//  性能结构（与 plugin.h 的 ABI v1 约定一致：只填实现，不改 ABI 版本）
//  ---------------------------------------------------------------------------
//  1) 按区块分组：一次批次内维护"当前区块"缓存（cx, cz + 24 个段指针槽）。
//     切换区块时才调 mc_store_section_ptr（每段一次，一次填满 24 个）；同一区块内
//     的批量访问**逐格不再查 grid、不再调 store**。
//  2) 按 section 分组：段指针已按段索引缓存，段内只算
//     local = ((y+64)&15)*256 + (z&15)*16 + (x&15)，一次 u16 读 / 写。
//  3) SIMD：读路径对"连续同段坐标"（同一 y/z、x 从 16 对齐处连续 16 格）走
//     AVX2 一次搬 32 字节（16 个 u16）。运行时用 IsProcessorFeaturePresent 检测
//     （GCC/Clang 用 __builtin_cpu_supports），不支持则整条路径回退标量；
//     随机坐标走标量分组路径 —— 两条路径的返回值逐位一致。
//  4) 写路径的并发语义（复用 fix-concurrency 的同一套机制）：
//     - 段已分配：段内 2B 对齐写。store 契约（store.cpp 头注释）明确该写是
//       "硬件原子、多线程后写者赢"；本实现用 std::atomic_ref store(relaxed) 表达
//       同一语义（x86-64 上就是普通 mov）。
//     - 段未分配：**不自己分配**，改走 mc_store_apply_silent —— 它内部就是
//       store 的 store_apply_block_ex：CAS 安装段指针 + 发布前写入 + acq_rel 发布
//       + v2 指针槽刷新（与 block_set 同一条分配/发布路径）。
//     - 未装载区块：明确返回 ASTRIUM_ERR_NOT_LOADED，不静默写。
//     - 需要"与 block_set 完全一样的事件语义"时用 commit 模式
//       （ASTRIUM_BATCH_SET_MODE=commit 或 astrium_batch_set_mode_override(1)）：
//       mc_store_set 入覆盖层 + 单次 mc_store_commit，会产生 EV_BLOCK2 事件。
//
//  说明：直写快路径不产生 EV_BLOCK2 事件（批量 API 的定位是读写热路径；事件链路
//  需要覆盖层顺序语义与逐格事件，那一路由 commit 模式提供）。
// ============================================================================
#if defined(_MSC_VER) && !defined(_CRT_SECURE_NO_WARNINGS)
#define _CRT_SECURE_NO_WARNINGS // std::getenv：宿主构建已全局定义，这里保证独立编译也 0 warning
#endif

#include "batch.h"

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <cstring>

#include "astrium/plugin.h"
#include "store.h"

#if defined(_MSC_VER)
#pragma runtime_checks("", off)
#pragma optimize("", on)
#endif

#if defined(_M_IX86) || defined(_M_X64)
#define ASTRIUM_BATCH_X86 1
#include <immintrin.h>
#endif

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#endif

namespace {

// ---- store 契约常量（与 native/src/bridge/store.cpp 的坐标域一致）-------------
//   y ∈ [-64, 319]（384 格 = 24 段 × 16），x/z 世界域 ±2^20（区块 ±2^16）。
constexpr int           kSectionShift = 4;
constexpr int           kSectionMask  = 15;
constexpr int           kSections     = 24;
constexpr int           kMinY         = -64;
constexpr int           kYSpan        = 384;
constexpr int           kChunkLimit   = (1 << 20) / 16;
constexpr std::uint32_t kMaxBatchCount = 1u << 20;
constexpr int           kNoChunk      = -(1 << 30); // 区块缓存哨兵（不会与合法 cx 相等）

// ---- 运行期开关（惰性初始化）------------------------------------------------
int g_simd_detected = -1; // -1 未检测；0 无 AVX2；1 有 AVX2
int g_simd_override = -1; // -1 自动；0 强制标量；2 强制 AVX2
int g_set_mode      = -1; // -1 未初始化；0 直写快路径；1 commit（事件）模式
int g_env_loaded    = 0;

// CPU/OS 是否支持 AVX2。
// Windows：IsProcessorFeaturePresent(40 = PF_AVX2_INSTRUCTIONS_AVAILABLE)。该宏在
// 部分 SDK 版本里没有定义，这里用契约值字面量；39 = PF_AVX_INSTRUCTIONS_AVAILABLE
// （AVX2 的前提：OS 必须已启用 XSAVE 上下文）。
bool detect_avx2_cpu() {
#if defined(ASTRIUM_BATCH_X86) && defined(_WIN32)
    constexpr DWORD kPfAvx2 = 40;
    constexpr DWORD kPfAvx  = 39;
    if (::IsProcessorFeaturePresent(kPfAvx2) == 0) {
        return false;
    }
    return ::IsProcessorFeaturePresent(kPfAvx) != 0;
#elif defined(ASTRIUM_BATCH_X86) && defined(__GNUC__)
    __builtin_cpu_init();
    return __builtin_cpu_supports("avx2") != 0;
#else
    return false; // 非 x86：没有 AVX2，走标量
#endif
}

void load_env_once() {
    if (g_env_loaded != 0) {
        return;
    }
    g_env_loaded = 1;
    if (g_simd_override == -1) {
        const char* env = std::getenv("ASTRIUM_BATCH_SIMD");
        if (env != nullptr) {
            if (std::strcmp(env, "scalar") == 0) {
                g_simd_override = 0;
            } else if (std::strcmp(env, "avx2") == 0) {
                g_simd_override = 2;
            }
        }
    }
    if (g_set_mode == -1) {
        const char* env = std::getenv("ASTRIUM_BATCH_SET_MODE");
        g_set_mode = (env != nullptr && std::strcmp(env, "commit") == 0) ? 1 : 0;
    }
}

int simd_level_now() {
    load_env_once();
    if (g_simd_override == 0) {
        return 0;
    }
    if (g_simd_detected < 0) {
        g_simd_detected = detect_avx2_cpu() ? 1 : 0;
    }
    return (g_simd_detected != 0) ? 2 : 0;
}

int set_mode_now() {
    load_env_once();
    return g_set_mode == 1 ? 1 : 0;
}

// 逐元素坐标分类（与 mc_store_get / mc_store_set 的域判定一致）：
//   0                      = 已装载矩形内（区块本身可能未分配 -> 全 air）
//   ASTRIUM_ERR_RANGE      = y 越界，或 x/z 超出世界域
//   ASTRIUM_ERR_NOT_LOADED = 世界域内，但该区块不在 store 的已装载矩形里
inline int classify_coord(int x, int y, int z, int cx0, int cz0, int cx1, int cz1) {
    if (static_cast<unsigned>(y - kMinY) >= static_cast<unsigned>(kYSpan)) {
        return ASTRIUM_ERR_RANGE;
    }
    const int cx = x >> kSectionShift;
    const int cz = z >> kSectionShift;
    // 已装载矩形是 mc_store_load_region 校验过的（恒在世界域内），因此先判矩形：
    if (cx >= cx0 && cx < cx1 && cz >= cz0 && cz < cz1) {
        return ASTRIUM_OK;
    }
    // 矩形外：区分"世界域越界"(RANGE) 与"区块未装载"(NOT_LOADED)。
    if (static_cast<unsigned>(cx + kChunkLimit) >= static_cast<unsigned>(2 * kChunkLimit) ||
        static_cast<unsigned>(cz + kChunkLimit) >= static_cast<unsigned>(2 * kChunkLimit)) {
        return ASTRIUM_ERR_RANGE;
    }
    return ASTRIUM_ERR_NOT_LOADED;
}

// 把 out[0..count) 清零（无效元素 = air 语义，与 block_get 一致）。
void zero_out(uint16_t* out, uint32_t count) {
    std::memset(out, 0, static_cast<std::size_t>(count) * sizeof(uint16_t));
}

// 把 status[0..count) 填成同一错误码（整批不可用时的元素级状态）。
void fill_status(int8_t* status, int code, uint32_t count) {
    std::memset(status, static_cast<int>(static_cast<int8_t>(code)),
                static_cast<std::size_t>(count));
}

// 按区块分组：一次填满某区块的 24 个段指针（nullptr = 该段未分配 = 全 air）。
// 每切换一次区块才调用一次，同一区块内的批量访问不再逐格查 grid / 调 store。
void fill_sections(mc_chunk_store* s, int cx, int cz, const std::uint16_t** sec) {
    for (int si = 0; si < kSections; ++si) {
        sec[si] = mc_store_section_ptr(s, cx, cz, si);
    }
}

// 段内局部偏移：local = ((y+64)&15)*256 + (z&15)*16 + (x&15)。
inline std::size_t local_index(int yr, int x, int z) {
    return static_cast<std::size_t>(((yr & kSectionMask) << 8) |
                                    ((z & kSectionMask) << 4) |
                                    (x & kSectionMask));
}

#if defined(_MSC_VER)
#define ASTRIUM_BATCH_NOINLINE __declspec(noinline)
#else
#define ASTRIUM_BATCH_NOINLINE __attribute__((noinline))
#endif

// ---------------------------------------------------------------- 热循环的区块/段缓存
// 一次批次内维护"当前区块"缓存：区块原点 base_x/base_z + 24 个段指针槽。
// 冷路径（跨区块 / 越界 / 首次进入）不内联到热循环里 —— 实测能明显降低热循环的
// 寄存器压力与 uop 数（热路径只需要 p / out / i / count / base / sec 指针）。
struct GetCache {
    mc_chunk_store*      store;
    const std::uint16_t* sec[kSections];
    int                  base_x;
    int                  base_z;
    int                  cx0;
    int                  cz0;
    int                  cx1;
    int                  cz1;
};

void cache_init(GetCache& c, mc_chunk_store* s, int cx0, int cz0, int cx1, int cz1) {
    c.store  = s;
    c.base_x = kNoChunk;
    c.base_z = kNoChunk;
    c.cx0    = cx0;
    c.cz0    = cz0;
    c.cx1    = cx1;
    c.cz1    = cz1;
    for (int si = 0; si < kSections; ++si) {
        c.sec[si] = nullptr;
    }
}

// 冷路径：分类（越界/未装载 -> *out_slot = 0 并返回错误码）或切区块重填段指针后读值。
ASTRIUM_BATCH_NOINLINE int get_cold_path(GetCache& c, int x, int y, int z, int yr,
                                         uint16_t* out_slot) {
    const int code = classify_coord(x, y, z, c.cx0, c.cz0, c.cx1, c.cz1);
    if (code != ASTRIUM_OK) {
        *out_slot = 0;
        return code;
    }
    const int cx = x >> kSectionShift;
    const int cz = z >> kSectionShift;
    c.base_x = cx << kSectionShift;
    c.base_z = cz << kSectionShift;
    fill_sections(c.store, cx, cz, c.sec);
    const std::uint16_t* const sp = c.sec[yr >> kSectionShift];
    *out_slot = (sp != nullptr) ? sp[local_index(yr, x, z)] : static_cast<uint16_t>(0);
    return ASTRIUM_OK;
}

// 一次性探测：批次开头是否就是"连续同段 16 格"（同一 y/z、x 从 16 对齐处连续）。
// 区域扫描（x 最快）恒成立；随机坐标几乎立刻失败（只多花一次 45 次比较 / 批）。
// 用它决定整批是否尝试 SIMD 快路径：随机批因此**完全不付**逐格触发/误预测成本。
inline bool starts_with_row_run(const std::int32_t* p, uint32_t count) {
    if (count < 16u) {
        return false;
    }
    const int x0 = p[0];
    const int y0 = p[1];
    const int z0 = p[2];
    if ((x0 & kSectionMask) != 0) {
        return false;
    }
    for (int j = 1; j < 16; ++j) {
        const std::int32_t* const q = p + static_cast<std::size_t>(j) * 3u;
        if (q[0] != x0 + j || q[1] != y0 || q[2] != z0) {
            return false;
        }
    }
    return true;
}

// ---------------------------------------------------------------- 批量读
// 主循环（count >= 16 的部分）与尾段（< 16 格）分开：
//   主循环：SIMD 快路径 + 标量热路径（y 域 + 区块缓存命中）；
//   尾段：逐格走 store 查询（< 16 格，成本可忽略，保证任意 count 正确）。
// kSimd 由运行期检测决定，编译期展开成两条路径（不支持 AVX2 的机器不执行
// 任何 AVX2 指令）。
template <bool kWriteStatus, bool kSimd>
int batch_get_main_loop(mc_chunk_store* s, const std::int32_t* xyz, uint16_t* out,
                        std::int8_t* status, uint32_t count, int cx0, int cz0, int cx1,
                        int cz1) {
    int first_err = ASTRIUM_OK;
    GetCache cache;
    cache_init(cache, s, cx0, cz0, cx1, cz1);

    const std::int32_t* p = xyz;
    uint32_t i = 0;
    while (i + 16u <= count) {
        const int x = p[0];
        const int y = p[1];
        const int z = p[2];
        const int yr = y - kMinY;

        // ---- SIMD 快路径：连续同段 16 格（同一 y/z，x 从 16 对齐处连续）----
        if constexpr (kSimd) {
            if ((x & kSectionMask) == 0) {
                bool run = true;
                for (int j = 1; j < 16; ++j) {
                    const std::int32_t* const q = p + static_cast<std::size_t>(j) * 3u;
                    if (q[0] != x + j || q[1] != y || q[2] != z) {
                        run = false;
                        break;
                    }
                }
                if (run) {
                    const int code = classify_coord(x, y, z, cx0, cz0, cx1, cz1);
                    if (code != ASTRIUM_OK) {
                        zero_out(out + i, 16u);
                        if constexpr (kWriteStatus) {
                            fill_status(status + i, code, 16u);
                        }
                        if (first_err == ASTRIUM_OK) {
                            first_err = code;
                        }
                    } else {
                        if (static_cast<unsigned>(x - cache.base_x) >= 16u ||
                            static_cast<unsigned>(z - cache.base_z) >= 16u) {
                            const int cx = x >> kSectionShift;
                            const int cz = z >> kSectionShift;
                            cache.base_x = cx << kSectionShift;
                            cache.base_z = cz << kSectionShift;
                            fill_sections(s, cx, cz, cache.sec);
                        }
                        const std::uint16_t* const sp = cache.sec[yr >> kSectionShift];
                        if (sp == nullptr) {
                            zero_out(out + i, 16u); // 段未分配 = 全 air
                        } else {
                            const std::size_t base =
                                static_cast<std::size_t>((yr & kSectionMask) << 8) |
                                static_cast<std::size_t>((z & kSectionMask) << 4);
                            _mm256_storeu_si256(
                                reinterpret_cast<__m256i*>(out + i),
                                _mm256_loadu_si256(
                                    reinterpret_cast<const __m256i*>(sp + base)));
                        }
                        if constexpr (kWriteStatus) {
                            std::memset(status + i, 0, 16);
                        }
                    }
                    p += 48;
                    i += 16u;
                    continue;
                }
            }
        }

        // ---- 标量热路径：y 域 + 区块缓存命中（命中 => 在装载矩形内）----
        const int dx = x - cache.base_x;
        const int dz = z - cache.base_z;
        if (static_cast<unsigned>(yr) < static_cast<unsigned>(kYSpan) &&
            static_cast<unsigned>(dx) < 16u && static_cast<unsigned>(dz) < 16u) {
            const std::uint16_t* const sp = cache.sec[yr >> kSectionShift];
            out[i] = (sp != nullptr)
                         ? sp[static_cast<std::size_t>(((yr & kSectionMask) << 8) |
                                                       (static_cast<unsigned>(dz) << 4) |
                                                       static_cast<unsigned>(dx))]
                         : static_cast<uint16_t>(0);
            if constexpr (kWriteStatus) {
                status[i] = 0;
            }
            p += 3;
            ++i;
            continue;
        }

        // ---- 冷路径（不内联）：错误 或 跨区块 ----
        const int code = get_cold_path(cache, x, y, z, yr, out + i);
        if constexpr (kWriteStatus) {
            status[i] = static_cast<std::int8_t>(code);
        }
        if (code != ASTRIUM_OK && first_err == ASTRIUM_OK) {
            first_err = code;
        }
        p += 3;
        ++i;
    }

    // ---- 尾段（< 16 格）：逐格 store 查询，保证任意 count 都正确 ----
    while (i < count) {
        const int x = p[0];
        const int y = p[1];
        const int z = p[2];
        const int yr = y - kMinY;
        const int code = classify_coord(x, y, z, cx0, cz0, cx1, cz1);
        if (code != ASTRIUM_OK) {
            out[i] = 0;
            if constexpr (kWriteStatus) {
                status[i] = static_cast<std::int8_t>(code);
            }
            if (first_err == ASTRIUM_OK) {
                first_err = code;
            }
        } else {
            const int si = yr >> kSectionShift;
            const std::uint16_t* const sp =
                mc_store_section_ptr(s, x >> kSectionShift, z >> kSectionShift, si);
            out[i] = (sp != nullptr) ? sp[local_index(yr, x, z)] : static_cast<uint16_t>(0);
            if constexpr (kWriteStatus) {
                status[i] = 0;
            }
        }
        p += 3;
        ++i;
    }
    return first_err;
}

template <bool kWriteStatus>
int batch_get_impl(mc_chunk_store* s, const std::int32_t* xyz, uint16_t* out,
                   std::int8_t* status, uint32_t count) {
    if (count == 0) {
        return ASTRIUM_OK; // 空批：没有元素可错
    }
    if (xyz == nullptr || out == nullptr) {
        return ASTRIUM_ERR_INVALID;
    }
    if (count > kMaxBatchCount) {
        return ASTRIUM_ERR_LIMIT;
    }
    if (s == nullptr) {
        zero_out(out, count);
        if constexpr (kWriteStatus) {
            fill_status(status, ASTRIUM_ERR_NOT_LOADED, count);
        }
        return ASTRIUM_ERR_NOT_LOADED;
    }
    int cx0 = 0;
    int cz0 = 0;
    int cx1 = 0;
    int cz1 = 0;
    if (mc_store_chunk_bounds(s, &cx0, &cz0, &cx1, &cz1) == 0) {
        zero_out(out, count);
        if constexpr (kWriteStatus) {
            fill_status(status, ASTRIUM_ERR_NOT_LOADED, count);
        }
        return ASTRIUM_ERR_NOT_LOADED;
    }
#if defined(ASTRIUM_BATCH_X86)
    // 整批一次探测：只有"连续同段行扫描"（x 最快、16 对齐）才启用 AVX2 变体；
    // 随机批走纯标量变体 —— 不执行任何 AVX2 指令，也不付逐格触发成本。
    if (simd_level_now() >= 2 && starts_with_row_run(xyz, count)) {
        return batch_get_main_loop<kWriteStatus, true>(s, xyz, out, status, count, cx0, cz0,
                                                       cx1, cz1);
    }
#endif
    return batch_get_main_loop<kWriteStatus, false>(s, xyz, out, status, count, cx0, cz0, cx1,
                                                    cz1);
}

// ---------------------------------------------------------------- 批量写（直写快路径）
// 段已分配 -> 段内原子写；段未分配 -> mc_store_apply_silent（CAS 分配 + 发布）。
// 热循环同样只保留"区块原点 + 段指针缓存"相关状态，冷路径不内联。

struct SetCache {
    mc_chunk_store*      store;
    const std::uint16_t* sec[kSections];
    int                  base_x;
    int                  base_z;
    bool                 allocated;
    int                  cx0;
    int                  cz0;
    int                  cx1;
    int                  cz1;
};

void set_cache_init(SetCache& c, mc_chunk_store* s, int cx0, int cz0, int cx1, int cz1) {
    c.store     = s;
    c.base_x    = kNoChunk;
    c.base_z    = kNoChunk;
    c.allocated = false;
    c.cx0       = cx0;
    c.cz0       = cz0;
    c.cx1       = cx1;
    c.cz1       = cz1;
    for (int si = 0; si < kSections; ++si) {
        c.sec[si] = nullptr;
    }
}

// 段内写一个 u16：与 store 契约同一内存模型（2B 对齐 = 硬件原子、后写者赢）。
inline void write_block(const std::uint16_t* sec_ptr, int yr, int x, int z, uint16_t v) {
    std::atomic_ref<std::uint16_t> slot(
        *(const_cast<std::uint16_t*>(sec_ptr) + local_index(yr, x, z)));
    slot.store(v, std::memory_order_relaxed);
}

// 冷路径：分类 / 切区块 / 未分配段（CAS 分配 + 发布）。返回 ASTRIUM_OK 或错误码。
ASTRIUM_BATCH_NOINLINE int set_cold_path(SetCache& c, int x, int y, int z, int yr,
                                         uint16_t v) {
    int code = classify_coord(x, y, z, c.cx0, c.cz0, c.cx1, c.cz1);
    if (code != ASTRIUM_OK) {
        return code;
    }
    const int cx = x >> kSectionShift;
    const int cz = z >> kSectionShift;
    if (static_cast<unsigned>(x - c.base_x) >= 16u ||
        static_cast<unsigned>(z - c.base_z) >= 16u) {
        c.base_x    = cx << kSectionShift;
        c.base_z    = cz << kSectionShift;
        c.allocated = mc_store_has_chunk(c.store, cx, cz) != 0;
        fill_sections(c.store, cx, cz, c.sec);
    }
    if (!c.allocated) {
        // store 的写路径不会凭空创建区块（block_set 同样返回 0）。
        return ASTRIUM_ERR_NOT_LOADED;
    }
    const int si = yr >> kSectionShift;
    const std::uint16_t* const sp = c.sec[si];
    if (sp != nullptr) {
        write_block(sp, yr, x, z, v);
        return ASTRIUM_OK;
    }
    if (v == 0) {
        return ASTRIUM_OK; // 全 air 段写 air：语义不变，无需分配
    }
    if (mc_store_apply_silent(c.store, x, y, z, static_cast<std::uint32_t>(v)) == 0) {
        return ASTRIUM_ERR_LIMIT; // 已排除越界/未装载：只能是分配失败
    }
    c.sec[si] = mc_store_section_ptr(c.store, cx, cz, si); // 刷新段缓存
    return ASTRIUM_OK;
}

template <bool kWriteStatus>
int batch_set_direct_impl(mc_chunk_store* s, const std::int32_t* xyz,
                          const uint16_t* states, std::int8_t* status, uint32_t count,
                          int cx0, int cz0, int cx1, int cz1) {
    int first_err = ASTRIUM_OK;
    SetCache cache;
    set_cache_init(cache, s, cx0, cz0, cx1, cz1);

    const std::int32_t* p = xyz;
    for (uint32_t i = 0; i < count; ++i) {
        const int x = p[0];
        const int y = p[1];
        const int z = p[2];
        const uint16_t v = states[i];
        const int yr = y - kMinY;
        p += 3;

        const int dx = x - cache.base_x;
        const int dz = z - cache.base_z;
        int code = ASTRIUM_OK;
        if (static_cast<unsigned>(yr) < static_cast<unsigned>(kYSpan) &&
            static_cast<unsigned>(dx) < 16u && static_cast<unsigned>(dz) < 16u &&
            cache.allocated) {
            const std::uint16_t* const sp = cache.sec[yr >> kSectionShift];
            if (sp != nullptr) {
                write_block(sp, yr, x, z, v);
            } else if (v != 0) {
                code = set_cold_path(cache, x, y, z, yr, v); // 未分配段：CAS 分配路径
            }
            // v == 0 且段未分配：全 air 段写 air，语义不变，无需分配。
        } else {
            code = set_cold_path(cache, x, y, z, yr, v);
        }
        if constexpr (kWriteStatus) {
            status[i] = static_cast<std::int8_t>(code);
        }
        if (code != ASTRIUM_OK && first_err == ASTRIUM_OK) {
            first_err = code;
        }
    }
    return first_err;
}

// ---------------------------------------------------------------- 批量写（commit 模式）
// 与 block_set 完全同一条路径：mc_store_set 入覆盖层 + 单次 mc_store_commit
// （覆盖层满时先提交再重试一次），会产生 EV_BLOCK2 事件、刷新 v2 指针槽。
template <bool kWriteStatus>
int batch_set_commit_impl(mc_chunk_store* s, const std::int32_t* xyz,
                          const uint16_t* states, std::int8_t* status, uint32_t count,
                          int cx0, int cz0, int cx1, int cz1) {
    int first_err = ASTRIUM_OK;
    bool pending = false;
    const std::int32_t* p = xyz;
    for (uint32_t i = 0; i < count; ++i) {
        const int x = p[0];
        const int y = p[1];
        const int z = p[2];
        const uint16_t v = states[i];
        p += 3;

        int code = classify_coord(x, y, z, cx0, cz0, cx1, cz1);
        if (code == ASTRIUM_OK &&
            mc_store_has_chunk(s, x >> kSectionShift, z >> kSectionShift) == 0) {
            code = ASTRIUM_ERR_NOT_LOADED;
        }
        if (code == ASTRIUM_OK) {
            if (mc_store_set(s, x, y, z, static_cast<std::uint32_t>(v)) == 0) {
                // 覆盖层满（背压）：先落地已入队记录，再重试一次。
                (void) mc_store_commit(s);
                pending = false;
                if (mc_store_set(s, x, y, z, static_cast<std::uint32_t>(v)) == 0) {
                    code = ASTRIUM_ERR_LIMIT;
                } else {
                    pending = true;
                }
            } else {
                pending = true;
            }
        }
        if (code != ASTRIUM_OK) {
            if (first_err == ASTRIUM_OK) {
                first_err = code;
            }
            if constexpr (kWriteStatus) {
                status[i] = static_cast<std::int8_t>(code);
            }
        } else if constexpr (kWriteStatus) {
            status[i] = 0;
        }
    }
    if (pending) {
        (void) mc_store_commit(s);
    }
    return first_err;
}

} // namespace

// ============================================================================
//  内部接口（host.cpp / bench.cpp 使用）
// ============================================================================
extern "C" {

int astrium_batch_simd_level(void) {
    return simd_level_now();
}

int astrium_batch_simd_detected(void) {
    if (g_simd_detected < 0) {
        g_simd_detected = detect_avx2_cpu() ? 1 : 0;
    }
    return g_simd_detected;
}

void astrium_batch_set_simd_override(int level) {
    g_simd_override = (level == 0) ? 0 : ((level >= 2) ? 2 : -1);
}

const char* astrium_batch_simd_name(int level) {
    if (level >= 2) {
        return "avx2";
    }
    if (level == 0) {
        return "scalar";
    }
    return "unknown";
}

int astrium_batch_set_mode(void) {
    return set_mode_now();
}


void astrium_batch_set_mode_override(int mode) {
    g_set_mode = (mode == 1) ? 1 : 0;
}

int astrium_batch_get(mc_chunk_store* s, const int32_t* xyz, uint16_t* out, uint32_t count) {
    return batch_get_impl<false>(s, xyz, out, nullptr, count);
}

int astrium_batch_get_ex(mc_chunk_store* s, const int32_t* xyz, uint16_t* out, int8_t* status,
                         uint32_t count) {
    if (status == nullptr) {
        return ASTRIUM_ERR_INVALID;
    }
    return batch_get_impl<true>(s, xyz, out, status, count);
}

int astrium_batch_set(mc_chunk_store* s, const int32_t* xyz, const uint16_t* states,
                      uint32_t count) {
    return astrium_batch_set_ex(s, xyz, states, nullptr, count);
}

int astrium_batch_set_ex(mc_chunk_store* s, const int32_t* xyz, const uint16_t* states,
                         int8_t* status, uint32_t count) {
    if (count == 0) {
        return ASTRIUM_OK;
    }
    if (xyz == nullptr || states == nullptr) {
        return ASTRIUM_ERR_INVALID;
    }
    if (count > kMaxBatchCount) {
        return ASTRIUM_ERR_LIMIT;
    }
    const bool want_status = (status != nullptr);
    if (s == nullptr) {
        if (want_status) {
            fill_status(status, ASTRIUM_ERR_NOT_LOADED, count);
        }
        return ASTRIUM_ERR_NOT_LOADED;
    }
    int cx0 = 0;
    int cz0 = 0;
    int cx1 = 0;
    int cz1 = 0;
    if (mc_store_chunk_bounds(s, &cx0, &cz0, &cx1, &cz1) == 0) {
        if (want_status) {
            fill_status(status, ASTRIUM_ERR_NOT_LOADED, count);
        }
        return ASTRIUM_ERR_NOT_LOADED;
    }
    if (set_mode_now() == 1) {
        return want_status
                   ? batch_set_commit_impl<true>(s, xyz, states, status, count, cx0, cz0, cx1,
                                                 cz1)
                   : batch_set_commit_impl<false>(s, xyz, states, nullptr, count, cx0, cz0,
                                                  cx1, cz1);
    }
    return want_status
               ? batch_set_direct_impl<true>(s, xyz, states, status, count, cx0, cz0, cx1, cz1)
               : batch_set_direct_impl<false>(s, xyz, states, nullptr, count, cx0, cz0, cx1,
                                              cz1);
}

} // extern "C"
