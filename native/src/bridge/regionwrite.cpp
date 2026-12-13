// ============================================================================
//  Anvil 写回 v1（P11-2）实现
//  契约：docs/contracts/anvil-write-v1.md
//
//  流程（每个已装载区块）：
//    源 region 文件 → 定位 chunk（偏移表）→ 取 payload（4B BE 长度 + 1B 压缩类型
//    + 压缩数据）→ miniz 解压 → mc_nbt_parse 成通用 NBT 树
//    → 遍历 sections（List<Compound>），对每个 Y ∈ [-4,19] 的 section：
//        store 段（mc_store_section_ptr，nullptr = 全 air）→ 重算 palette（去重）
//        + packed LongArray（bits = max(4, ceil(log2(n)))，MC 1.16+ 元素不跨 long）
//        → 替换 block_states 的 palette / data（palette 仅 1 项时省略 data）
//    P13-2：全 air 段（段指针 nullptr，或段内 4096 格全 0）短路——palette 直接写
//        单项 minecraft:air、不写 data，跳过去重与位打包。
//    → 其余所有 tag 原样保留 → mc_nbt_serialize → zlib(miniz) 压缩
//    → 重排 region 头（8 KiB 偏移表 + 4 KiB 时间戳）写回；未装载区块按原样拷贝。
//
//  输出 region 头与 anvil.cpp 的读取约定完全一致：
//    u32 offsets[1024]（高 3 字节 = sector 偏移，低 1 字节 = sector 数）
//    u32 timestamps[1024]；chunk 索引 (cx&31) + (cz&31)*32；数据区 4096 对齐。
//
//  安全：dst 路径包含 "world-20261209"（冻结 fixture）一律拒绝。
// ============================================================================
#include "regionwrite.h"
#include "store.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "miniz.h"
#include "threadpool.h"

#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "nbt.h"

namespace {

// ---------------------------------------------------------------- region 常量
constexpr std::size_t kSectorSize     = 4096;
constexpr std::size_t kLocationBytes  = 1024 * 4; // 8 KiB 偏移表
constexpr std::size_t kTimestampBytes = 1024 * 4; // 4 KiB 时间戳
constexpr std::size_t kHeaderBytes    = kLocationBytes + kTimestampBytes;
constexpr std::size_t kChunkSlots     = 1024;

constexpr int         kSections        = 24;   // y -64..319 -> 24 段
constexpr std::size_t kBlocksPerSec    = 16 * 16 * 16;
constexpr int         kMinSectionY     = -4;   // store 段 0 == 存档 sectionY -4
constexpr int         kChunkShift      = 4;    // 16 = 1<<4
constexpr int         kRegionShift     = 5;    // 32 = 1<<5
constexpr std::uint8_t kCompZlib       = 2;    // 与 fixture / reader 一致（zlib）
constexpr std::uint32_t kMaxProps      = 16;   // 与 regstate.cpp 的 kReverseMaxProps 一致

// ---------------------------------------------------------------- P3-02 分段计时
//  env MCCHAJIAN_REGION_PROFILE=1 时累计各阶段耗时，写回结束时打印一行
//  [regionwrite:profile]（stderr）。默认未设 env：每次调用做一次静态 bool 判读，
//  不进入计时分支，零额外成本；输出行与既有 [regionwrite] 行完全不变。
bool profile_enabled() {
    static const bool on = []() {
        const char* v = std::getenv("MCCHAJIAN_REGION_PROFILE");
        return v != nullptr && v[0] == '1';
    }();
    return on;
}

using profile_clock = std::chrono::steady_clock;
using profile_tp    = profile_clock::time_point;

profile_tp profile_now() {
    return profile_clock::now();
}

std::uint64_t profile_ns_since(profile_tp start) {
    return static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(profile_clock::now() - start)
            .count());
}

struct region_profile {
    std::atomic<std::uint64_t> inflate_ns{0};   // 源区块解压
    std::atomic<std::uint64_t> parse_ns{0};     // 源区块 NBT 解析
    std::atomic<std::uint64_t> replace_ns{0};   // 段循环（palette 重建 + 位打包）
    std::atomic<std::uint64_t> entry_ns{0};     // 其中：palette 项构造（NBT 分配）
    std::atomic<std::uint64_t> serialize_ns{0}; // NBT 序列化
    std::atomic<std::uint64_t> compress_ns{0};  // zlib 压缩
    std::atomic<std::uint64_t> assemble_ns{0};  // region 装配 + 写盘
    std::atomic<std::uint64_t> palette_entries{0}; // 重建的 palette 项总数（诊断）
    std::atomic<std::uint64_t> compressed_bytes{0}; // 压缩后字节数（诊断）
    std::atomic<std::uint64_t> nbt_bytes{0};        // 序列化 NBT 字节数（诊断）
    std::atomic<std::uint64_t> zlevel{0};           // 最近一次使用的 zlib 级别（诊断）
};

region_profile g_region_profile;

void profile_add(std::atomic<std::uint64_t>& slot, std::uint64_t ns) {
    if (profile_enabled()) {
        slot.fetch_add(ns, std::memory_order_relaxed);
    }
}

void profile_add_count(std::atomic<std::uint64_t>& slot, std::uint64_t n) {
    if (profile_enabled()) {
        slot.fetch_add(n, std::memory_order_relaxed);
    }
}

void profile_report() {
    if (!profile_enabled()) {
        return;
    }
    std::fprintf(stderr,
                 "[regionwrite:profile] inflate_ms=%.3f parse_ms=%.3f replace_ms=%.3f "
                 "entry_ms=%.3f serialize_ms=%.3f compress_ms=%.3f assemble_ms=%.3f "
                 "palette_entries=%llu nbt_bytes=%llu compressed_bytes=%llu zlevel=%u\n",
                 static_cast<double>(g_region_profile.inflate_ns.load()) / 1e6,
                 static_cast<double>(g_region_profile.parse_ns.load()) / 1e6,
                 static_cast<double>(g_region_profile.replace_ns.load()) / 1e6,
                 static_cast<double>(g_region_profile.entry_ns.load()) / 1e6,
                 static_cast<double>(g_region_profile.serialize_ns.load()) / 1e6,
                 static_cast<double>(g_region_profile.compress_ns.load()) / 1e6,
                 static_cast<double>(g_region_profile.assemble_ns.load()) / 1e6,
                 static_cast<unsigned long long>(g_region_profile.palette_entries.load()),
                 static_cast<unsigned long long>(g_region_profile.nbt_bytes.load()),
                 static_cast<unsigned long long>(g_region_profile.compressed_bytes.load()),
                 static_cast<unsigned>(g_region_profile.zlevel.load()));
    std::fflush(stderr);
}

// 作用域退出时打印（成功/失败路径都覆盖）。
struct profile_reporter {
    ~profile_reporter() { profile_report(); }
};

void set_error(mc_region_write_stats* out, const char* msg) {
    if (out == nullptr) {
        return;
    }
    std::snprintf(out->error, sizeof(out->error), "%s", msg);
}

std::uint32_t read_be32(const std::uint8_t* p) {
    return (static_cast<std::uint32_t>(p[0]) << 24) |
           (static_cast<std::uint32_t>(p[1]) << 16) |
           (static_cast<std::uint32_t>(p[2]) << 8) |
           static_cast<std::uint32_t>(p[3]);
}

void write_be32(std::uint8_t* p, std::uint32_t v) {
    p[0] = static_cast<std::uint8_t>(v >> 24);
    p[1] = static_cast<std::uint8_t>(v >> 16);
    p[2] = static_cast<std::uint8_t>(v >> 8);
    p[3] = static_cast<std::uint8_t>(v);
}

std::string join_path(const std::string& dir, const std::string& name) {
    if (dir.empty()) {
        return name;
    }
    const char last = dir.back();
    if (last == '/' || last == '\\') {
        return dir + name;
    }
    return dir + "/" + name;
}

std::string region_file_name(int rx, int rz) {
    char name[64];
    std::snprintf(name, sizeof(name), "r.%d.%d.mca", rx, rz);
    return std::string(name);
}

// 读整个文件；不存在 -> exists=false 且返回 true（非错误）；读失败 -> false。
bool read_whole_file(const std::string& path, std::vector<std::uint8_t>& out,
                     bool& exists) {
    out.clear();
    exists = false;
    std::FILE* fp = std::fopen(path.c_str(), "rb");
    if (fp == nullptr) {
        return true; // 文件不存在：对写回不是错误（该 region 全新建）
    }
    exists = true;
    if (std::fseek(fp, 0, SEEK_END) != 0) {
        std::fclose(fp);
        return false;
    }
    const long sz = std::ftell(fp);
    if (sz < 0) {
        std::fclose(fp);
        return false;
    }
    std::rewind(fp);
    out.resize(static_cast<std::size_t>(sz));
    if (sz > 0) {
        const std::size_t got = std::fread(out.data(), 1, out.size(), fp);
        if (got != out.size()) {
            std::fclose(fp);
            return false;
        }
    }
    std::fclose(fp);
    return true;
}

bool write_whole_file(const std::string& path, const std::vector<std::uint8_t>& data) {
    std::FILE* fp = std::fopen(path.c_str(), "wb");
    if (fp == nullptr) {
        return false;
    }
    if (!data.empty()) {
        const std::size_t wrote = std::fwrite(data.data(), 1, data.size(), fp);
        if (wrote != data.size()) {
            std::fclose(fp);
            return false;
        }
    }
    return std::fclose(fp) == 0;
}

// ---------------------------------------------------------------- 解压/压缩
// 与 anvil.cpp 的 reader 保持同一套语义：comp 1=gzip 2=zlib 3=不压缩。
bool inflate_bytes(const std::uint8_t* src, std::size_t src_len, int tinfl_flags,
                   std::vector<std::uint8_t>& out) {
    std::size_t out_len = 0;
    void* heap = tinfl_decompress_mem_to_heap(src, src_len, &out_len, tinfl_flags);
    if (heap == nullptr) {
        return false;
    }
    const auto* begin = static_cast<const std::uint8_t*>(heap);
    out.assign(begin, begin + out_len);
    mz_free(heap);
    return true;
}

bool decompress_chunk(const std::uint8_t* src, std::size_t src_len,
                      std::uint8_t comp, std::vector<std::uint8_t>& out) {
    switch (comp) {
    case 3:
        out.assign(src, src + src_len);
        return true;
    case 2:
        return inflate_bytes(src, src_len, TINFL_FLAG_PARSE_ZLIB_HEADER, out);
    case 1: {
        // 手工跳过 gzip 头再以 raw deflate 解压（尾部 8B CRC32+ISIZE 不计入）。
        if (src_len < 18 || src[0] != 0x1F || src[1] != 0x8B) {
            return false;
        }
        const std::uint8_t flg = src[3];
        std::size_t p = 10;
        if ((flg & 0x04U) != 0U) { // FEXTRA
            if (p + 2 > src_len) {
                return false;
            }
            const std::size_t xlen = static_cast<std::size_t>(src[p]) |
                                     (static_cast<std::size_t>(src[p + 1]) << 8);
            p += 2 + xlen;
        }
        if ((flg & 0x08U) != 0U) { // FNAME
            while (p < src_len && src[p] != 0) {
                ++p;
            }
            ++p;
        }
        if ((flg & 0x10U) != 0U) { // FCOMMENT
            while (p < src_len && src[p] != 0) {
                ++p;
            }
            ++p;
        }
        if ((flg & 0x02U) != 0U) { // FHCRC
            p += 2;
        }
        if (p + 8 > src_len) {
            return false;
        }
        return inflate_bytes(src + p, src_len - p - 8, 0, out);
    }
    default:
        return false;
    }
}

// zlib 压缩（输出格式与 fixture 的 comp=2 一致，reader 可直接解）。
//
// P3-02：级别可调 —— 高熵区块的序列化 NBT 巨大（实测密实世界 2 MB/区块），
// 级别 6 的压缩耗时占总写回 ~80%（单区块 37ms 里 31ms）；而这类随机性高的数据
// 在级别 3 与 6 之间体积只差 ~5%，耗时却低 3×。故默认自适应：
//   nbt_size <= kSmallNbtBytes(256 KiB) → 级别 6（稀疏/小块，体积优先，
//                                        输出与旧实现逐字节相同）
//   nbt_size >  kSmallNbtBytes            → 级别 3（高熵大块，吞吐优先，+5% 体积）
// 需要调参/回归时用 MCCHAJIAN_REGION_ZLEVEL=0..9 强制覆盖（实测：
//   级别 6 = 42–49 ms/区块 / 4.08 MB；级别 3 = 17.5 ms/区块 / 4.30 MB；
//   级别 1 = 12.3 ms/区块 / 5.71 MB —— 级别 1 体积 +40%，故不作默认）。
constexpr std::size_t kSmallNbtBytes = 256u * 1024u;

std::uint32_t zlib_level_for(std::size_t nbt_size) {
    static const int forced = []() -> int {
        const char* v = std::getenv("MCCHAJIAN_REGION_ZLEVEL");
        if (v == nullptr || v[0] == '\0') {
            return -1;
        }
        const int lv = std::atoi(v);
        return (lv >= 0 && lv <= 9) ? lv : -1;
    }();
    if (forced >= 0) {
        return static_cast<std::uint32_t>(forced);
    }
    return nbt_size <= kSmallNbtBytes ? 6U : 3U;
}

bool compress_zlib(const std::vector<std::uint8_t>& in,
                   std::vector<std::uint8_t>& out, std::uint32_t level) {
    const mz_ulong bound = mz_compressBound(static_cast<mz_ulong>(in.size()));
    if (bound == 0) {
        return false;
    }
    out.resize(static_cast<std::size_t>(bound));
    mz_ulong out_len = bound;
    const int rc = mz_compress2(out.data(), &out_len, in.data(),
                                static_cast<mz_ulong>(in.size()),
                                static_cast<int>(level));
    if (rc != 0) { // 0 == MZ_OK
        return false;
    }
    out.resize(static_cast<std::size_t>(out_len));
    return true;
}

// ---------------------------------------------------------------- 定宽位打包
std::uint32_t ceil_log2_bits(std::size_t palette_count) {
    std::uint32_t bits = 4;
    std::uint64_t cap = std::uint64_t{1} << bits;
    while (cap < static_cast<std::uint64_t>(palette_count)) {
        ++bits;
        cap <<= 1;
    }
    return bits;
}

// ---------------------------------------------------------------- P3-02：按字节拼装
//  旧实现为每个 palette 项构造一棵 NBT 子树的节点（Compound + Name 字符串 +
//  Properties Compound + N 个字符串），高熵世界实测 **1.17 µs/项**（384 段共
//  279,552 项 = 327 ms/16 区块）。NBT wire 格式是确定的，故这里直接把
//  block_states 的 **Compound 载荷字节**拼出来，再用 mc_nbt_new_raw_compound 挂进
//  树（serialize 原样输出）。线缆字节与"建树"路径逐字节相同 —— 验证方式：
//  强制 MCCHAJIAN_REGION_ZLEVEL=6 后与改造前二进制写出的 .mca cmp 全等。
//
//  字节布局（与 nbt.cpp 的 write_payload 一一对应）：
//    entry Compound 载荷 = 0x08 "Name"(u16+bytes) [0x0A "Properties"(0x08 k v ...) 0x00] 0x00
//    palette List        = 0x09 "palette" 0x0A i32(count) Σ entry 载荷
//    data  LongArray     = 0x0C "data" i32(word_count) Σ i64 BE
//    block_states 载荷   = palette 载荷 [data 载荷] 0x00
void put_u8(std::vector<std::uint8_t>& b, std::uint8_t v) {
    b.push_back(v);
}

void put_u16(std::vector<std::uint8_t>& b, std::uint16_t v) {
    b.push_back(static_cast<std::uint8_t>(v >> 8));
    b.push_back(static_cast<std::uint8_t>(v & 0xFFU));
}

void put_u32(std::vector<std::uint8_t>& b, std::uint32_t v) {
    put_u16(b, static_cast<std::uint16_t>(v >> 16));
    put_u16(b, static_cast<std::uint16_t>(v & 0xFFFFU));
}

void put_u64(std::vector<std::uint8_t>& b, std::uint64_t v) {
    put_u32(b, static_cast<std::uint32_t>(v >> 32));
    put_u32(b, static_cast<std::uint32_t>(v & 0xFFFFFFFFU));
}

void put_bytes(std::vector<std::uint8_t>& b, const void* src, std::size_t n) {
    if (n == 0) {
        return;
    }
    const std::size_t at = b.size();
    b.resize(at + n);
    std::memcpy(b.data() + at, src, n);
}

// NBT String：u16 长度 + 原始字节。长度 > 65535 在 wire format 上非法，
// 这里截断（调用方全是注册表提供的小字符串，实际不可达）。
void put_nbt_string(std::vector<std::uint8_t>& b, const char* s) {
    const std::size_t n_raw = (s == nullptr) ? 0U : std::strlen(s);
    const std::size_t n = (n_raw > 0xFFFFU) ? 0xFFFFU : n_raw;
    put_u16(b, static_cast<std::uint16_t>(n));
    put_bytes(b, s, n);
}

// 构造单个 palette 项的 Compound 载荷（与旧 state_to_palette_entry 的建树结果
// 逐字节相同：Name 字符串 + 可选 Properties 子 compound；末尾 0x00 结束）。
bool build_palette_entry_bytes(std::uint32_t state, std::vector<std::uint8_t>& out) {
    out.clear();
    if (state >= mc_reg_state_count()) {
        // R13：**拒绝**静默落成 air —— 那会把未知方块不可逆地写成空气。
        return false;
    }
    const std::uint32_t block_index = mc_reg_block_of_state_exact(state);
    const char* raw_name = mc_reg_block_name(block_index);
    if (raw_name == nullptr || raw_name[0] == '\0') {
        raw_name = "air";
    }

    // Name = "minecraft:" + raw_name（直接按字节拼，避免 std::string 分配）。
    put_u8(out, static_cast<std::uint8_t>(MC_NBT_STRING));
    put_nbt_string(out, "Name");
    const std::size_t raw_len = std::strlen(raw_name);
    const std::size_t full_raw = raw_len + 10U; // strlen("minecraft:")
    const std::size_t full_len = (full_raw > 0xFFFFU) ? 0xFFFFU : full_raw;
    put_u16(out, static_cast<std::uint16_t>(full_len));
    put_bytes(out, "minecraft:", 10U);
    put_bytes(out, raw_name, full_len - 10U);

    const char* keys[kMaxProps] = {nullptr};
    const char* vals[kMaxProps] = {nullptr};
    const std::uint32_t n_props =
        mc_reg_state_props(state, keys, vals, kMaxProps);
    if (n_props > 0) {
        put_u8(out, static_cast<std::uint8_t>(MC_NBT_COMPOUND));
        put_nbt_string(out, "Properties");
        for (std::uint32_t i = 0; i < n_props; ++i) {
            if (keys[i] == nullptr || vals[i] == nullptr) {
                continue;
            }
            put_u8(out, static_cast<std::uint8_t>(MC_NBT_STRING));
            put_nbt_string(out, keys[i]);
            put_nbt_string(out, vals[i]);
        }
        put_u8(out, static_cast<std::uint8_t>(MC_NBT_END));
    }
    put_u8(out, static_cast<std::uint8_t>(MC_NBT_END)); // entry compound 结束
    return true;
}

// palette 项字节的**进程级不可变缓存**：同一 state 只构造一次。
//  唯一 state 空间 ≤ mc_reg_state_count()（当前 29,671），直索引 + 原子发布：
//  读侧无锁，写侧 CAS（并发构造同一项时输者丢弃自己的副本）。高熵写回
//  279,552 项里 90% 以上命中缓存（唯一 state 约 2.97 万）。
//  内存 ≈ 4 MB 一次性投入，不随写回次数增长；进程退出由 static 析构释放。
class palette_entry_cache {
public:
    ~palette_entry_cache() {
        auto* slots = slots_.load(std::memory_order_acquire);
        if (slots == nullptr) {
            return;
        }
        const std::uint32_t n = size_.load(std::memory_order_acquire);
        for (std::uint32_t i = 0; i < n; ++i) {
            delete slots[i].load(std::memory_order_acquire);
        }
        delete[] slots;
    }

    const std::vector<std::uint8_t>* get(std::uint32_t state) {
        const std::uint32_t count = mc_reg_state_count();
        if (state >= count) {
            return nullptr;
        }
        auto* slots = slots_.load(std::memory_order_acquire);
        if (slots == nullptr || size_.load(std::memory_order_acquire) != count) {
            slots = ensure(count);
            if (slots == nullptr) {
                return nullptr;
            }
        }
        std::atomic<const std::vector<std::uint8_t>*>& slot = slots[state];
        const std::vector<std::uint8_t>* hit = slot.load(std::memory_order_acquire);
        if (hit != nullptr) {
            return hit;
        }
        std::unique_ptr<std::vector<std::uint8_t>> fresh(
            new (std::nothrow) std::vector<std::uint8_t>());
        if (fresh == nullptr) {
            return nullptr;
        }
        if (!build_palette_entry_bytes(state, *fresh)) {
            return nullptr;
        }
        const std::vector<std::uint8_t>* expected = nullptr;
        if (slot.compare_exchange_strong(expected, fresh.get(),
                                         std::memory_order_acq_rel,
                                         std::memory_order_acquire)) {
            return fresh.release(); // 缓存持有
        }
        return expected; // 别的线程已发布等价副本
    }

private:
    std::atomic<const std::vector<std::uint8_t>*>* ensure(std::uint32_t count) {
        std::lock_guard<std::mutex> lock(mu_);
        const std::uint32_t have = size_.load(std::memory_order_acquire);
        auto* current = slots_.load(std::memory_order_acquire);
        if (current != nullptr && have == count) {
            return current;
        }
        // 重建（首次，或 registry state 空间变化）。后者在 registry 初始化后不可达。
        auto* fresh =
            new (std::nothrow) std::atomic<const std::vector<std::uint8_t>*>[count];
        if (fresh == nullptr) {
            return nullptr;
        }
        for (std::uint32_t i = 0; i < count; ++i) {
            fresh[i].store(nullptr, std::memory_order_relaxed);
        }
        size_.store(count, std::memory_order_release);
        slots_.store(fresh, std::memory_order_release);
        if (current != nullptr) {
            for (std::uint32_t i = 0; i < have; ++i) {
                delete current[i].load(std::memory_order_acquire);
            }
            delete[] current;
        }
        return fresh;
    }

    std::atomic<std::atomic<const std::vector<std::uint8_t>*>*> slots_{nullptr};
    std::atomic<std::uint32_t> size_{0};
    std::mutex mu_;
};

palette_entry_cache g_palette_entry_cache;

// 段内去重用的线程局部直索引表：state -> (代数, palette 下标)。
//  旧实现每段新建 unordered_map（4096 次 hash + 每段分配），实测段循环里
//  约 26 ms（384 段）；改成"直索引 + 代数戳"后零分配、每格 O(1)。
struct dedupe_scratch {
    std::vector<std::uint64_t> stamps;  // 高 32 位 = 代数；低 32 位 = palette 下标
    std::vector<std::uint32_t> palette;
    std::uint32_t gen = 0;

    // 准备本段：扩表 + 代数 +1；返回戳基址（失败 nullptr）。
    std::uint64_t* begin(std::uint32_t state_count) {
        if (stamps.size() < state_count) {
            try {
                stamps.assign(state_count, 0ULL);
            } catch (...) {
                return nullptr;
            }
        }
        ++gen;
        if (gen == 0) { // 回绕（4 亿段之后，实际不可达）：清空代数戳
            std::fill(stamps.begin(), stamps.end(), 0ULL);
            gen = 1;
        }
        palette.clear();
        return stamps.data();
    }
};

dedupe_scratch& palette_scratch() {
    static thread_local dedupe_scratch s;
    return s;
}

// 用 store 的 4096 个 state 重算 palette + packed data，替换 section 的
// block_states 字节。st 为 nullptr 表示整段全 air。成功返回 true（*replaced=true）。
bool replace_block_states(mc_nbt_tag* section, const std::uint16_t* st,
                          bool* replaced) {
    *replaced = false;
    mc_nbt_tag* block_states = mc_nbt_find(section, "block_states");
    if (block_states == nullptr) {
        if (st == nullptr) {
            return true; // 无 block_states 且 store 全 air：无需创建（语义相同）
        }
    } else if (mc_nbt_type(block_states) != MC_NBT_COMPOUND) {
        return true; // 结构异常：保持原样，不算替换
    }

    // 全 air 段短路：单 palette 项（air）+ 无 data，与旧实现结果逐字节相同。
    //   - st == nullptr：store 未分配该段 = 整段全 air（O(1) 判定）
    //   - st != nullptr：先扫一遍 4096 格；全 0 也短路（分配过但写回前被清空）
    bool all_air = true;
    if (st != nullptr) {
        for (std::size_t i = 0; i < kBlocksPerSec; ++i) {
            if (st[i] != 0U) {
                all_air = false;
                break;
            }
        }
    }

    const profile_tp t_entry = profile_now();
    const std::uint32_t state_count = mc_reg_state_count();
    dedupe_scratch& dedupe = palette_scratch();
    std::vector<std::uint32_t>& palette_states = dedupe.palette;
    palette_states.clear();
    std::uint64_t* stamps = nullptr;
    std::uint32_t gen = 0;
    if (all_air) {
        palette_states.push_back(0U);
    } else {
        stamps = dedupe.begin(state_count);
        if (stamps == nullptr) {
            return false;
        }
        gen = dedupe.gen;
        // 第一遍：段内去重（stateId -> palette 下标，首次出现顺序）。
        for (std::size_t i = 0; i < kBlocksPerSec; ++i) {
            std::uint32_t state = st[i];
            if (state >= state_count) {
                state = 0; // 不可表示的 state 按 air 落盘（与旧实现一致）
            }
            const std::uint64_t packed = stamps[state];
            if (static_cast<std::uint32_t>(packed >> 32) != gen) {
                stamps[state] = (static_cast<std::uint64_t>(gen) << 32) |
                                static_cast<std::uint64_t>(palette_states.size());
                palette_states.push_back(state);
            }
        }
    }

    // 源 block_states 内 data/palette 的原始相对顺序：旧实现用 mc_nbt_set 原地替换，
    // 保留源顺序才能做到"外科手术式写回、逐字节不变"（NBT 语义上顺序无关，但
    // 不必要的字节变动会让"与旧实现 cmp 全等"的回归证据失效）。
    // 全 air 与单 palette 项都省略 data，此时顺序自然无关。
    bool data_before_palette = false;
    if (block_states != nullptr) {
        const std::size_t n_children = mc_nbt_count(block_states);
        std::size_t palette_at = n_children;
        std::size_t data_at = n_children;
        for (std::size_t i = 0; i < n_children; ++i) {
            const char* child_name = mc_nbt_name(mc_nbt_at(block_states, i));
            if (child_name == nullptr) {
                continue;
            }
            if (std::strcmp(child_name, "palette") == 0) {
                palette_at = i;
            } else if (std::strcmp(child_name, "data") == 0) {
                data_at = i;
            }
        }
        data_before_palette =
            (palette_at < n_children && data_at < n_children &&
             data_at < palette_at);
    }

    // palette List 载荷（0x09 "palette" 0x0A i32(count) Σ entry 载荷）。
    std::vector<std::uint8_t> palette_bytes;
    palette_bytes.reserve(all_air ? 96U : static_cast<std::size_t>(kBlocksPerSec));
    put_u8(palette_bytes, static_cast<std::uint8_t>(MC_NBT_LIST));
    put_nbt_string(palette_bytes, "palette");
    put_u8(palette_bytes, static_cast<std::uint8_t>(MC_NBT_COMPOUND));
    put_u32(palette_bytes, static_cast<std::uint32_t>(palette_states.size()));
    for (std::size_t pi = 0; pi < palette_states.size(); ++pi) {
        const std::vector<std::uint8_t>* entry =
            g_palette_entry_cache.get(palette_states[pi]);
        if (entry == nullptr) {
            return false;
        }
        put_bytes(palette_bytes, entry->data(), entry->size());
    }

    // data LongArray 载荷（单 palette 项时 data 省略，reader 语义即全 0）。
    std::vector<std::uint8_t> data_bytes;
    if (palette_states.size() > 1) {
        const std::uint32_t bits = ceil_log2_bits(palette_states.size());
        const std::uint32_t per_long = 64U / bits; // MC 1.16+：元素不跨 long，尾部留白
        const std::size_t word_count =
            (kBlocksPerSec + per_long - 1U) / per_long;
        std::vector<std::int64_t> words(word_count, 0); // 最多 820 个
        std::size_t lane = 0;
        std::size_t w = 0;
        for (std::size_t i = 0; i < kBlocksPerSec; ++i) {
            std::uint32_t state = st[i];
            if (state >= state_count) {
                state = 0;
            }
            const std::uint32_t index =
                static_cast<std::uint32_t>(stamps[state] & 0xFFFFFFFFULL);
            const std::uint32_t shift = static_cast<std::uint32_t>(lane * bits);
            words[w] = words[w] |
                       static_cast<std::int64_t>(
                           static_cast<std::uint64_t>(index) << shift);
            if (++lane == static_cast<std::size_t>(per_long)) {
                lane = 0;
                ++w;
            }
        }
        data_bytes.reserve(5U + 10U + 4U + words.size() * 8U);
        put_u8(data_bytes, static_cast<std::uint8_t>(MC_NBT_LONG_ARRAY));
        put_nbt_string(data_bytes, "data");
        put_u32(data_bytes, static_cast<std::uint32_t>(words.size()));
        for (std::size_t i = 0; i < words.size(); ++i) {
            put_u64(data_bytes, static_cast<std::uint64_t>(words[i]));
        }
    }

    // 组装 block_states Compound 载荷（按源顺序；末尾 0x00 结束）。
    std::vector<std::uint8_t> payload;
    payload.reserve(palette_bytes.size() + data_bytes.size() + 1U);
    if (data_before_palette && !data_bytes.empty()) {
        put_bytes(payload, data_bytes.data(), data_bytes.size());
        put_bytes(payload, palette_bytes.data(), palette_bytes.size());
    } else {
        put_bytes(payload, palette_bytes.data(), palette_bytes.size());
        if (!data_bytes.empty()) {
            put_bytes(payload, data_bytes.data(), data_bytes.size());
        }
    }
    put_u8(payload, static_cast<std::uint8_t>(MC_NBT_END)); // block_states Compound 结束

    profile_add(g_region_profile.entry_ns, profile_ns_since(t_entry));
    profile_add_count(g_region_profile.palette_entries,
                      static_cast<std::uint64_t>(palette_states.size()));

    // 挂入预序列化子树：mc_nbt_set 对同名子项是"整项替换"（旧 block_states 子树随之释放）。
    mc_nbt_tag* raw =
        mc_nbt_new_raw_compound("block_states", payload.data(), payload.size());
    if (raw == nullptr) {
        return false;
    }
    if (!mc_nbt_set(section, raw)) {
        mc_nbt_free(raw);
        return false;
    }
    *replaced = true;
    return true;
}

// 从源 region 文件取一个 chunk 的 NBT 根（解压 + parse）。成功返回树，失败 nullptr
// 并写 err。src_file 无效（文件不存在/太小/该槽位为空）也视为失败。
mc_nbt_tag* load_source_chunk(const std::vector<std::uint8_t>& src_file,
                              bool src_exists, int cx, int cz,
                              std::string& err) {
    if (!src_exists || src_file.size() < kHeaderBytes) {
        err = "source region file missing or too small";
        return nullptr;
    }
    const int lx = cx & 31;
    const int lz = cz & 31;
    const std::uint32_t entry =
        read_be32(src_file.data() + (static_cast<std::size_t>(lz) * 32U +
                                     static_cast<std::size_t>(lx)) * 4U);
    const std::uint32_t sector_offset = entry >> 8;
    if (sector_offset == 0U) {
        err = "source chunk not present";
        return nullptr;
    }
    const std::size_t chunk_off =
        static_cast<std::size_t>(sector_offset) * kSectorSize;
    if (chunk_off + 5U > src_file.size()) {
        err = "source chunk offset out of range";
        return nullptr;
    }
    const std::uint32_t payload_len = read_be32(src_file.data() + chunk_off);
    const std::uint8_t comp = src_file[chunk_off + 4U];
    if (payload_len < 1U) {
        err = "source chunk payload length invalid";
        return nullptr;
    }
    const std::size_t data_len = static_cast<std::size_t>(payload_len - 1U);
    if (chunk_off + 5U + data_len > src_file.size()) {
        err = "source chunk payload out of range";
        return nullptr;
    }
    std::vector<std::uint8_t> nbt;
    const profile_tp t_decompress = profile_now();
    const bool inflated =
        decompress_chunk(src_file.data() + chunk_off + 5U, data_len, comp, nbt);
    profile_add(g_region_profile.inflate_ns, profile_ns_since(t_decompress));
    if (!inflated) {
        err = "source chunk decompress failed";
        return nullptr;
    }
    const profile_tp t_parse = profile_now();
    mc_nbt_tag* root = mc_nbt_parse(nbt.data(), nbt.size());
    profile_add(g_region_profile.parse_ns, profile_ns_since(t_parse));
    if (root == nullptr) {
        err = "source chunk NBT parse failed";
        return nullptr;
    }
    return root;
}

// 把一个已装载区块重建成完整 payload（4B BE 长度 + 1B 压缩类型 + zlib 数据 +
// 0 填充到 sector 边界）。成功返回 true 并填 payload / sectors。
bool build_chunk_payload(mc_chunk_store* s, int cx, int cz,
                         const std::vector<std::uint8_t>& src_file,
                         bool src_exists, std::vector<std::uint8_t>& payload,
                         std::uint32_t& sectors, std::uint64_t& sections_replaced,
                         std::string& err) {
    payload.clear();
    sectors = 0;
    mc_nbt_tag* root = load_source_chunk(src_file, src_exists, cx, cz, err);
    if (root == nullptr) {
        return false;
    }

    bool ok = true;
    mc_nbt_tag* sections = mc_nbt_find(root, "sections");
    if (sections == nullptr) {
        mc_nbt_tag* level = mc_nbt_find(root, "Level");
        if (level != nullptr) {
            sections = mc_nbt_find(level, "sections");
        }
    }
    if (sections == nullptr || mc_nbt_type(sections) != MC_NBT_LIST) {
        mc_nbt_free(root);
        err = "chunk missing sections list";
        return false;
    }

    const std::size_t section_count = mc_nbt_count(sections);
    const profile_tp t_replace = profile_now();
    for (std::size_t i = 0; i < section_count && ok; ++i) {
        mc_nbt_tag* section = mc_nbt_at(sections, i);
        if (section == nullptr || mc_nbt_type(section) != MC_NBT_COMPOUND) {
            continue;
        }
        mc_nbt_tag* y_tag = mc_nbt_find(section, "Y");
        if (y_tag == nullptr) {
            continue;
        }
        const int sy = static_cast<int>(mc_nbt_get_int(y_tag, 0)) - kMinSectionY;
        if (sy < 0 || sy >= kSections) {
            continue; // 超出 store 段域：原样保留
        }
        const std::uint16_t* st = mc_store_section_ptr(s, cx, cz, sy);
        bool replaced = false;
        if (!replace_block_states(section, st, &replaced)) {
            err = "out of memory while rebuilding block_states";
            ok = false;
            break;
        }
        if (replaced) {
            ++sections_replaced;
        }
    }
    profile_add(g_region_profile.replace_ns, profile_ns_since(t_replace));
    if (!ok) {
        mc_nbt_free(root);
        return false;
    }

    const std::size_t nbt_size = mc_nbt_serialized_size(root);
    if (nbt_size == 0) {
        mc_nbt_free(root);
        err = "NBT serialize size failed";
        return false;
    }
    std::vector<std::uint8_t> nbt(nbt_size);
    const profile_tp t_serialize = profile_now();
    const std::size_t written = mc_nbt_serialize(root, nbt.data(), nbt.size());
    profile_add(g_region_profile.serialize_ns, profile_ns_since(t_serialize));
    profile_add_count(g_region_profile.nbt_bytes, static_cast<std::uint64_t>(nbt_size));
    mc_nbt_free(root);
    if (written != nbt_size) {
        err = "NBT serialize failed";
        return false;
    }

    std::vector<std::uint8_t> compressed;
    const std::uint32_t zlevel = zlib_level_for(nbt.size());
    g_region_profile.zlevel.store(zlevel, std::memory_order_relaxed);
    const profile_tp t_compress = profile_now();
    if (!compress_zlib(nbt, compressed, zlevel)) {
        err = "zlib compress failed";
        return false;
    }
    profile_add(g_region_profile.compress_ns, profile_ns_since(t_compress));
    profile_add_count(g_region_profile.compressed_bytes,
                      static_cast<std::uint64_t>(compressed.size()));
    const std::size_t total = 4U + 1U + compressed.size();
    const std::size_t sector_count = (total + kSectorSize - 1U) / kSectorSize;
    if (sector_count == 0 || sector_count > 255U) {
        err = "chunk payload too large for region sector count";
        return false;
    }
    sectors = static_cast<std::uint32_t>(sector_count);
    payload.assign(sector_count * kSectorSize, 0U);
    write_be32(payload.data(), static_cast<std::uint32_t>(1U + compressed.size()));
    payload[4] = kCompZlib;
    std::memcpy(payload.data() + 5, compressed.data(), compressed.size());
    return true;
}

// ---------------------------------------------------------------- M1：并行写回
//  两阶段：
//    A. 按 chunk 并行重建 payload（CPU 主成本：解压 -> NBT 树 -> 替换 block_states
//       -> 序列化 -> zlib 压缩）。每个 chunk 只写自己的结果槽，无共享写；
//    B. 按 region 并行装配 + 写文件（每个 .mca 独立文件名，互不干扰）。
//  结果与顺序无关：payload 只由 (源文件字节, store 内容) 决定，装配顺序固定
//  （slot 0..1023），因此 --threads 1/N 写出的文件逐字节相同。
struct chunk_build {
    std::vector<std::uint8_t> payload;
    std::uint32_t             sectors = 0;
    std::uint64_t             sections_replaced = 0;
    bool                      ok = false;
    std::string               error;
};

struct region_group {
    int                             rx = 0;
    int                             rz = 0;
    std::vector<std::uint8_t>       src_file;
    bool                            src_exists = false;
    bool                            src_ok = true;
    std::string                     src_error;
    std::vector<std::pair<int, int>> chunks;   // (cx, cz)
    std::size_t                     first_flat = 0;
    bool                            wrote = false;
    std::string                     error;
    std::uint64_t                   bytes_out = 0;
};

// 装配一个 region 文件：已装载区块用预构建 payload，其余槽位按源文件原样拷贝。
void assemble_region_file(const std::string& dir, region_group& g,
                          const std::vector<chunk_build>& builds) {
    std::vector<std::size_t> slot_to_build(kChunkSlots, static_cast<std::size_t>(-1));
    for (std::size_t i = 0; i < g.chunks.size(); ++i) {
        const int cx = g.chunks[i].first;
        const int cz = g.chunks[i].second;
        const std::size_t slot = static_cast<std::size_t>(cz & 31) * 32U +
                                 static_cast<std::size_t>(cx & 31);
        slot_to_build[slot] = g.first_flat + i;
    }

    std::vector<std::uint8_t> dst(kHeaderBytes, 0U);
    std::uint8_t timestamps[kTimestampBytes] = {0};
    if (g.src_exists && g.src_file.size() >= kHeaderBytes) {
        std::memcpy(timestamps, g.src_file.data() + kLocationBytes, kTimestampBytes);
    }
    const std::uint32_t now = static_cast<std::uint32_t>(std::time(nullptr));
    std::uint32_t next_sector = static_cast<std::uint32_t>(kHeaderBytes / kSectorSize);

    for (std::size_t slot = 0; slot < kChunkSlots; ++slot) {
        const std::size_t bi = slot_to_build[slot];
        if (bi != static_cast<std::size_t>(-1)) {
            const chunk_build& b = builds[bi];
            if (next_sector > 0xFFFFFFU) {
                g.error = "region file exceeds 24-bit sector offset";
                return;
            }
            write_be32(dst.data() + slot * 4U, (next_sector << 8) | b.sectors);
            write_be32(timestamps + slot * 4U, now);
            dst.insert(dst.end(), b.payload.begin(), b.payload.end());
            next_sector += b.sectors;
            continue;
        }
        // 未装载区块：按源文件原样拷贝（保持真实存档的其它区块不丢）。
        if (!g.src_exists || g.src_file.size() < kHeaderBytes) {
            continue;
        }
        const std::uint32_t entry = read_be32(g.src_file.data() + slot * 4U);
        const std::uint32_t sector_offset = entry >> 8;
        const std::uint32_t sector_count = entry & 0xFFU;
        if (sector_offset == 0U || sector_count == 0U) {
            continue;
        }
        const std::size_t copy_off =
            static_cast<std::size_t>(sector_offset) * kSectorSize;
        if (copy_off >= g.src_file.size()) {
            continue; // 源文件损坏/越界：丢弃该槽位而不是写出非法偏移
        }
        const std::size_t available = g.src_file.size() - copy_off;
        const std::size_t want = static_cast<std::size_t>(sector_count) * kSectorSize;
        const std::size_t copy_len = (want < available) ? want : available;
        if (next_sector > 0xFFFFFFU) {
            g.error = "region file exceeds 24-bit sector offset";
            return;
        }
        write_be32(dst.data() + slot * 4U, (next_sector << 8) | sector_count);
        const std::size_t append_at = dst.size();
        dst.resize(append_at + want, 0U);
        std::memcpy(dst.data() + append_at, g.src_file.data() + copy_off, copy_len);
        next_sector += sector_count;
    }

    // 时间戳表紧随偏移表。
    std::memcpy(dst.data() + kLocationBytes, timestamps, kTimestampBytes);

    const std::string dst_path = join_path(dir, region_file_name(g.rx, g.rz));
    if (!write_whole_file(dst_path, dst)) {
        g.error = "cannot write output region file";
        return;
    }
    g.bytes_out = static_cast<std::uint64_t>(dst.size());
    g.wrote = true;
}

// 阶段 A 的任务上下文 / 单 chunk 构建。
struct build_task {
    mc_chunk_store*            s = nullptr;
    std::vector<region_group>* groups = nullptr;
    std::vector<chunk_build>*  builds = nullptr;
};

void build_one_chunk(void* user, int index) {
    auto* t = static_cast<build_task*>(user);
    if (t == nullptr || t->s == nullptr || t->groups == nullptr || t->builds == nullptr) {
        return;
    }
    const std::size_t flat = static_cast<std::size_t>(index);
    const region_group* g = nullptr;
    std::size_t local = 0;
    for (std::size_t gi = 0; gi < t->groups->size(); ++gi) {
        const region_group& cand = (*t->groups)[gi];
        if (flat >= cand.first_flat && flat < cand.first_flat + cand.chunks.size()) {
            g = &cand;
            local = flat - cand.first_flat;
            break;
        }
    }
    if (g == nullptr) {
        return;
    }
    chunk_build& b = (*t->builds)[flat];
    const int cx = g->chunks[local].first;
    const int cz = g->chunks[local].second;
    try {
        std::string err;
        if (!build_chunk_payload(t->s, cx, cz, g->src_file, g->src_exists, b.payload,
                                 b.sectors, b.sections_replaced, err)) {
            b.ok = false;
            b.error = err.empty() ? "chunk rebuild failed" : err;
            return;
        }
        b.ok = true;
    } catch (...) {
        b.ok = false;
        b.error = "exception while rebuilding chunk payload";
    }
}

// 阶段 B 的任务上下文 / 单 region 装配写盘。
struct assemble_task {
    const std::string*            dir = nullptr;
    std::vector<region_group>*    groups = nullptr;
    const std::vector<chunk_build>* builds = nullptr;
};

void assemble_one_group(void* user, int index) {
    auto* t = static_cast<assemble_task*>(user);
    if (t == nullptr || t->dir == nullptr || t->groups == nullptr || t->builds == nullptr) {
        return;
    }
    region_group& g = (*t->groups)[static_cast<std::size_t>(index)];
    const profile_tp t_assemble = profile_now();
    try {
        assemble_region_file(*t->dir, g, *t->builds);
    } catch (...) {
        g.wrote = false;
        g.error = "exception while assembling region file";
    }
    profile_add(g_region_profile.assemble_ns, profile_ns_since(t_assemble));
}

} // namespace

// ------------------------------------------------------------------ 对外接口
extern "C" int mc_region_write_from_store(mc_chunk_store* s, const char* region_dir,
                                          mc_region_write_stats* out) {
    mc_region_write_stats local{};
    profile_reporter prof_guard;
    (void) prof_guard;
    if (out == nullptr) {
        out = &local; // 契约允许 out 为 nullptr：错误信息丢弃，内部仍可安全统计
    }
    *out = mc_region_write_stats{};
    if (s == nullptr || region_dir == nullptr || region_dir[0] == '\0') {
        set_error(out, "invalid argument");
        return 1;
    }
    // R13：装载期有未解析 palette 项时**拒绝写回**——否则未知方块会被写成空气（不可逆丢块）。
    {
        const std::uint64_t bad = mc_store_palette_unresolved(s);
        if (bad > 0) {
            char msg[256];
            std::snprintf(msg, sizeof(msg),
                          "refusing to write back: %llu unresolved palette entr%s "
                          "(would silently turn unknown blocks into air)",
                          static_cast<unsigned long long>(bad), bad == 1 ? "y" : "ies");
            set_error(out, msg);
            return 1;
        }
    }

    // 保护冻结 fixture：dst 不得指向 fixtures/world-20261209（大小写不敏感）。
    {
        std::string lowered(region_dir);
        for (char& ch : lowered) {
            ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
            if (ch == '\\') {
                ch = '/';
            }
        }
        if (lowered.find("world-20261209") != std::string::npos) {
            set_error(out, "refusing to write into fixture world-20261209 (case-insensitive)");
            return 1;
        }
    }

    const char* src_dir_raw = mc_store_source_dir(s);
    const std::string src_dir = (src_dir_raw != nullptr) ? src_dir_raw : "";
    if (src_dir.empty()) {
        set_error(out, "store has no source region dir (load a region first)");
        return 1;
    }

    int cx0 = 0;
    int cz0 = 0;
    int cx1 = 0;
    int cz1 = 0;
    if (!mc_store_chunk_bounds(s, &cx0, &cz0, &cx1, &cz1)) {
        set_error(out, "store has no loaded chunks");
        return 1;
    }

    // 目标目录：不存在则创建（CLI 传临时目录，脚本侧也可能已建）。
    {
        std::error_code ec;
        std::filesystem::create_directories(region_dir, ec);
        if (ec && !std::filesystem::is_directory(region_dir, ec)) {
            set_error(out, "cannot create output directory");
            return 1;
        }
    }

    // 已装载区块 -> 所属 region 文件分组（map 顺序 = 旧实现的确定性写回顺序）。
    std::map<std::pair<int, int>, std::vector<std::pair<int, int>>> grouped;
    std::uint64_t loaded = 0;
    for (int cz = cz0; cz < cz1; ++cz) {
        for (int cx = cx0; cx < cx1; ++cx) {
            if (!mc_store_has_chunk(s, cx, cz)) {
                continue;
            }
            ++loaded;
            const int rx = cx >> kRegionShift;
            const int rz = cz >> kRegionShift;
            grouped[{rx, rz}].emplace_back(cx, cz);
        }
    }
    if (loaded == 0) {
        set_error(out, "store has no loaded chunks");
        return 1;
    }

    // 扁平化为 region_group 列表（确定性顺序）。
    std::vector<region_group> groups;
    groups.reserve(grouped.size());
    std::size_t total_chunks = 0;
    for (auto& kv : grouped) {
        region_group g;
        g.rx = kv.first.first;
        g.rz = kv.first.second;
        g.chunks = std::move(kv.second);
        g.first_flat = total_chunks;
        total_chunks += g.chunks.size();
        groups.push_back(std::move(g));
    }

    // 阶段 0：每个源 region 文件只读一次（顺序；至多 4 个文件）。
    for (auto& g : groups) {
        const std::string src_path = join_path(src_dir, region_file_name(g.rx, g.rz));
        if (!read_whole_file(src_path, g.src_file, g.src_exists)) {
            g.src_ok = false;
            g.src_error = "cannot read source region file";
        }
    }
    for (auto& g : groups) {
        if (!g.src_ok) {
            set_error(out, g.src_error.c_str());
            return 1;
        }
    }

    // 阶段 A：按 chunk 并行重建 payload。
    std::vector<chunk_build> builds(total_chunks);
    build_task btask;
    btask.s = s;
    btask.groups = &groups;
    btask.builds = &builds;
    mc_threadpool_parallel_for(static_cast<int>(total_chunks), &build_one_chunk, &btask);

    // 按确定性顺序检查失败（region map 顺序 + 区块扫描顺序）。
    for (std::size_t gi = 0; gi < groups.size(); ++gi) {
        const region_group& g = groups[gi];
        for (std::size_t i = 0; i < g.chunks.size(); ++i) {
            const chunk_build& b = builds[g.first_flat + i];
            if (!b.ok) {
                char msg[256];
                std::snprintf(msg, sizeof(msg), "chunk (%d,%d): %s",
                              g.chunks[i].first, g.chunks[i].second,
                              b.error.empty() ? "chunk rebuild failed" : b.error.c_str());
                set_error(out, msg);
                return 1;
            }
        }
    }

    // 阶段 B：按 region 并行装配 + 写文件。
    const std::string dir_holder(region_dir);
    assemble_task atask;
    atask.dir = &dir_holder;
    atask.groups = &groups;
    atask.builds = &builds;
    mc_threadpool_parallel_for(static_cast<int>(groups.size()), &assemble_one_group, &atask);

    // 汇总（确定性顺序）：错误取第一个失败 region，统计为求和。
    for (auto& g : groups) {
        if (!g.wrote) {
            set_error(out, g.error.empty() ? "cannot write output region file" : g.error.c_str());
            return 1;
        }
        out->chunks_written += static_cast<std::uint64_t>(g.chunks.size());
        out->bytes_out += g.bytes_out;
    }
    for (std::size_t i = 0; i < total_chunks; ++i) {
        out->sections_replaced += builds[i].sections_replaced;
    }
    return 0;
}
