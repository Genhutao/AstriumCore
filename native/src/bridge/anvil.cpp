// ============================================================================
//  Anvil 只读探针实现（P3a-2）
//  契约：docs/contracts/anvil-read-v1.md（冻结）
//
//  流程：.mca 位置表 -> 扇区 -> u32 BE 长度 + 压缩字节 -> miniz 解压
//        -> NBT 子集解析 -> root.sections[].block_states.palette/data
//        -> palette[value] -> mc_reg_find_block -> mc_reg_block_default_state
//
//  只读，不修改文件；不新增 JNI 导出。
// ============================================================================
#include "anvil.h"
#include "chunk_extras.h"
#include "../world/end_gateway.h"
#include "../world/blaze_spawner.h"
#include "../world/beacon.h"
#include "../world/sign_text.h"
#include "structure_starts.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <functional>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <system_error>
#include <utility>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#else
#include <sys/stat.h>
#include <unistd.h>
#endif

#include "leveldat.h"
#include "miniz.h"
#include "nbt.h"
#include "mcchajian/registry/api.h"

namespace {

// ------------------------------------------------------------------ 常量
constexpr std::size_t kSectorSize = 4096;
constexpr std::size_t kLocationBytes = 4096;   // 1024 * 4B 位置表
constexpr std::size_t kTimestampBytes = 4096;  // 1024 * 4B 时间戳（忽略）
constexpr std::size_t kHeaderBytes = kLocationBytes + kTimestampBytes;
constexpr std::size_t kSectionsPerChunk = 1024;
constexpr std::size_t kBlocksPerSection = 16 * 16 * 16; // 4096

// 方块的注册表名是否为 "air"（用于"整段纯空气"快速通道判定）。
inline bool is_air_block(std::uint32_t block_index) {
    const char* name = mc_reg_block_name(block_index);
    if (name == nullptr) {
        return false;
    }
    return name[0] == 'a' && name[1] == 'i' && name[2] == 'r' && name[3] == '\0';
}

std::uint32_t read_be32(const std::uint8_t* p) {
    return (static_cast<std::uint32_t>(p[0]) << 24) |
           (static_cast<std::uint32_t>(p[1]) << 16) |
           (static_cast<std::uint32_t>(p[2]) << 8) |
           static_cast<std::uint32_t>(p[3]);
}

std::uint64_t read_be64(const std::uint8_t* p) {
    return (static_cast<std::uint64_t>(read_be32(p)) << 32) | read_be32(p + 4);
}

// ------------------------------------------------------------------ NBT
//  NBT 树的解析/序列化统一委托 bridge/nbt.{h,cpp}（唯一权威实现）。
//  本文件只保留**流式定向扫描器**（第19轮为装载热路径加的 Reader/skip_tag：
//  只做结构/边界校验、不分配节点），仅供 anvil_visit_chunk 使用；它不物化 NBT
//  树，因此与权威实现的差异仅是"不建树"这一性能取舍，不是第二套语义。
//  通用树解析（mc_anvil_probe）与解压都直接调用 mc_nbt_parse / mc_nbt::*。
//  下列 TAG_* 与权威 nbt.h 的 MC_NBT_* 同值，仅为流式扫描器保留短名。
enum : std::uint8_t {
    TAG_BYTE = MC_NBT_BYTE, TAG_SHORT = MC_NBT_SHORT, TAG_INT = MC_NBT_INT,
    TAG_LONG = MC_NBT_LONG, TAG_FLOAT = MC_NBT_FLOAT, TAG_DOUBLE = MC_NBT_DOUBLE,
    TAG_BYTE_ARRAY = MC_NBT_BYTE_ARRAY, TAG_STRING = MC_NBT_STRING,
    TAG_LIST = MC_NBT_LIST, TAG_COMPOUND = MC_NBT_COMPOUND,
    TAG_INT_ARRAY = MC_NBT_INT_ARRAY, TAG_LONG_ARRAY = MC_NBT_LONG_ARRAY
};

// 大端字节读取器；越界只置 ok=false，不做异常。
class Reader {
public:
    Reader(const std::uint8_t* data, std::size_t size) : p_(data), len_(size) {}

    bool ok() const { return ok_; }
    std::size_t pos() const { return pos_; }

    std::uint8_t u8() {
        if (!need(1)) {
            return 0;
        }
        return p_[pos_++];
    }
    std::uint16_t u16() {
        const std::uint8_t a = u8();
        const std::uint8_t b = u8();
        return static_cast<std::uint16_t>((static_cast<std::uint16_t>(a) << 8) |
                                          static_cast<std::uint16_t>(b));
    }
    std::uint32_t u32() {
        const std::uint8_t a = u8();
        const std::uint8_t b = u8();
        const std::uint8_t c = u8();
        const std::uint8_t d = u8();
        return (static_cast<std::uint32_t>(a) << 24) |
               (static_cast<std::uint32_t>(b) << 16) |
               (static_cast<std::uint32_t>(c) << 8) | static_cast<std::uint32_t>(d);
    }
    std::uint64_t u64() {
        const std::uint64_t hi = u32();
        const std::uint64_t lo = u32();
        return (hi << 32) | lo;
    }
    float f32() {
        const std::uint32_t bits = u32();
        float f = 0.0f;
        std::memcpy(&f, &bits, sizeof(f));
        return f;
    }
    double f64() {
        const std::uint64_t bits = u64();
        double d = 0.0;
        std::memcpy(&d, &bits, sizeof(d));
        return d;
    }
    std::string str() {
        const std::uint16_t n = u16();
        if (!need(n)) {
            return std::string();
        }
        std::string s(reinterpret_cast<const char*>(p_ + pos_), n);
        pos_ += n;
        return s;
    }
    // 跳过 n 个字节（用于 byte_array 等不需要内容的情况）。
    void skip(std::size_t n) {
        if (!need(n)) {
            return;
        }
        pos_ += n;
    }

    // 当前位置与底层缓冲（流式解析用：data long_array 直接指向解压缓冲）。
    void seek(std::size_t p) { pos_ = (p <= len_) ? p : len_; }
    const std::uint8_t* data() const { return p_; }
    std::size_t size() const { return len_; }

    // 读取键名：消费 <u16 长度><字节>，写入 out（NUL 结尾，超长截断）。
    // len 返回真实长度；调用方用 len 判断是否截断（> cap-1 即截断）。
    void key(char* out, std::size_t cap, std::size_t& len) {
        len = 0;
        if (cap == 0) { // 防御：不应发生
            return;
        }
        out[0] = '\0';
        const std::uint16_t n = u16();
        if (!need(n)) {
            return;
        }
        const std::size_t copy = (static_cast<std::size_t>(n) < cap) ? n : cap - 1;
        if (copy != 0) {
            std::memcpy(out, p_ + pos_, copy);
        }
        out[copy] = '\0';
        pos_ += n;
        len = n;
    }

    // 读取字符串的字节视图（不拷贝、不补 NUL，供竞技场复制）。
    bool str_view(const char** out, std::size_t& n) {
        const std::uint16_t k = u16();
        if (!need(k)) {
            *out = nullptr;
            n = 0;
            return false;
        }
        *out = reinterpret_cast<const char*>(p_ + pos_);
        n = k;
        pos_ += k;
        return true;
    }

private:
    bool need(std::size_t n) {
        if (!ok_) {
            return false;
        }
        if (n > len_ - pos_) { // len_ >= pos_ 始终成立
            ok_ = false;
            return false;
        }
        return true;
    }

    const std::uint8_t* p_;
    std::size_t len_;
    std::size_t pos_ = 0;
    bool ok_ = true;
};

// list 元素数量上限，防御损坏文件导致的巨额分配。
bool sane_count(std::int32_t n) {
    return n >= 0 && n <= (1 << 26);
}

// 第19轮：只做结构/边界校验的 NBT 跳过（不分配任何节点）。
// 与权威 mc_nbt_parse 的失败语义保持一致：未知 tag、End 作为 payload、结构越界、
// 计数不合理都会失败。解压缓冲是有限内存，故深度上限只是防御性护栏。
constexpr int kMaxNbtDepth = 512;

bool skip_tag(Reader& r, std::uint8_t type, int depth) {
    if (depth > kMaxNbtDepth) {
        return false;
    }
    switch (type) {
    case TAG_BYTE:
        r.skip(1);
        break;
    case TAG_SHORT:
        r.skip(2);
        break;
    case TAG_INT:
    case TAG_FLOAT:
        r.skip(4);
        break;
    case TAG_LONG:
    case TAG_DOUBLE:
        r.skip(8);
        break;
    case TAG_BYTE_ARRAY: {
        const std::int32_t n = static_cast<std::int32_t>(r.u32());
        if (!sane_count(n)) {
            return false;
        }
        r.skip(static_cast<std::size_t>(n));
        break;
    }
    case TAG_STRING: {
        const std::uint16_t n = r.u16();
        r.skip(n);
        break;
    }
    case TAG_LIST: {
        const std::uint8_t et = r.u8();
        const std::int32_t n = static_cast<std::int32_t>(r.u32());
        if (!sane_count(n)) {
            return false;
        }
        if (et == 0) { // 空列表合法；非空列表的元素类型不能是 End
            return n == 0;
        }
        for (std::int32_t i = 0; i < n; ++i) {
            if (!skip_tag(r, et, depth + 1)) {
                return false;
            }
        }
        break;
    }
    case TAG_COMPOUND: {
        for (;;) {
            const std::uint8_t ct = r.u8();
            if (!r.ok()) {
                return false;
            }
            if (ct == 0) {
                break;
            }
            const std::uint16_t n = r.u16();
            r.skip(n);
            if (!skip_tag(r, ct, depth + 1)) {
                return false;
            }
        }
        break;
    }
    case TAG_INT_ARRAY: {
        const std::int32_t n = static_cast<std::int32_t>(r.u32());
        if (!sane_count(n)) {
            return false;
        }
        r.skip(static_cast<std::size_t>(n) * 4U);
        break;
    }
    case TAG_LONG_ARRAY: {
        const std::int32_t n = static_cast<std::int32_t>(r.u32());
        if (!sane_count(n)) {
            return false;
        }
        r.skip(static_cast<std::size_t>(n) * 8U);
        break;
    }
    default:
        return false;
    }
    return r.ok();
}

// ------------------------------------------------------------------ 工具
std::uint32_t ceil_log2_bits(std::size_t paletteCount) {
    // bits = max(4, ceil(log2(paletteCount)))
    std::uint32_t bits = 4;
    std::uint64_t cap = std::uint64_t{1} << bits; // 2^bits
    while (cap < static_cast<std::uint64_t>(paletteCount)) {
        ++bits;
        cap <<= 1;
    }
    return bits;
}

const char* strip_namespace(const std::string& name) {
    const char prefix[] = "minecraft:";
    const std::size_t plen = sizeof(prefix) - 1;
    if (name.size() >= plen && name.compare(0, plen, prefix) == 0) {
        return name.c_str() + plen;
    }
    return name.c_str();
}

void set_error_msg(mc_anvil_stats* out, const char* msg) {
    if (out == nullptr) {
        return;
    }
    std::snprintf(out->error, sizeof(out->error), "%s", msg);
}

void set_error_idx(mc_anvil_stats* out, const char* prefix, std::size_t idx) {
    if (out == nullptr) {
        return;
    }
    std::snprintf(out->error, sizeof(out->error), "%s%llu)", prefix,
                  static_cast<unsigned long long>(idx));
}

} // namespace

// ------------------------------------------------------------------ 对外接口
extern "C" int mc_anvil_probe(const char* path, mc_anvil_stats* out) {
    if (out == nullptr) {
        return 1;
    }
    *out = mc_anvil_stats{};
    if (path == nullptr) {
        set_error_msg(out, "path is null");
        return 1;
    }

    // 读整个文件（只读）。
    std::vector<std::uint8_t> file;
    {
        std::FILE* fp = std::fopen(path, "rb");
        if (fp == nullptr) {
            set_error_msg(out, "cannot open file");
            return 1;
        }
        if (std::fseek(fp, 0, SEEK_END) != 0) {
            std::fclose(fp);
            set_error_msg(out, "seek failed");
            return 1;
        }
        const long sz = std::ftell(fp);
        if (sz < 0) {
            std::fclose(fp);
            set_error_msg(out, "tell failed");
            return 1;
        }
        std::rewind(fp);
        file.resize(static_cast<std::size_t>(sz));
        if (sz > 0) {
            const std::size_t got = std::fread(file.data(), 1, file.size(), fp);
            if (got != file.size()) {
                std::fclose(fp);
                set_error_msg(out, "short read");
                return 1;
            }
        }
        std::fclose(fp);
    }

    if (file.size() < kHeaderBytes) {
        set_error_msg(out, "file smaller than .mca header");
        return 1;
    }

    // 预先取得基岩默认 state（用于 bedrock_ok 语义自证）。
    std::uint32_t bedrockState = 0xFFFFFFFFU;
    {
        const std::int32_t bidx = mc_reg_find_block("bedrock");
        if (bidx >= 0) {
            bedrockState = mc_reg_block_default_state(static_cast<std::uint32_t>(bidx));
        }
    }

    std::uint64_t bedrock_layers_checked = 0;
    bool bedrock_all_ok = true;

    const std::uint8_t* base = file.data();
    for (std::size_t i = 0; i < kSectionsPerChunk; ++i) {
        const std::uint32_t entry = read_be32(base + i * 4);
        const std::uint32_t sectorOffset = entry >> 8;
        const std::uint32_t sectorCount = entry & 0xFFU;
        if (sectorOffset == 0) {
            continue; // 空区块
        }
        (void)sectorCount;
        ++out->chunks_total;

        const std::size_t chunkOff = static_cast<std::size_t>(sectorOffset) * kSectorSize;
        if (chunkOff + 5 > file.size()) {
            set_error_idx(out, "chunk offset out of range (idx=", i);
            return 1;
        }
        const std::uint32_t payloadLen = read_be32(base + chunkOff);
        const std::uint8_t comp = base[chunkOff + 4];
        if (payloadLen < 1) {
            set_error_idx(out, "chunk payload length invalid (idx=", i);
            return 1;
        }
        const std::size_t dataLen = static_cast<std::size_t>(payloadLen - 1);
        const std::size_t dataOff = chunkOff + 5;
        if (dataOff + dataLen > file.size()) {
            set_error_idx(out, "chunk payload out of range (idx=", i);
            return 1;
        }

        std::string derr;
        std::vector<std::uint8_t> nbt;
        if (!mc_nbt::decompress_payload(base + dataOff, dataLen, comp, nbt, derr)) {
            set_error_msg(out, derr.c_str());
            return 1;
        }

        // 通用树解析：统一委托 bridge/nbt.cpp（唯一权威 NBT 实现）。
        mc_nbt_tag* root = mc_nbt_parse(nbt.data(), nbt.size());
        if (root == nullptr) {
            set_error_idx(out, "NBT parse failed (idx=", i);
            return 1;
        }
        struct RootGuard {
            mc_nbt_tag* t;
            ~RootGuard() { mc_nbt_free(t); }
        } root_guard{root};

        // 定位 sections：优先 root.sections，兼容 Level.sections。
        mc_nbt_tag* sections = mc_nbt_find(root, "sections");
        if (sections == nullptr) {
            mc_nbt_tag* level = mc_nbt_find(root, "Level");
            if (level != nullptr) {
                sections = mc_nbt_find(level, "sections");
            }
        }
        if (sections == nullptr || mc_nbt_type(sections) != MC_NBT_LIST) {
            set_error_idx(out, "chunk missing sections list (idx=", i);
            return 1;
        }

        const std::size_t sectionCount = mc_nbt_count(sections);
        for (std::size_t sectionIndex = 0; sectionIndex < sectionCount; ++sectionIndex) {
            mc_nbt_tag* section = mc_nbt_at(sections, sectionIndex);
            if (section == nullptr || mc_nbt_type(section) != MC_NBT_COMPOUND) {
                continue;
            }
            mc_nbt_tag* yTag = mc_nbt_find(section, "Y");
            mc_nbt_tag* blockStates = mc_nbt_find(section, "block_states");
            if (yTag == nullptr || blockStates == nullptr ||
                mc_nbt_type(blockStates) != MC_NBT_COMPOUND) {
                continue; // 无方块数据的 section（如仅生物群系）
            }
            const int sectionY = static_cast<int>(mc_nbt_get_int(yTag, 0));

            mc_nbt_tag* palette = mc_nbt_find(blockStates, "palette");
            if (palette == nullptr || mc_nbt_type(palette) != MC_NBT_LIST ||
                mc_nbt_count(palette) == 0) {
                continue;
            }
            const std::size_t paletteCount = mc_nbt_count(palette);
            if (paletteCount > 0xFFFFU) {
                set_error_idx(out, "palette too large (idx=", i);
                return 1;
            }

            // 解析调色板 -> 默认 state。
            std::vector<std::uint32_t> palState(paletteCount, 0U);
            bool sectionHasBedrock = false;
            bool paletteBad = false;
            for (std::size_t pi = 0; pi < paletteCount; ++pi) {
                mc_nbt_tag* entryTag = mc_nbt_at(palette, pi);
                mc_nbt_tag* nameTag = mc_nbt_find(entryTag, "Name");
                const char* nameStr = mc_nbt_get_string(nameTag);
                if (nameTag == nullptr || mc_nbt_type(nameTag) != MC_NBT_STRING ||
                    nameStr == nullptr) {
                    paletteBad = true;
                    continue;
                }
                const std::string fullName(nameStr);
                const char* baseName = strip_namespace(fullName);
                const std::int32_t blockIdx = mc_reg_find_block(baseName);
                if (blockIdx < 0) {
                    ++out->palette_unresolved;
                    palState[pi] = 0U;
                    continue;
                }
                const std::uint32_t state =
                    mc_reg_block_default_state(static_cast<std::uint32_t>(blockIdx));
                palState[pi] = state;
                if (state > out->max_state) {
                    out->max_state = state;
                }
                if (bedrockState != 0xFFFFFFFFU && state == bedrockState) {
                    sectionHasBedrock = true;
                }
            }
            if (paletteBad) {
                set_error_idx(out, "palette entry missing Name (idx=", i);
                return 1;
            }

            ++out->sections;
            out->blocks += kBlocksPerSection;

            mc_nbt_tag* dataTag = mc_nbt_find(blockStates, "data");
            const bool hasData =
                (dataTag != nullptr && mc_nbt_type(dataTag) == MC_NBT_LONG_ARRAY);
            const std::size_t dataWords = hasData ? mc_nbt_array_len(dataTag) : 0U;

            const std::uint32_t bits = ceil_log2_bits(paletteCount);
            const std::uint32_t perLong = 64U / bits;
            const std::uint64_t mask = (std::uint64_t{1} << bits) - 1U;

            auto value_at = [&](std::size_t idx) -> std::size_t {
                if (!hasData) {
                    return 0; // 单 palette：整段 palette[0]
                }
                const std::size_t wordIdx = idx / perLong;
                if (wordIdx >= dataWords) {
                    return 0;
                }
                const std::uint64_t word = static_cast<std::uint64_t>(
                    mc_nbt_array_at(dataTag, wordIdx, 0));
                const std::uint32_t shift =
                    static_cast<std::uint32_t>((idx % perLong) * bits);
                return static_cast<std::size_t>((word >> shift) & mask);
            };

            // 全量扫描一次：更新 max_state（含 air 等所有被解码方块）。
            for (std::size_t idx = 0; idx < kBlocksPerSection; ++idx) {
                const std::size_t v = value_at(idx);
                const std::uint32_t state =
                    (v < paletteCount) ? palState[v] : palState[0];
                if (state > out->max_state) {
                    out->max_state = state;
                }
            }

            // bedrock_ok 自证：对含基岩的底部段（Y=-4，世界 y=-64..-49），
            // 校验世界 y=-64（段内 local y=0）整层为基岩。真实存档为超平坦，
            // 仅最底层 y=-64 完整基岩，故以“基岩层完整”为语义。
            if (sectionY == -4 && sectionHasBedrock && bedrockState != 0xFFFFFFFFU) {
                bool layerOk = true;
                for (std::size_t z = 0; z < 16 && layerOk; ++z) {
                    for (std::size_t x = 0; x < 16; ++x) {
                        const std::size_t idx = (0 * 16 + z) * 16 + x;
                        const std::size_t v = value_at(idx);
                        const std::uint32_t state =
                            (v < paletteCount) ? palState[v] : palState[0];
                        if (state != bedrockState) {
                            layerOk = false;
                            break;
                        }
                    }
                }
                ++bedrock_layers_checked;
                if (!layerOk) {
                    bedrock_all_ok = false;
                }
            }
        }

        ++out->chunks_read;
    }

    out->bedrock_ok =
        (bedrock_layers_checked > 0 && bedrock_all_ok) ? 1U : 0U;
    return 0;
}

// ============================================================================
//  P3b-1 追加：单区块解码遍历（供 worldload.cpp 复用）
//
//  与 mc_anvil_probe 共用同一套容器/解压/NBT/位宽解码实现，但把每个方块
//  通过回调交给调用方（世界装载），并带上 palette 项的 Properties 键值，
//  以便走 mc_reg_state_of 做属性 → stateId。
//
//  说明：本函数为**追加**，不改变 mc_anvil_probe 的任何行为。
// ============================================================================
namespace {

// palette 项视图（第19轮：改为竞技场/复用缓冲承载，见文件末尾“流式定向解析”一节）。
using pal_view = mc::anvil::PaletteEntry;
static_assert(sizeof(void*) != 8 || sizeof(pal_view) == 32);

// ------------------------------------------------------------------ region 文件缓存（P13-1 / 第19轮）
//  问题1：anvil_visit_chunk 逐区块调用，原先每次 fopen/fread 整个 .mca（938 KiB）；
//        area=15（225 区块）累计读 ≈211 MiB，最优仅 ≈0.94 MiB（每文件读一次）。
//  问题2（第19轮实测）：原先**每次**访问 region 缓存都做 last_write_time + file_size
//        两次文件系统调用。空区块（location 表 offset==0）也要付这笔钱：
//        area=15 相对 area=6 多出的 189 个空区块每个 ≈53.7 µs，比真实解码还贵。
//  做法：
//    - 按完整路径缓存文件字节，同一次装载内每个 region 文件只读一次；
//    - (size, mtime) **按装载代次只探测一次**：同代次内重复访问直接复用上次的
//      探测结果，空区块与命中区块都不再触发任何文件系统调用；
//    - 每次 mc_store_load_region 分配独立的装载代次，批内工作线程共用。
//      单区块及发包读取不属于任何批次，每次都核验路径。
// Bound cache-owned bytes as well as paths. An active lease can outlive eviction.
// While retained, world loading reuses its first result for the epoch, including
// a missing region. Packet side data checks the saved file on every lookup.
// Both readers share a region image if they observe the same file stamp.
struct region_cache_budget {
    bool lite;
    std::size_t paths;
    std::size_t bytes;
};

const region_cache_budget& region_budget() noexcept {
    // 只在首次使用时读取开关。超出预算的区块复用带版本校验的按记录读取路径。
    static const auto budget = [] {
        const char* lite = std::getenv("ASTRIUM_LITE");
        return lite && std::strcmp(lite, "1") == 0
            ? region_cache_budget{true, 4, 4U * 1024U * 1024U}
            : region_cache_budget{false, 8, 32U * 1024U * 1024U};
    }();
    return budget;
}

using region_file_version = mc::anvil::RegionFileVersion;

// Same-inode, equal-length rewrites can share both timestamps within one
// filesystem clock tick. Never publish an image/record read inside that
// interval for reuse by independent loads. Evaluate this *before* disk I/O so
// a slow read can't make a fresh timestamp look old. The current batch may
// still share its immutable lease. Allow for coarser whole-second timestamps.
bool cacheable_version(const region_file_version& version) noexcept {
#ifdef _WIN32
    FILETIME clock{};
    GetSystemTimeAsFileTime(&clock);
    const std::int64_t now = (static_cast<std::int64_t>(clock.dwHighDateTime) << 32) |
                             clock.dwLowDateTime;
    const auto old = [now](std::int64_t stamp) {
        constexpr std::int64_t second = 10'000'000;
        return stamp > 0 && stamp < now - (stamp % second ? second / 10 : 2 * second);
    };
    return old(version.changed) && old(version.modified);
#else
    using namespace std::chrono;
    const auto now = system_clock::now().time_since_epoch();
    const auto old = [now](std::int64_t stamp, long ns) {
        const auto cutoff = now - milliseconds(ns == 0 ? 2000 : 100);
        const auto whole = duration_cast<seconds>(cutoff);
        return stamp < whole.count() ||
               (stamp == whole.count() && nanoseconds(ns) < cutoff - whole);
    };
    return old(version.changed, version.changed_ns) &&
           old(version.modified, version.modified_ns);
#endif
}

struct region_file_stamp {
    region_file_version version;
    const char* error = nullptr;
    bool exists = false;
    bool reusable = false;
};

struct region_cache_entry {
    std::string path;
    mc::anvil::RegionFileLease bytes;
    region_file_version version;
    mc::anvil::RegionFileLease epoch_bytes;
    std::uint64_t probed_epoch = 0;
    bool epoch_probed = false;
};

std::mutex& region_cache_mutex() {
    static std::mutex cache_mutex;
    return cache_mutex;
}

// 只串行化刷新和失效，避免多个整文件缓冲并存；命中不必等待其他区域读盘。
// 同时持锁时始终先取刷新锁，再取 LRU 锁。
std::mutex& region_refresh_mutex() {
    static std::mutex refresh_mutex;
    return refresh_mutex;
}

std::vector<region_cache_entry>& region_cache() {
    static std::vector<region_cache_entry> cache;
    return cache;
}

std::size_t retained_bytes(const region_cache_entry& entry) noexcept {
    const auto live = entry.bytes ? entry.bytes->capacity() : 0;
    const auto epoch = entry.epoch_bytes && entry.epoch_bytes != entry.bytes
        ? entry.epoch_bytes->capacity() : 0;
    return live + epoch;
}

std::size_t retained_bytes(const std::vector<region_cache_entry>& cache) noexcept {
    std::size_t total = 0;
    for (const auto& entry : cache) total += retained_bytes(entry);
    return total;
}

#ifdef _WIN32
region_file_stamp stat_region_handle(HANDLE handle) {
    FILE_BASIC_INFO basic{};
    FILE_ID_INFO id{};
    BY_HANDLE_FILE_INFORMATION info{};
    if (!GetFileInformationByHandle(handle, &info) ||
        (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0 ||
        !GetFileInformationByHandleEx(handle, FileBasicInfo, &basic, sizeof(basic)) ||
        !GetFileInformationByHandleEx(handle, FileIdInfo, &id, sizeof(id))) return {};
    region_file_version version{};
    version.size = (static_cast<std::uint64_t>(info.nFileSizeHigh) << 32) | info.nFileSizeLow;
    version.volume = id.VolumeSerialNumber;
    std::memcpy(version.file.data(), id.FileId.Identifier, sizeof(id.FileId.Identifier));
    version.modified = basic.LastWriteTime.QuadPart;
    version.changed = basic.ChangeTime.QuadPart;
    return {version, nullptr, true, true};
}
#else
region_file_stamp stat_region_info(const struct stat& info) {
    if (!S_ISREG(info.st_mode) || info.st_size < 0) return {};
    region_file_version version{};
    version.size = static_cast<std::uint64_t>(info.st_size);
    version.volume = static_cast<std::uint64_t>(info.st_dev);
    version.file[0] = static_cast<std::uint64_t>(info.st_ino);
#ifdef __APPLE__
    version.modified = info.st_mtimespec.tv_sec;
    version.changed = info.st_ctimespec.tv_sec;
    version.modified_ns = info.st_mtimespec.tv_nsec;
    version.changed_ns = info.st_ctimespec.tv_nsec;
#else
    version.modified = info.st_mtim.tv_sec;
    version.changed = info.st_ctim.tv_sec;
    version.modified_ns = info.st_mtim.tv_nsec;
    version.changed_ns = info.st_ctim.tv_nsec;
#endif
    return {version, nullptr, true, true};
}
#endif

// Include file identity and change time so a replacement or a rewrite with the
// original mtime still invalidates saved packet data.
region_file_stamp observe_region_file(const char* path) {
#ifdef _WIN32
    const HANDLE handle = CreateFileA(path, FILE_READ_ATTRIBUTES | FILE_READ_DATA,
                                     FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                                     nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS, nullptr);
    if (handle != INVALID_HANDLE_VALUE) {
        const auto stamp = stat_region_handle(handle);
        CloseHandle(handle);
        if (stamp.exists) return stamp;
    }
#else
    struct stat info {};
    if (::stat(path, &info) == 0) {
        const auto stamp = stat_region_info(info);
        if (stamp.exists) return stamp;
    }
#endif

    // Preserve Anvil's diagnostics for missing paths, broken symlinks, etc.
    // A filesystem without the fields above can still be read without interning.
    std::error_code ec;
    const std::filesystem::path fs_path(path);
    const auto status = std::filesystem::symlink_status(fs_path, ec);
    if (status.type() == std::filesystem::file_type::not_found) return {};
    if (ec) return {{}, "cannot stat region file"};
    const auto modified = std::filesystem::last_write_time(fs_path, ec);
    if (ec) return {{}, "cannot read region modification time"};
    const auto size = std::filesystem::file_size(fs_path, ec);
    if (ec) return {{}, "cannot read region size"};
    region_file_version version{};
    version.size = static_cast<std::uint64_t>(size);
    version.modified = static_cast<std::int64_t>(modified.time_since_epoch().count());
    return {version, nullptr, true, false};
}

// Concurrent chunk encoders often inspect the same region thousands of
// times in a burst. Coalesce only calls that started before the underlying
// file observation began. There is no interval during which a later call
// may bypass revalidation, even if it follows another request immediately.
region_file_stamp stat_region_file(const char* path) {
    struct Lane {
        std::atomic<std::uint64_t> requests{0};
        std::mutex mutex;
        std::uint64_t observed = 0;
        std::string path;
        region_file_stamp stamp{};
    };
    alignas(64) static std::array<Lane, 128> lanes;
    static std::atomic<unsigned> next{0};
    static thread_local const unsigned group = next.fetch_add(1, std::memory_order_relaxed) % 4;
    const std::string_view name(path);
    auto& lane = lanes[(std::hash<std::string_view>{}(name) % 32) * 4 + group];
    const auto ticket = lane.requests.fetch_add(1, std::memory_order_relaxed) + 1;
    std::lock_guard lock(lane.mutex);
    if (ticket <= lane.observed && lane.path == name) return lane.stamp;
    // Take the cutoff before opening the file. A follower arriving during
    // the I/O must inspect the path again to catch a concurrent replacement.
    const auto cutoff = lane.requests.load(std::memory_order_acquire);
    const auto stamp = observe_region_file(path);
    if (lane.path != name) lane.path.assign(name);
    lane.stamp = stamp;
    lane.observed = cutoff;
    return stamp;
}

// 把 path 的当前内容读入 out（错误信息与原先 impl 的措辞保持一致）。
bool read_region_file(const char* path, std::vector<std::uint8_t>& out,
                      const char*& err) {
    const std::unique_ptr<std::FILE, decltype(&std::fclose)> fp(std::fopen(path, "rb"),
                                                              &std::fclose);
    if (fp == nullptr) {
        err = "cannot open file";
        return false;
    }
    if (std::fseek(fp.get(), 0, SEEK_END) != 0) {
        err = "seek failed";
        return false;
    }
    const long sz = std::ftell(fp.get());
    if (sz < 0) {
        err = "tell failed";
        return false;
    }
    std::rewind(fp.get());
    out.resize(static_cast<std::size_t>(sz));
    if (!out.empty() && std::fread(out.data(), 1, out.size(), fp.get()) != out.size()) {
        err = "short read";
        return false;
    }
    return true;
}

// Read just the location entry and inline record from one open file. Validate
// the open file and the name after reading, including for an empty slot.
const char* read_region_chunk_record_once(const char* path, std::size_t index,
                                          std::vector<std::uint8_t>& record, bool& changed,
                                          region_file_version* version) {
#ifdef _WIN32
    struct File {
        HANDLE handle;
        ~File() { if (handle != INVALID_HANDLE_VALUE) CloseHandle(handle); }
    } file{CreateFileA(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                       nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr)};
    if (file.handle == INVALID_HANDLE_VALUE) return "cannot open region file";
    const auto stamp = [&] { return stat_region_handle(file.handle); };
    const auto read_at = [&](std::uint64_t offset, void* data, std::size_t size) {
        LARGE_INTEGER pos{};
        pos.QuadPart = static_cast<LONGLONG>(offset);
        DWORD got = 0;
        return SetFilePointerEx(file.handle, pos, nullptr, FILE_BEGIN) &&
               ReadFile(file.handle, data, static_cast<DWORD>(size), &got, nullptr) && got == size;
    };
#else
    const std::unique_ptr<std::FILE, decltype(&std::fclose)> file(std::fopen(path, "rb"), &std::fclose);
    if (!file) return "cannot open region file";
    const auto stamp = [&] {
        struct stat info {};
        return ::fstat(::fileno(file.get()), &info) == 0 ? stat_region_info(info) : region_file_stamp{};
    };
    const auto read_at = [&](std::uint64_t offset, void* data, std::size_t size) {
        return ::fseeko(file.get(), static_cast<off_t>(offset), SEEK_SET) == 0 &&
               std::fread(data, 1, size, file.get()) == size;
    };
#endif
    const auto before = stamp();
    if (!before.reusable) return "cannot inspect open region file";
    if (before.version.size < kHeaderBytes) return "file smaller than .mca header";
    std::uint8_t word[4]{};
    if (!read_at(index * 4U, word, sizeof(word))) return "short region location read";
    const auto entry = read_be32(word);
    if (entry != 0U) {
        const auto sector_offset = entry >> 8;
        const auto sector_count = entry & 0xFFU;
        if (sector_offset < 2U || sector_count == 0U ||
            (static_cast<std::uint64_t>(sector_offset) + sector_count) * kSectorSize > before.version.size) {
            return "invalid chunk sector allocation";
        }
        const auto offset = static_cast<std::uint64_t>(sector_offset) * kSectorSize;
        if (!read_at(offset, word, sizeof(word))) return "short chunk record header";
        const auto length = read_be32(word);
        if (length < 1U) return "chunk payload length invalid";
        if (length > sector_count * kSectorSize - 4U) return "chunk payload out of range";
        record.resize(length);
        if (!read_at(offset + 4U, record.data(), record.size())) return "short chunk payload read";
    }
    const auto after = stamp();
    const auto named = stat_region_file(path);
    if (!after.reusable || !named.reusable || before.version != after.version || after.version != named.version) {
        changed = true;
        return "region file changed during chunk read";
    }
    if (version != nullptr) *version = after.version;
    return nullptr;
}

const char* read_region_chunk_record(const char* path, std::size_t index,
                                     std::vector<std::uint8_t>& record,
                                     region_file_version* version = nullptr) {
    constexpr int kReadAttempts = 4;
    const char* error = nullptr;
    for (int attempt = 0; attempt < kReadAttempts; ++attempt) {
        record.clear();
        bool changed = false;
        error = read_region_chunk_record_once(path, index, record, changed, version);
        if (!changed) return error;
    }
    record.clear();
    return error;
}

// 缓存查询结果：bytes == nullptr 表示文件不存在；error 非空表示读失败。
// bytes 是 shared_ptr：调用方持有期间即使缓存被清空/重读也不会悬垂。
struct region_cache_view {
    mc::anvil::RegionFileLease bytes;
    const char* error = nullptr;
    bool oversized = false;
    bool unchanged = false;
    region_file_version oversized_version{};
    bool cacheable_record = false;
};

region_cache_view refresh_region_file(const char* path, region_cache_entry& entry,
                                      bool bypass_oversized) {
    const region_file_stamp before = stat_region_file(path);
    const bool cacheable = before.reusable && cacheable_version(before.version);
    if (cacheable && entry.bytes != nullptr && entry.version == before.version) {
        return {entry.bytes, nullptr};
    }
    entry.bytes.reset();
    if (bypass_oversized && before.exists && before.reusable && before.version.size > region_budget().bytes) {
        return {nullptr, nullptr, true, false, before.version, cacheable};
    }
    if (!before.exists) {
        return {nullptr, before.error};
    }

    std::vector<std::uint8_t> fresh;
    const char* error = nullptr;
    if (!read_region_file(path, fresh, error)) {
        return {nullptr, error};
    }
    // A save can replace the path between the metadata query and the open, or
    // while the file is being read. Publish only bytes from a stable file stamp.
    const region_file_stamp after = stat_region_file(path);
    if (!after.exists || before.reusable != after.reusable ||
        !(before.version == after.version) || fresh.size() != after.version.size) {
        return {nullptr, "region file changed during read"};
    }
    auto bytes = std::make_shared<const std::vector<std::uint8_t>>(std::move(fresh));
    if (cacheable) {
        entry.version = after.version;
        entry.bytes = bytes;
    }
    return {std::move(bytes), nullptr};
}

// 大区域按记录读取。只缓存已校验过的压缩载荷，文件身份、版本和槽位共同定位。
// 与整文件共用预算和互斥量，命中返回只读租约，读盘和解压都不持锁。
struct compressed_record {
    region_file_version version;
    std::size_t slot;
    mc::anvil::RegionFileLease payload;
};
struct record_cache {
    std::vector<compressed_record> entries;
    std::size_t bytes = 0;
    std::uint64_t generation = 0;

    void trim(std::size_t budget) {
        while (bytes > budget || entries.size() > 64) {
            bytes -= entries.front().payload->capacity();
            entries.erase(entries.begin());
        }
    }
};
record_cache& records() {
    static record_cache cache;
    return cache;
}

mc::anvil::RegionFileLease lookup_record(const region_file_version& version, std::size_t slot,
                                          std::uint64_t& generation) {
    std::lock_guard guard(region_cache_mutex());
    auto& cache = records();
    generation = cache.generation;
    auto& entries = cache.entries;
    const auto it = std::find_if(entries.begin(), entries.end(), [&](const auto& e) {
        return e.slot == slot && e.version == version;
    });
    if (it == entries.end()) return {};
    std::rotate(it, it + 1, entries.end());
    return entries.back().payload;
}

mc::anvil::RegionFileLease remember_record(const region_file_version& version, std::size_t slot,
                                            std::uint64_t generation, std::vector<std::uint8_t>& data) {
    constexpr std::size_t limit = 256U * 1024U;
    if (data.empty() || data.capacity() > limit) return {};
    std::lock_guard guard(region_cache_mutex());
    auto& cache = records();
    if (cache.generation != generation) return {};
    const auto used = retained_bytes(region_cache());
    if (used >= region_budget().bytes) return {};
    const auto budget = std::min(limit, region_budget().bytes - used);
    if (data.capacity() > budget) return {};
    for (const auto& e : cache.entries) {
        if (e.slot == slot && e.version == version) return e.payload;
    }
    // 缓存分配失败不影响本次解码。移动载荷后即使插入失败也要保留租约。
    mc::anvil::RegionFileLease payload;
    try {
        payload = std::make_shared<const std::vector<std::uint8_t>>(std::move(data));
        cache.entries.push_back({version, slot, payload});
        cache.bytes += payload->capacity();
        cache.trim(budget);
    } catch (const std::bad_alloc&) {
        return payload;
    }
    return payload;
}

region_cache_view region_cache_get(const char* path, std::uint64_t load_id,
                                   bool bounded_record = false,
                                   const region_file_version* known = nullptr) {
    // Packet probes run concurrently. Only a cache miss or a changed stamp needs
    // to probe again under the lock before publishing a new image.
    region_file_stamp packet_stamp;
    if (load_id == 0) {
        packet_stamp = stat_region_file(path);
        if (!packet_stamp.exists) return {nullptr, packet_stamp.error};
        if (bounded_record && packet_stamp.reusable && packet_stamp.version.size > region_budget().bytes) {
            const bool cacheable = cacheable_version(packet_stamp.version);
            return {nullptr, nullptr, true, cacheable && known != nullptr && *known == packet_stamp.version,
                    packet_stamp.version, cacheable};
        }
    }
    auto& cache = region_cache();
    std::unique_lock refresh(region_refresh_mutex(), std::defer_lock);
    std::unique_lock lk(region_cache_mutex());
    bool found = false;
    for (;;) {
        auto entry = std::find_if(cache.begin(), cache.end(), [path](const auto& candidate) {
            return candidate.path == path;
        });
        found = entry != cache.end();
        if (found) {
            if (entry + 1 != cache.end()) std::rotate(entry, entry + 1, cache.end());
            auto& recent = cache.back();
            if (load_id != 0 && recent.epoch_probed && recent.probed_epoch == load_id) {
                return {recent.epoch_bytes, nullptr};
            }
            if (load_id == 0 && packet_stamp.reusable && recent.bytes != nullptr &&
                recent.version == packet_stamp.version && cacheable_version(packet_stamp.version)) {
                return {recent.bytes, nullptr};
            }
        }
        if (refresh.owns_lock()) break;
        // 等待刷新时必须释放 LRU 锁；重新查找，复用其他线程刚发布的镜像。
        lk.unlock();
        refresh.lock();
        lk.lock();
    }

    region_cache_entry new_entry;
    auto& target = found ? cache.back() : new_entry;
    // 只有新路径读入局部对象时才放开 LRU 锁；已有条目原位刷新，不另存旧镜像。
    if (!found) lk.unlock();
    auto view = refresh_region_file(path, target, bounded_record || load_id != 0);
    if (!found) lk.lock();
    if (view.oversized) {
        if (found) cache.pop_back();
        return view;
    }
    if (load_id != 0 && view.error == nullptr) {
        target.epoch_bytes = view.bytes;
        target.probed_epoch = load_id;
        target.epoch_probed = true;
    }
    if (retained_bytes(target) > region_budget().bytes) {
        // Serve this read without caching the oversized image or displacing
        // the other paths. The caller already owns its immutable lease.
        if (found) cache.pop_back();
        return view;
    }
    if (!found && (target.bytes != nullptr || target.epoch_probed)) {
        target.path = path;
        cache.push_back(std::move(new_entry));
    }
    auto retained = retained_bytes(cache);
    while (cache.size() > region_budget().paths || retained > region_budget().bytes) {
        retained -= retained_bytes(cache.front());
        cache.erase(cache.begin());
    }
    if (region_budget().lite) records().trim(region_budget().bytes - retained);
    return view;
}

// ============================================================================
//  第19轮：装载路径专用“流式定向解析 + 每线程竞技场”
//
//  旧实现把整个区块 NBT 物化成通用 Tag 树（std::string / std::vector 到处 new），
//  实测每区块约 4000 次 new/delete；而 anvil_visit_chunk 只需要：
//      root.sections[] -> { Y, block_states { palette[], data } }
//  其余标签（entities / Heightmaps / PostProcessing / biomes / light ...）解析完就丢。
//  故装载路径改为：
//    - 解压输出写进每线程复用缓冲（tinfl 流式写出，稳态 0 分配、0 拷贝）；
//    - 未知标签用 skip_tag 纯字节跳过（只做结构/边界校验，不分配节点）；
//    - palette 名/Properties 键值写进每线程分块竞技场（整块申请、bump 分配、
//      按 section 重置复用，稳态 0 分配）；data long_array 直接指向解压缓冲
//      （大端按需读取），不再每段拷贝 2 KiB；
//    - 注册表 name -> block index 做线程内记忆（全空气区块每段都是同一个 "air"）。
//  正确性：仍按 NBT wire format 完整校验结构；损坏文件的失败语义与旧通用解析一致
//  （同为 "NBT parse failed"），palette 相关错误文案保持不变；visit 回调的
//  坐标/顺序/palette 键值内容与旧实现逐位一致（哈希门禁比对）。
//
//  该实现只作用于 anvil_visit_chunk；mc_anvil_probe 仍走原通用解析（行为完全不变）。
// ============================================================================

constexpr std::size_t kStrBlockBytes = 8192;

// 每线程字符串竞技场：分块 bump 分配，块不回收 → 指针稳定；reset 后复用块，
// 稳态（块已按需申请过一次后）零堆分配。
struct str_arena {
    std::vector<std::unique_ptr<char[]>> blocks;
    std::size_t bi = 0;
    std::size_t off = 0;

    void reset() {
        bi = 0;
        off = 0;
    }
    const char* put(const char* s, std::size_t n) {
        for (;;) {
            if (bi >= blocks.size()) {
                blocks.emplace_back(new char[kStrBlockBytes]);
            }
            if (off + n + 1 <= kStrBlockBytes) {
                char* p = blocks[bi].get() + off;
                if (n != 0) {
                    std::memcpy(p, s, n);
                }
                p[n] = '\0';
                off += n + 1;
                return p;
            }
            ++bi;
            off = 0;
        }
    }
};

// 每线程区块解析竞技场：解压缓冲 + 字符串块 + palette 视图（全部跨区块复用）。
struct chunk_arena {
    std::uint8_t* nbt_buf = nullptr;
    std::size_t   nbt_cap = 0;
    std::size_t   nbt_len = 0;
    unsigned      small_reads = 0;
    str_arena     strs;
    std::vector<pal_view>      pal;
    std::vector<const char*>   pkeys;
    std::vector<const char*>   pvals;
    std::vector<std::size_t>   pal_key_off;
    std::vector<std::size_t>   pal_val_off;

    // 注册表 name -> block index 记忆（注册表进程内不可变）。
    struct reg_memo {
        char        name[64] = {0};
        std::size_t len = 0;
        std::int32_t idx = -1;
        bool        valid = false;
    } memo;

    chunk_arena() = default;
    chunk_arena(const chunk_arena&) = delete;
    chunk_arena& operator=(const chunk_arena&) = delete;
    ~chunk_arena() {
        if (nbt_buf != nullptr) {
            std::free(nbt_buf);
        }
    }

    // Lite 连续读取小区块后才归还大缓冲，避免大区块密集时逐次分配。
    // 在 Reader 与回调视图都结束后执行。失败路径也不长期保留超大缓冲。
    void finish_read(bool success) noexcept {
        constexpr std::size_t small = 256U * 1024U;
        if (nbt_cap <= 2 * small) return;
        if (success && nbt_len > small) {
            small_reads = 0;
            return;
        }
        if (success && ++small_reads < 8) return;
        std::free(nbt_buf);
        nbt_buf = nullptr;
        nbt_cap = nbt_len = 0;
        small_reads = 0;
    }

    // 当前解压过程只扩容，不移动已发布的方块段。
    bool ensure_nbt(std::size_t cap) {
        if (cap <= nbt_cap) {
            return true;
        }
        void* p = std::realloc(nbt_buf, cap);
        if (p == nullptr) {
            return false;
        }
        nbt_buf = static_cast<std::uint8_t*>(p);
        nbt_cap = cap;
        return true;
    }
};

chunk_arena& chunk_arena_tls() {
    static thread_local chunk_arena arena;
    return arena;
}

// 注册表查找（带线程内记忆：真实区块同一 palette 名会在每段重复出现）。
std::int32_t find_block_memo(chunk_arena& a, const char* name, std::size_t len) {
    if (a.memo.valid && a.memo.len == len && len < sizeof(a.memo.name) &&
        std::memcmp(a.memo.name, name, len) == 0) {
        return a.memo.idx;
    }
    char small[256];
    std::int32_t idx = -1;
    if (len < sizeof(small)) {
        if (len != 0) {
            std::memcpy(small, name, len);
        }
        small[len] = '\0';
        idx = mc_reg_find_block(small);
    } else {
        const std::string s(name, len);
        idx = mc_reg_find_block(s.c_str());
    }
    if (len < sizeof(a.memo.name)) {
        if (len != 0) {
            std::memcpy(a.memo.name, name, len);
        }
        a.memo.name[len] = '\0';
        a.memo.len = len;
        a.memo.idx = idx;
        a.memo.valid = true;
    }
    return idx;
}

// 流式解析错误分类（映射到与旧实现相同的错误文案）。
enum class nbt_walk : int {
    ok = 0,
    parse_fail = 1,           // -> "NBT parse failed"
    palette_missing_name = 2, // -> "palette entry missing Name"
    palette_too_large = 3,    // -> "palette too large"
};

// ---- 解压（写进每线程复用缓冲，流式 tinfl）----------------------------------
bool inflate_into(const std::uint8_t* src, std::size_t srcLen, std::uint32_t flags,
                  chunk_arena& a, std::string& err) {
    tinfl_decompressor dec;
    tinfl_init(&dec);
    if (!a.ensure_nbt(64 * 1024)) {
        err = "out of memory";
        return false;
    }
    std::size_t in_pos = 0;
    a.nbt_len = 0;
    for (;;) {
        if (a.nbt_len == a.nbt_cap) {
            if (!a.ensure_nbt(a.nbt_cap * 2)) {
                err = "out of memory";
                return false;
            }
        }
        std::size_t in_avail = srcLen - in_pos;
        std::size_t out_avail = a.nbt_cap - a.nbt_len;
        const tinfl_status st =
            tinfl_decompress(&dec, src + in_pos, &in_avail, a.nbt_buf, a.nbt_buf + a.nbt_len,
                             &out_avail, flags);
        in_pos += in_avail;
        a.nbt_len += out_avail;
        if (st == TINFL_STATUS_DONE) {
            return true;
        }
        if (st < 0) {
            err = "inflate failed";
            return false;
        }
        if (st == TINFL_STATUS_NEEDS_MORE_INPUT) {
            if (in_pos >= srcLen) {
                err = "inflate failed"; // 输入截断
                return false;
            }
            continue;
        }
        if (st == TINFL_STATUS_HAS_MORE_OUTPUT) {
            if (out_avail != 0) { // 正常：下一轮扩容
                continue;
            }
            err = "inflate failed";
            return false;
        }
        err = "inflate failed";
        return false;
    }
}

// comp: 1=gzip 2=zlib 3=none（与 decompress_chunk 同语义，输出写进竞技场）。
bool decompress_chunk_into(const std::uint8_t* src, std::size_t srcLen, std::uint8_t comp,
                           chunk_arena& a, std::string& err) {
    switch (comp) {
    case 3:
        if (!a.ensure_nbt(srcLen == 0 ? 1 : srcLen)) {
            err = "out of memory";
            return false;
        }
        if (srcLen != 0) {
            std::memcpy(a.nbt_buf, src, srcLen);
        }
        a.nbt_len = srcLen;
        return true;
    case 2:
        return inflate_into(src, srcLen, TINFL_FLAG_PARSE_ZLIB_HEADER, a, err);
    case 1: {
        // gzip 头解析统一委托 mc_nbt::gzip_body_offset（保留位接受、FEXTRA/FNAME/
        // FCOMMENT/FHCRC 边界一致）；deflate 体仍写进每线程竞技场（流式、零分配）。
        std::size_t body = 0;
        std::string gerr;
        if (!mc_nbt::gzip_body_offset(src, srcLen, body, gerr)) {
            err = std::move(gerr);
            return false;
        }
        return inflate_into(src + body, srcLen - body - 8U, 0, a, err);
    }
    default:
        err = "unsupported compression type";
        return false;
    }
}

// ---- 流式 NBT 定向扫描 ------------------------------------------------------
// 作用域守卫：临时 seek 去读某个子标签后，离开作用域恢复到原来的“父级继续扫描”位置。
struct reader_pos_guard {
    Reader& r;
    std::size_t pos;
    reader_pos_guard(Reader& reader, std::size_t p) : r(reader), pos(p) {}
    ~reader_pos_guard() { r.seek(pos); }
    reader_pos_guard(const reader_pos_guard&) = delete;
    reader_pos_guard& operator=(const reader_pos_guard&) = delete;
};

// root payload：定位 sections / Level（首个子项语义与 find_child 一致）。
struct root_scan {
    bool        has_sections = false;
    std::uint8_t sections_type = 0;
    std::size_t sections_payload = 0;
    bool        has_level = false;
    std::uint8_t level_type = 0;
    std::size_t level_payload = 0;
    bool        early_status = false;
};

bool walk_root(Reader& r, std::size_t& root_payload) {
    const std::uint8_t type = r.u8();
    if (!r.ok()) {
        return false;
    }
    const char* name = nullptr;
    std::size_t name_len = 0;
    if (!r.str_view(&name, name_len)) {
        return false;
    }
    if (type != TAG_COMPOUND) {
        return false; // 旧实现：root 不是 compound 也算失败
    }
    root_payload = r.pos();
    return true;
}

bool scan_root(Reader& r, root_scan& info, mc::chunkdata::Snapshot* extras = nullptr,
               std::size_t* time_offset = nullptr, bool structures_only = false) {
    bool have_time = false, have_entities = false;
    for (;;) {
        const std::uint8_t ct = r.u8();
        if (!r.ok()) {
            return false;
        }
        if (ct == 0) {
            return true;
        }
        char key[32];
        std::size_t klen = 0;
        r.key(key, sizeof(key), klen);
        if (!r.ok()) {
            return false;
        }
        const std::size_t off = r.pos();
        if (!info.has_sections && klen == 8 && std::memcmp(key, "sections", 8) == 0) {
            info.has_sections = true;
            info.sections_type = ct;
            info.sections_payload = off;
        } else if (!info.has_level && klen == 5 && std::memcmp(key, "Level", 5) == 0) {
            info.has_level = true;
            info.level_type = ct;
            info.level_payload = off;
        } else if (ct == TAG_STRING && klen == 6 && std::memcmp(key, "Status", 6) == 0) {
            const char* status = nullptr;
            std::size_t size = 0;
            if (!r.str_view(&status, size)) return false;
            const std::string_view name(status, size);
            info.early_status = name == "minecraft:biomes" || name == "minecraft:empty" ||
                name == "minecraft:structure_starts" || name == "minecraft:structure_references";
            continue;
        }
        // Capture chunk metadata in the existing root scan. Preserve the complete named
        // tag (including modified UTF-8) without allocating a second parsed tree.
        if (extras && klen == sizeof(mc::chunkdata::kTime) - 1 &&
            std::memcmp(key, mc::chunkdata::kTime, klen) == 0) {
            if (have_time || ct != TAG_LONG) extras->invalid_time = true;
            have_time = true;
            if (ct == TAG_LONG) {
                if (time_offset) *time_offset = off;
                const auto ticks = r.u64();
                if (!r.ok()) return false;
                if (ticks > static_cast<std::uint64_t>(INT64_MAX)) extras->invalid_time = true;
                else extras->inhabited = static_cast<std::int64_t>(ticks);
                continue;
            }
        }
        if (!skip_tag(r, ct, 0)) return false;
        if (!extras || time_offset) continue;
        const auto copy_document = [&](auto& bytes, bool& invalid) {
            const auto start = off - (3U + klen);
            if (bytes || ct != TAG_COMPOUND || r.pos() - start > mc::chunkdata::kMaxBytes) {
                invalid = true;
            } else if (!invalid) {
                bytes = std::make_shared<const mc::chunkdata::Bytes>(r.data() + start, r.data() + r.pos());
            }
        };
        if (!structures_only && klen == 14 && std::string_view(key, klen) == mc::gateways::kList) {
            const auto start = off - (3U + klen);
            if (have_entities || ct != TAG_LIST ||
                !mc::gateways::capture({r.data() + start, r.pos() - start}, *extras))
                extras->invalid_gateways = true;
            if (have_entities || ct != TAG_LIST ||
                !mc::spawners::capture({r.data() + start, r.pos() - start}, *extras))
                extras->invalid_spawners = true;
            if (have_entities || ct != TAG_LIST ||
                !mc::signs::capture({r.data() + start, r.pos() - start}, *extras))
                extras->invalid_signs = true;
            if (have_entities || ct != TAG_LIST ||
                !mc::beacons::capture({r.data() + start, r.pos() - start}, *extras))
                extras->invalid_beacons = true;
            have_entities = true;
        } else if (!structures_only && klen == sizeof(mc::chunkdata::kValues) - 1 &&
            std::memcmp(key, mc::chunkdata::kValues, klen) == 0) {
            copy_document(extras->values, extras->invalid_values);
        } else if (klen == sizeof(mc::structures::kRoot) - 1 &&
                   std::memcmp(key, mc::structures::kRoot, klen) == 0) {
            copy_document(extras->structures, extras->invalid_structures);
        }
    }
}

// section compound：定位首个 Y（整数语义）与首个 block_states。
struct section_scan {
    bool         has_y = false;
    std::int64_t y = 0;
    bool         has_bs = false;
    std::uint8_t bs_type = 0;
    std::size_t  bs_payload = 0;
};

bool scan_section(Reader& r, section_scan& out) {
    for (;;) {
        const std::uint8_t ct = r.u8();
        if (!r.ok()) {
            return false;
        }
        if (ct == 0) {
            return true;
        }
        char key[32];
        std::size_t klen = 0;
        r.key(key, sizeof(key), klen);
        if (!r.ok()) {
            return false;
        }
        const std::size_t off = r.pos();
        if (!out.has_y && klen == 1 && key[0] == 'Y') {
            out.has_y = true;
            // 复刻 Tag::inum 语义：只有 byte/short/int/long 有值，其余类型为 0。
            switch (ct) {
            case TAG_BYTE:
                out.y = static_cast<std::int8_t>(r.u8());
                break;
            case TAG_SHORT:
                out.y = static_cast<std::int16_t>(r.u16());
                break;
            case TAG_INT:
                out.y = static_cast<std::int32_t>(r.u32());
                break;
            case TAG_LONG:
                out.y = static_cast<std::int64_t>(r.u64());
                break;
            default:
                if (!skip_tag(r, ct, 0)) {
                    return false;
                }
                break;
            }
            if (!r.ok()) {
                return false;
            }
        } else if (!out.has_bs && klen == 12 && std::memcmp(key, "block_states", 12) == 0) {
            out.has_bs = true;
            out.bs_type = ct;
            out.bs_payload = off;
            if (!skip_tag(r, ct, 0)) {
                return false;
            }
        } else if (!skip_tag(r, ct, 0)) {
            return false;
        }
    }
}

// block_states compound：定位首个 palette / data（首个子项语义）。
struct bs_scan {
    bool         has_palette = false;
    std::uint8_t palette_type = 0;
    std::size_t  palette_payload = 0;
    bool         has_data = false;
    std::uint8_t data_type = 0;
    std::size_t  data_payload = 0;
};

bool scan_block_states(Reader& r, bs_scan& out) {
    for (;;) {
        const std::uint8_t ct = r.u8();
        if (!r.ok()) {
            return false;
        }
        if (ct == 0) {
            return true;
        }
        char key[32];
        std::size_t klen = 0;
        r.key(key, sizeof(key), klen);
        if (!r.ok()) {
            return false;
        }
        const std::size_t off = r.pos();
        if (!out.has_palette && klen == 7 && std::memcmp(key, "palette", 7) == 0) {
            out.has_palette = true;
            out.palette_type = ct;
            out.palette_payload = off;
        } else if (!out.has_data && klen == 4 && std::memcmp(key, "data", 4) == 0) {
            out.has_data = true;
            out.data_type = ct;
            out.data_payload = off;
        }
        if (!skip_tag(r, ct, 0)) {
            return false;
        }
    }
}

// palette list：把每项解析成 pal_view（名字/Properties 写进竞技场）。
nbt_walk parse_palette(Reader& r, chunk_arena& a, std::size_t& palette_count) {
    palette_count = 0;
    a.strs.reset();
    a.pal.clear();
    a.pkeys.clear();
    a.pvals.clear();
    a.pal_key_off.clear();
    a.pal_val_off.clear();

    const std::uint8_t et = r.u8();
    const std::int32_t count = static_cast<std::int32_t>(r.u32());
    if (!r.ok() || !sane_count(count)) {
        return nbt_walk::parse_fail;
    }
    if (count == 0) {
        return nbt_walk::ok; // palette->items.empty()：调用方 continue
    }
    if (count > 0xFFFF) {
        return nbt_walk::palette_too_large;
    }
    if (et != TAG_COMPOUND) {
        // 元素不是 compound -> 每项的 find_child("Name") 必为 nullptr -> palette_bad。
        for (std::int32_t i = 0; i < count; ++i) {
            if (!skip_tag(r, et, 0)) {
                return nbt_walk::parse_fail;
            }
        }
        return nbt_walk::palette_missing_name;
    }

    palette_count = static_cast<std::size_t>(count);
    a.pal.resize(palette_count);
    a.pal_key_off.resize(palette_count);
    a.pal_val_off.resize(palette_count);

    for (std::size_t pi = 0; pi < palette_count; ++pi) {
        bool has_name = false;
        std::uint8_t name_type = 0;
        std::size_t name_payload = 0;
        bool has_props = false;
        std::uint8_t props_type = 0;
        std::size_t props_payload = 0;
        for (;;) {
            const std::uint8_t ct = r.u8();
            if (!r.ok()) {
                return nbt_walk::parse_fail;
            }
            if (ct == 0) {
                break;
            }
            char key[32];
            std::size_t klen = 0;
            r.key(key, sizeof(key), klen);
            if (!r.ok()) {
                return nbt_walk::parse_fail;
            }
            const std::size_t off = r.pos();
            if (!has_name && klen == 4 && std::memcmp(key, "Name", 4) == 0) {
                has_name = true;
                name_type = ct;
                name_payload = off;
            } else if (!has_props && klen == 10 && std::memcmp(key, "Properties", 10) == 0) {
                has_props = true;
                props_type = ct;
                props_payload = off;
            }
            if (!skip_tag(r, ct, 0)) {
                return nbt_walk::parse_fail;
            }
        }
        const std::size_t entry_end = r.pos(); // 读完本项后，父列表继续扫描的位置
        if (!has_name || name_type != TAG_STRING) {
            return nbt_walk::palette_missing_name;
        }
        r.seek(name_payload);
        const char* name_bytes = nullptr;
        std::size_t name_len = 0;
        if (!r.str_view(&name_bytes, name_len)) {
            return nbt_walk::parse_fail;
        }
        if (name_len >= 10 && std::memcmp(name_bytes, "minecraft:", 10) == 0) {
            name_bytes += 10;
            name_len -= 10;
        }
        a.pal[pi].block_index = static_cast<std::uint32_t>(find_block_memo(a, name_bytes, name_len));
        if (a.pal[pi].block_index < 0U) {
            a.pal[pi].block_index = 0xFFFFFFFFU; // 名字未命中注册表
        }

        a.pal_key_off[pi] = a.pkeys.size();
        a.pal_val_off[pi] = a.pvals.size();
        if (has_props && props_type == TAG_COMPOUND) {
            r.seek(props_payload);
            for (;;) {
                const std::uint8_t ct = r.u8();
                if (!r.ok()) {
                    return nbt_walk::parse_fail;
                }
                if (ct == 0) {
                    break;
                }
                const char* pkey = nullptr;
                std::size_t pkey_len = 0;
                if (!r.str_view(&pkey, pkey_len)) {
                    return nbt_walk::parse_fail;
                }
                if (ct == TAG_STRING) {
                    const char* pval = nullptr;
                    std::size_t pval_len = 0;
                    if (!r.str_view(&pval, pval_len)) {
                        return nbt_walk::parse_fail;
                    }
                    a.pkeys.push_back(a.strs.put(pkey, pkey_len));
                    a.pvals.push_back(a.strs.put(pval, pval_len));
                } else if (!skip_tag(r, ct, 0)) {
                    return nbt_walk::parse_fail;
                }
            }
        }
        r.seek(entry_end); // 恢复父列表扫描位置（读 Name/Properties 时临时 seek 过）
    }

    // 填充指针视图（数组在解析期间只增不减，故此处取一次 data() 即可）。
    const char* const* pkeys = a.pkeys.empty() ? nullptr : a.pkeys.data();
    const char* const* pvals = a.pvals.empty() ? nullptr : a.pvals.data();
    const std::size_t key_total = a.pkeys.size();
    const std::size_t val_total = a.pvals.size();
    for (std::size_t pi = 0; pi < palette_count; ++pi) {
        const std::size_t kb = a.pal_key_off[pi];
        const std::size_t vb = a.pal_val_off[pi];
        const std::size_t ke = (pi + 1 < palette_count) ? a.pal_key_off[pi + 1] : key_total;
        const std::size_t ve = (pi + 1 < palette_count) ? a.pal_val_off[pi + 1] : val_total;
        if (kb < ke && pkeys != nullptr) {
            a.pal[pi].keys = pkeys + kb;
            a.pal[pi].n_props = static_cast<std::uint32_t>(ke - kb);
        } else {
            a.pal[pi].keys = nullptr;
            a.pal[pi].n_props = 0;
        }
        a.pal[pi].vals = (vb < ve && pvals != nullptr) ? pvals + vb : nullptr;
    }
    return nbt_walk::ok;
}

} // namespace

bool mc::anvil::put_inhabited_time(std::vector<std::uint8_t>& nbt, std::int64_t ticks) {
    if (ticks < 0) return false;
    Reader reader(nbt.data(), nbt.size());
    root_scan info;
    std::size_t root = 0, offset = 0;
    chunkdata::Snapshot field;
    if (!walk_root(reader, root) || !scan_root(reader, info, &field, &offset) ||
        field.invalid_time || reader.pos() != nbt.size()) return false;
    if (!offset) {
        constexpr auto length = sizeof(chunkdata::kTime) - 1;
        const auto end = nbt.size() - 1;
        offset = end + 3 + length;
        nbt.resize(offset + 9, 0);
        nbt[end] = TAG_LONG;
        nbt[end + 2] = static_cast<std::uint8_t>(length);
        std::memcpy(nbt.data() + end + 3, chunkdata::kTime, length);
    }
    for (int i = 0; i < 8; ++i) {
        nbt[offset + i] = static_cast<std::uint8_t>(ticks >> (56 - 8 * i));
    }
    return true;
}

mc::anvil::RegionFileLease mc::anvil::lease_region_file(const char* path) {
    auto view = region_cache_get(path, 0);
    // A zero-length file is unreadable for packet side data. Anvil's visitor
    // still reports its existing short-header error for the same file.
    if (view.bytes != nullptr && view.bytes->empty()) return {};
    return std::move(view.bytes);
}

const char* mc::anvil::inline_record(const std::vector<std::uint8_t>& file, std::size_t index,
                                     const std::uint8_t*& record, std::size_t& length) noexcept {
    record = nullptr;
    length = 0;
    if (file.size() < kHeaderBytes) return "file smaller than .mca header";
    if (index >= 1024U) return "invalid chunk index";
    const auto entry = read_be32(file.data() + index * 4U);
    if (entry == 0U) return nullptr;
    const auto sector_offset = entry >> 8;
    const auto sector_count = entry & 0xFFU;
    if (sector_offset < 2U || sector_count == 0U ||
        (static_cast<std::uint64_t>(sector_offset) + sector_count) * kSectorSize > file.size()) {
        return "invalid chunk sector allocation";
    }
    const auto offset = static_cast<std::size_t>(sector_offset) * kSectorSize;
    const auto size = read_be32(file.data() + offset);
    if (size == 0U) return "chunk payload length invalid";
    if (size > sector_count * kSectorSize - 4U) return "chunk payload out of range";
    record = file.data() + offset + 4U;
    length = size;
    return nullptr;
}

bool mc::anvil::region_file_version_at(const char* dir, int rx, int rz, RegionFileVersion& out) {
    out = {};
    if (!dir || !*dir) return true;
    std::string path(dir);
    if (path.back() != '/' && path.back() != '\\') path.push_back('/');
    char name[64];
    std::snprintf(name, sizeof(name), "r.%d.%d.mca", rx, rz);
    path += name;
    const auto stamp = stat_region_file(path.c_str());
    if (stamp.error || (stamp.exists && (!stamp.reusable || !cacheable_version(stamp.version)))) return false;
    out = stamp.version;
    return true;
}

std::shared_ptr<const mc::chunkdata::Bytes> mc::anvil::read_structure_record(
        const std::uint8_t* record, std::size_t length) {
    if (!record || length < 2) return {};
    std::vector<std::uint8_t> raw;
    std::string why;
    if (!mc_nbt::decompress_payload(record + 1, length - 1, record[0], raw, why)) return {};
    Reader reader(raw.data(), raw.size());
    root_scan info;
    std::size_t offset = 0;
    chunkdata::Snapshot extra;
    if (!walk_root(reader, offset) || !scan_root(reader, info, &extra, nullptr, true) ||
        extra.invalid_structures) return {};
    return extra.structures;
}

mc_nbt_tag* mc::anvil::parse_chunk_record(const std::uint8_t* record, std::size_t length) {
    if (!record || length == 0) return nullptr;
    std::vector<std::uint8_t> raw;
    std::string why;
    if (!mc_nbt::decompress_payload(record + 1, length - 1, record[0], raw, why)) return nullptr;
    return mc_nbt_parse(raw.data(), raw.size());
}

mc_nbt_tag* mc::anvil::parse_chunk_nbt(const std::vector<std::uint8_t>& file, int cx, int cz) {
    const auto index = static_cast<std::size_t>(cz & 31) * 32U + static_cast<std::size_t>(cx & 31);
    const std::uint8_t* record = nullptr;
    std::size_t length = 0;
    return inline_record(file, index, record, length) ? nullptr : parse_chunk_record(record, length);
}

mc::anvil::ChunkRecordSource mc::anvil::read_chunk_record_source(const char* path, int cx, int cz,
                                                               const RegionFileVersion* known) {
    auto view = region_cache_get(path, 0, true, known);
    ChunkRecordSource result{std::move(view.bytes), {}, view.oversized, view.error, {}, view.unchanged};
    if (result.oversized && !result.unchanged) {
        const auto index = static_cast<std::size_t>(cz & 31) * 32U + static_cast<std::size_t>(cx & 31);
        result.error = read_region_chunk_record(path, index, result.record, &result.version);
        result.cacheable = !result.error && view.cacheable_record && view.oversized_version == result.version;
    }
    return result;
}

void mc::anvil::invalidate_region_cache() {
    // 等待在途刷新完成，清空之后不得再发布失效前读取的镜像。
    std::lock_guard refresh(region_refresh_mutex());
    std::lock_guard guard(region_cache_mutex());
    region_cache().clear();
    auto& cache = records();
    ++cache.generation;
    cache.entries.clear();
    cache.bytes = 0;
}

int mc::anvil::visit_palette_chunk(const char* region_dir, int cx, int cz,
                                  PaletteVisitor visit, void* ctx, mc_anvil_stats* out,
                                  const flat::Preset* flat_preset, bool* can_finish_flat,
                                  std::uint64_t load_id, chunkdata::Snapshot* extras) {
    mc_anvil_stats local{};
    if (out == nullptr) out = &local;
    *out = mc_anvil_stats{};
    if (can_finish_flat != nullptr) *can_finish_flat = false;
    if (region_dir == nullptr || visit == nullptr) {
        set_error_msg(out, "invalid argument");
        return 1;
    }

    // region 文件路径：<dir>/r.<cx>.<cz>.mca
    std::string path(region_dir);
    if (!path.empty()) {
        const char last = path.back();
        if (last != '/' && last != '\\') {
            path.push_back('/');
        }
    }
    // cx/cz 为全局区块坐标：region = floor(cx/32)，局部坐标 = cx & 31。
    // （对负坐标，算术右移/按位与即得正确的 floor 除法与 0..31 余数。）
    const int region_x = cx >> 5;
    const int region_z = cz >> 5;
    char name[64];
    std::snprintf(name, sizeof(name), "r.%d.%d.mca", region_x, region_z);
    path += name;

    const std::size_t loc_index = static_cast<std::size_t>(cz & 31) * 32U +
                                  static_cast<std::size_t>(cx & 31);
    const region_cache_view cached = region_cache_get(path.c_str(), load_id, true);
    if (cached.error != nullptr) {
        set_error_msg(out, cached.error);
        return 1;
    }
    std::vector<std::uint8_t> record;
    const std::uint8_t* payload = nullptr;  // Includes the compression byte.
    std::size_t length = 0;
    mc::anvil::RegionFileLease compressed;
    if (cached.oversized) {
        std::uint64_t generation = 0;
        const bool cacheable = region_budget().lite && cached.cacheable_record;
        if (cacheable) {
            compressed = lookup_record(cached.oversized_version, loc_index, generation);
        }
        if (!compressed) {
            region_file_version actual{};
            if (const auto* error = read_region_chunk_record(path.c_str(), loc_index, record, &actual)) {
                set_error_msg(out, error);
                return 1;
            }
            if (record.empty()) return 0;
            if (cacheable && cached.oversized_version == actual) {
                compressed = remember_record(actual, loc_index, generation, record);
            }
        }
        const auto& bytes = compressed ? *compressed : record;
        payload = bytes.data();
        length = bytes.size();
    } else {
        if (!cached.bytes) return 0;
        if (const auto* error = inline_record(*cached.bytes, loc_index, payload, length)) {
            set_error_msg(out, error);
            return 1;
        }
        if (!payload) return 0;
    }

    // 回调内嵌套读取时隔离临时缓冲，避免覆盖或释放外层仍在使用的视图。
    static thread_local bool in_use = false;
    std::unique_ptr<chunk_arena> nested;
    if (in_use) nested = std::make_unique<chunk_arena>();
    chunk_arena& arena = nested ? *nested : chunk_arena_tls();
    struct ArenaRead {
        chunk_arena& arena;
        bool outermost;
        bool success = false;
        ~ArenaRead() {
            if (!outermost) return;
            if (region_budget().lite) arena.finish_read(success);
            in_use = false;
        }
    } read_scope{arena, !nested};
    in_use = true;
    std::string derr;
    if (!decompress_chunk_into(payload + 1U, length - 1U, payload[0], arena, derr)) {
        set_error_msg(out, derr.empty() ? "decompress failed" : derr.c_str());
        return 1;
    }

    // root -> sections（优先 root.sections，兼容 Level.sections）。
    Reader r(arena.nbt_buf, arena.nbt_len);
    std::size_t root_payload = 0;
    if (!walk_root(r, root_payload)) {
        set_error_msg(out, "NBT parse failed");
        return 1;
    }
    root_scan root_info;
    r.seek(root_payload);
    if (!scan_root(r, root_info, extras)) {
        set_error_msg(out, "NBT parse failed");
        return 1;
    }
    ++out->chunks_total;

    if (flat_preset != nullptr && flat_preset->data_version != 0 && can_finish_flat != nullptr) {
        // Read the whole tree only for early candidates. Normal terrain keeps the
        // allocation-free streaming decoder.
        reader_pos_guard restore(r, r.pos());
        if (root_info.early_status) {
            std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)> root(
                mc_nbt_parse(arena.nbt_buf, arena.nbt_len), &mc_nbt_free);
            *can_finish_flat = flat::can_complete(root.get(), cx, cz, *flat_preset);
        }
    }

    bool have_sections = false;
    std::uint8_t sections_type = 0;
    std::size_t sections_payload = 0;
    if (root_info.has_sections) {
        have_sections = true;
        sections_type = root_info.sections_type;
        sections_payload = root_info.sections_payload;
    } else if (root_info.has_level && root_info.level_type == TAG_COMPOUND) {
        root_scan level_info; // 复用同一扫描器找 Level.sections
        r.seek(root_info.level_payload);
        if (!scan_root(r, level_info)) {
            set_error_msg(out, "NBT parse failed");
            return 1;
        }
        if (level_info.has_sections) {
            have_sections = true;
            sections_type = level_info.sections_type;
            sections_payload = level_info.sections_payload;
        }
    }
    if (!have_sections || sections_type != TAG_LIST) {
        set_error_msg(out, "chunk missing sections list");
        return 1;
    }

    r.seek(sections_payload);
    const std::uint8_t sec_et = r.u8();
    const std::int32_t sec_count = static_cast<std::int32_t>(r.u32());
    if (!r.ok() || !sane_count(sec_count) || (sec_et == 0 && sec_count != 0)) {
        set_error_msg(out, "NBT parse failed");
        return 1;
    }

    const int base_x = cx * 16;
    const int base_z = cz * 16;

    for (std::int32_t si = 0; si < sec_count; ++si) {
        if (sec_et != TAG_COMPOUND) {
            if (!skip_tag(r, sec_et, 0)) {
                set_error_msg(out, "NBT parse failed");
                return 1;
            }
            continue; // 与旧实现一致：非 compound 的 section 直接跳过
        }
        section_scan sec;
        if (!scan_section(r, sec)) {
            set_error_msg(out, "NBT parse failed");
            return 1;
        }
        // 之后会临时 seek 去读 block_states/palette/data；本守卫保证本轮结束时
        // 回到 section compound 之后，父列表的扫描位置不被破坏。
        const reader_pos_guard sec_restore(r, r.pos());
        if (!sec.has_y || !sec.has_bs || sec.bs_type != TAG_COMPOUND) {
            continue; // 无方块数据的 section（如仅生物群系/光照）
        }
        const int section_y = static_cast<int>(sec.y);

        bs_scan bs;
        r.seek(sec.bs_payload);
        if (!scan_block_states(r, bs)) {
            set_error_msg(out, "NBT parse failed");
            return 1;
        }
        if (!bs.has_palette || bs.palette_type != TAG_LIST) {
            continue;
        }

        std::size_t palette_count = 0;
        r.seek(bs.palette_payload);
        const nbt_walk pal_rc = parse_palette(r, arena, palette_count);
        if (pal_rc != nbt_walk::ok) {
            if (pal_rc == nbt_walk::palette_too_large) {
                set_error_msg(out, "palette too large");
            } else if (pal_rc == nbt_walk::palette_missing_name) {
                set_error_msg(out, "palette entry missing Name");
            } else {
                set_error_msg(out, "NBT parse failed");
            }
            return 1;
        }
        if (palette_count == 0) {
            continue; // palette 空列表：与旧实现一致地跳过
        }

        ++out->sections;
        out->blocks += kBlocksPerSection;

        // data（可选）：long_array 直接指向解压缓冲，不拷贝。
        bool has_data = false;
        const std::uint8_t* data_base = nullptr;
        std::size_t data_count = 0;
        if (bs.has_data && bs.data_type == TAG_LONG_ARRAY) {
            r.seek(bs.data_payload);
            const std::int32_t n = static_cast<std::int32_t>(r.u32());
            if (!r.ok() || !sane_count(n)) {
                set_error_msg(out, "NBT parse failed");
                return 1;
            }
            data_count = static_cast<std::size_t>(n);
            data_base = r.data() + r.pos();
            r.skip(data_count * 8U);
            if (!r.ok()) {
                set_error_msg(out, "NBT parse failed");
                return 1;
            }
            has_data = true;
        }

        const std::uint32_t bits = ceil_log2_bits(palette_count);
        const std::uint32_t per_long = 64U / bits;
        const std::uint64_t mask = (std::uint64_t{1} << bits) - 1U;
        auto& pal = arena.pal;

        auto value_at = [&](std::size_t idx) -> std::size_t {
            if (!has_data) {
                return 0; // 单 palette：整段 palette[0]
            }
            const std::size_t word_idx = idx / per_long;
            if (word_idx >= data_count) {
                return 0;
            }
            const std::uint64_t word = read_be64(data_base + word_idx * 8U);
            const std::uint32_t shift = static_cast<std::uint32_t>((idx % per_long) * bits);
            return static_cast<std::size_t>((word >> shift) & mask);
        };

        const int base_y = (section_y + 4) * 16;

        // 快速通道（第12轮，algoA 修复）：`palette` 只有 1 项且该项是 air 时，
        // 整段 4096 格**必为 air**，无需逐格回调。调用方在装载前已清零目标区（air），
        // 故跳过与逐格写 air 完全等价；`out->sections/blocks` 已在上方累加，统计不变。
        // fixture 实测 99.3% 的 section 属于这一情形（5,364/5,400）。
        if (palette_count == 1 && pal[0].block_index != 0xFFFFFFFFU &&
            is_air_block(pal[0].block_index)) {
            continue;
        }

        for (std::size_t ly = 0; ly < 16; ++ly) {
            for (std::size_t lz2 = 0; lz2 < 16; ++lz2) {
                for (std::size_t lx2 = 0; lx2 < 16; ++lx2) {
                    // 段内索引 (y*16 + z)*16 + x。
                    const std::size_t idx = (ly * 16U + lz2) * 16U + lx2;
                    const std::size_t v = value_at(idx);
                    const std::size_t pv = (v < palette_count) ? v : 0U;
                    visit(ctx,
                          base_x + static_cast<int>(lx2),
                          base_y + static_cast<int>(ly),
                          base_z + static_cast<int>(lz2),
                          pal[pv]);
                }
            }
        }
    }
    read_scope.success = true;
    ++out->chunks_read;
    return 0;
}

int mc::anvil::visit_chunk(const char* region_dir, int cx, int cz,
                          BlockVisitor visit, void* ctx, mc_anvil_stats* out,
                          const flat::Preset* flat_preset, bool* can_finish_flat) {
    // 保留原始逐格属性接口，包括空回调时的错误处理和回调顺序。
    struct Adapter { BlockVisitor fn; void* user; } adapter{visit, ctx};
    const PaletteVisitor forward = [](void* data, int x, int y, int z, PaletteEntry& entry) {
        const auto& a = *static_cast<Adapter*>(data);
        a.fn(a.user, x, y, z, entry.block_index, entry.keys, entry.vals, entry.n_props);
    };
    return visit_palette_chunk(region_dir, cx, cz, visit ? forward : nullptr, &adapter,
                               out, flat_preset, can_finish_flat);
}

extern "C" int anvil_visit_chunk(const char* region_dir, int cx, int cz,
                                 mc::anvil::BlockVisitor visit, void* ctx, mc_anvil_stats* out) {
    return mc::anvil::visit_chunk(region_dir, cx, cz, visit, ctx, out, nullptr, nullptr);
}
