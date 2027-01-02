// ============================================================================
//  完整世界写回（worldsave）实现 —— 规格见 worldsave.h
//
//  模块自包含：自带完整 12 类型 NBT 读写树（level.dat 需要写 Long/Byte，而
//  bridge/nbt.h 的公共构造 API 没有），region 镜像 / 原子写 / gzip / zlib /
//  脏集合刷盘 / level.dat 安全写回全部在本文件内实现。
//
//  只读调用 bridge 的冻结接口：
//    store.h     —— store 源目录/装载范围/section 指针/has_chunk
//    registry/*  —— stateId -> palette 项（block 名 + Properties）
//    leveldat.h  —— 本模块不调用其解析（写回需要可修改树，见上），仅保留依赖说明
// ============================================================================
#include "worldsave.h"
#include "world_values.h"
#include "save_file.h"
#include "classic_754.h"
#include "worldgen.h"
#include "biome_palette.h"
#include "../bridge/biome_overrides.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cctype>
#include <charconv>
#include <cstdarg>
#include <cstddef>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <map>
#include <memory>
#include <mutex>
#include <new>
#include <tuple>
#include <set>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#ifdef _WIN32
#include <io.h>
#include <share.h>
#include <windows.h>
#else
#include <sys/file.h>
#include <unistd.h>
#endif

#include "anvil.h"
#include "../bridge/modblocks.h"
#include "blockentity.h"
#include "leveldat.h"
#include "light.h"
#include "nbt.h"
#include "play_state.h"

#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "store.h"
#include "chunk_extras.h"
#include "end_gateway.h"
#include "blaze_spawner.h"
#include "beacon.h"
#include "sign_text.h"
#include "structure_starts.h"

namespace {

// ---------------------------------------------------------------- 基础常量
constexpr std::size_t kSlotCount     = MC_WS_SLOTS_PER_REGION;
constexpr std::size_t kSectorBytes   = MC_WS_SECTOR_BYTES;
constexpr std::size_t kHeaderBytes   = MC_WS_HEADER_BYTES;
constexpr std::size_t kTimestampOff  = kSlotCount * 4U;   // 4096
constexpr int         kSections      = MC_WS_SECTIONS;
constexpr int         kMinSectionY   = -4;                // store 段 0 == 存档 sectionY -4
constexpr std::size_t kBlocksPerSec  = MC_WS_BLOCKS_PER_SECTION;
constexpr std::uint32_t kMaxProps    = 16;                // 与 regstate kReverseMaxProps 一致

// ---------------------------------------------------------------- 小工具
int ws_fail(mc_ws_stats* out, int code, const char* fmt, ...) {
    if (out != nullptr) {
        out->code = code;
        va_list ap;
        va_start(ap, fmt);
        std::vsnprintf(out->error, sizeof(out->error), fmt, ap);
        va_end(ap);
    }
    return code;
}

std::uint32_t be32(const std::uint8_t* p) {
    return (static_cast<std::uint32_t>(p[0]) << 24) |
           (static_cast<std::uint32_t>(p[1]) << 16) |
           (static_cast<std::uint32_t>(p[2]) << 8) |
           static_cast<std::uint32_t>(p[3]);
}

void put_be32(std::uint8_t* p, std::uint32_t v) {
    p[0] = static_cast<std::uint8_t>(v >> 24);
    p[1] = static_cast<std::uint8_t>(v >> 16);
    p[2] = static_cast<std::uint8_t>(v >> 8);
    p[3] = static_cast<std::uint8_t>(v);
}

std::int64_t now_unix() {
    return static_cast<std::int64_t>(std::time(nullptr));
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

int region_of(int chunk_coord) {
    return chunk_coord >> 5;  // floor 除法（负数正确：-1 >> 5 == -1）
}

int slot_of(int cx, int cz) {
    return ((cz & 31) * 32) + (cx & 31);
}

bool coord_valid(int cx, int cz) {
    return cx >= -MC_WS_MAX_CHUNK_COORD && cx <= MC_WS_MAX_CHUNK_COORD &&
           cz >= -MC_WS_MAX_CHUNK_COORD && cz <= MC_WS_MAX_CHUNK_COORD;
}

// 与 regionwrite 相同的冻结 fixture 保护：路径含 world-20261209（大小写不敏感）拒绝。
bool path_is_fixture(const char* path) {
    if (path == nullptr) {
        return false;
    }
    std::string lowered(path);
    for (char& ch : lowered) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
        if (ch == '\\') {
            ch = '/';
        }
    }
    return lowered.find("world-20261209") != std::string::npos;
}

bool compression_valid(int compression) {
    return compression == MC_WS_COMPRESS_GZIP || compression == MC_WS_COMPRESS_ZLIB ||
           compression == MC_WS_COMPRESS_NONE;
}

int check_store_writeable(mc_chunk_store* s, mc_ws_stats* out) {
    const std::uint64_t bad = mc_store_palette_unresolved(s);
    if (bad > 0) {
        return ws_fail(out, MC_WS_ERR_DATA,
                       "refusing to write back: %llu unresolved palette entr%s "
                       "(would silently turn unknown blocks into air)",
                       static_cast<unsigned long long>(bad), bad == 1 ? "y" : "ies");
    }
    return MC_WS_OK;
}

bool read_whole_file(const std::string& path, std::vector<std::uint8_t>& out,
                     bool& exists, std::string& err) {
    out.clear();
    exists = false;
    std::error_code ec;
    if (!std::filesystem::exists(std::filesystem::path(path), ec)) {
        if (!ec) return true;
        err = "cannot stat region file: " + path;
        return false;
    }
    exists = true;
    std::FILE* fp = std::fopen(path.c_str(), "rb");
    if (fp == nullptr) {
        err = "cannot open for reading: " + path;
        return false;
    }
    if (std::fseek(fp, 0, SEEK_END) != 0) {
        std::fclose(fp);
        err = "seek failed: " + path;
        return false;
    }
    const long sz = std::ftell(fp);
    if (sz < 0) {
        std::fclose(fp);
        err = "tell failed: " + path;
        return false;
    }
    std::rewind(fp);
    out.resize(static_cast<std::size_t>(sz));
    if (!out.empty()) {
        const std::size_t got = std::fread(out.data(), 1, out.size(), fp);
        if (got != out.size()) {
            std::fclose(fp);
            err = "short read: " + path;
            return false;
        }
    }
    std::fclose(fp);
    return true;
}

#ifdef _WIN32
// Replace the directory entry without invalidating readers that opened the old
// file with FILE_SHARE_DELETE. Fall back on systems without extended rename.
std::error_code replace_saved_file(const std::filesystem::path& tmp,
                                  const std::filesystem::path& target) {
    std::error_code ec;
    auto absolute = std::filesystem::absolute(target, ec);
    if (ec) return ec;
    absolute.make_preferred();
    const auto& name = absolute.native();
    constexpr DWORD kReplaceExisting = 0x1;
    constexpr DWORD kPosixSemantics = 0x2;
    struct RenameInfo {
        DWORD flags;
        HANDLE root;
        DWORD filename_bytes;
        wchar_t filename[1];
    };
    constexpr auto offset = offsetof(RenameInfo, filename);
    const auto name_bytes = name.size() * sizeof(wchar_t);
    if (name_bytes > MAXDWORD - sizeof(RenameInfo) - sizeof(wchar_t)) {
        return std::make_error_code(std::errc::filename_too_long);
    }
    const RenameInfo info{kReplaceExisting | kPosixSemantics, nullptr,
                          static_cast<DWORD>(name_bytes), {}};
    std::vector<std::uint8_t> buffer(std::max(sizeof(RenameInfo), offset + name_bytes + sizeof(wchar_t)));
    std::memcpy(buffer.data(), &info, offset);
    std::memcpy(buffer.data() + offset, name.data(), name_bytes);
    const HANDLE handle = CreateFileW(tmp.c_str(), DELETE, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                                      nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (handle == INVALID_HANDLE_VALUE) {
        return {static_cast<int>(GetLastError()), std::system_category()};
    }
    const BOOL ok = SetFileInformationByHandle(handle, FileRenameInfoEx, buffer.data(),
                                               static_cast<DWORD>(buffer.size()));
    const DWORD error = ok ? ERROR_SUCCESS : GetLastError();
    CloseHandle(handle);
    if (ok) return {};
    if (error != ERROR_INVALID_PARAMETER && error != ERROR_NOT_SUPPORTED &&
        error != ERROR_INVALID_FUNCTION && error != ERROR_CALL_NOT_IMPLEMENTED) {
        return {static_cast<int>(error), std::system_category()};
    }
    std::filesystem::rename(tmp, target, ec);
    return ec;
}
#endif

// 原子落盘：<path>.tmp 写完 + fsync -> rename 覆盖。失败时删 tmp、保留原文件。
bool write_whole_file_atomic(const std::string& path, const std::vector<std::uint8_t>& data,
                             std::string& err) {
    const std::filesystem::path target(path);
    if (target.has_parent_path()) {
        std::error_code ec;
        std::filesystem::create_directories(target.parent_path(), ec);
        if (ec && !std::filesystem::is_directory(target.parent_path(), ec)) {
            err = "cannot create parent directory for: " + path;
            return false;
        }
    }
    const std::string tmp = path + ".tmp";
    std::FILE* fp = std::fopen(tmp.c_str(), "wb");
    if (fp == nullptr) {
        err = "cannot open temp file for writing: " + tmp;
        return false;
    }
    bool ok = true;
    if (!data.empty()) {
        const std::size_t wrote = std::fwrite(data.data(), 1, data.size(), fp);
        if (wrote != data.size()) {
            ok = false;
        }
    }
    if (ok && std::fflush(fp) != 0) {
        ok = false;
    }
    if (ok) {
#ifdef _WIN32
        if (_commit(_fileno(fp)) != 0) {
            ok = false;
        }
#else
        if (fsync(fileno(fp)) != 0) {
            ok = false;
        }
#endif
    }
    if (std::fclose(fp) != 0) {
        ok = false;
    }
    if (!ok) {
        std::remove(tmp.c_str());
        err = "write/flush/sync failed: " + tmp;
        return false;
    }
    std::error_code ec;
#ifdef _WIN32
    ec = replace_saved_file(std::filesystem::path(tmp), target);
#else
    std::filesystem::rename(tmp, target, ec);
#endif
    if (ec) {
        std::remove(tmp.c_str());
        err = "rename failed: " + tmp + " -> " + path + ": " + ec.message();
        return false;
    }
    return true;
}

// ---------------------------------------------------------------- NBT 辅助
//  本模块不再自带 NBT 读写树：解析 / 序列化 / 构造 / 查找 / 改写全部委托
//  bridge/nbt.{h,cpp}（唯一权威实现）。历史上 worldsave 自带的 WNode 12 类型树
//  是同一 wire 格式的第二套实现，已与权威分叉（深度上限 256 vs 512、gzip 保留位
//  拒绝 vs 接受、空 List 的元素类型被改写为 END 等）。现在只剩下面几行薄封装，
//  保持既有调用点写法与错误语义；树的全部语义由 nbt.cpp 决定。

// 旧调用点的 kind 常量：与权威 nbt.h 的 MC_NBT_* 同值（别名，不是第二套定义）。
enum : std::uint8_t {
    W_END = MC_NBT_END, W_BYTE = MC_NBT_BYTE, W_SHORT = MC_NBT_SHORT,
    W_INT = MC_NBT_INT, W_LONG = MC_NBT_LONG, W_FLOAT = MC_NBT_FLOAT,
    W_DOUBLE = MC_NBT_DOUBLE, W_BYTE_ARRAY = MC_NBT_BYTE_ARRAY,
    W_STRING = MC_NBT_STRING, W_LIST = MC_NBT_LIST, W_COMPOUND = MC_NBT_COMPOUND,
    W_INT_ARRAY = MC_NBT_INT_ARRAY, W_LONG_ARRAY = MC_NBT_LONG_ARRAY
};

// 所有权守卫：局部构建中的树；成功时 release() 把所有权交给父树/调用方。
struct TagOwner {
    mc_nbt_tag* t = nullptr;
    TagOwner() = default;
    explicit TagOwner(mc_nbt_tag* p) : t(p) {}
    TagOwner(const TagOwner&) = delete;
    TagOwner& operator=(const TagOwner&) = delete;
    ~TagOwner() {
        if (t != nullptr) {
            mc_nbt_free(t);
        }
    }
    mc_nbt_tag* release() {
        mc_nbt_tag* p = t;
        t = nullptr;
        return p;
    }
};

// 取整数标量（Byte/Short/Int/Long）；其它类型返回 false。
bool w_get_i64(const mc_nbt_tag* node, std::int64_t& out) {
    if (node == nullptr) {
        return false;
    }
    const int type = mc_nbt_type(node);
    if (type != MC_NBT_BYTE && type != MC_NBT_SHORT && type != MC_NBT_INT &&
        type != MC_NBT_LONG) {
        return false;
    }
    out = mc_nbt_get_int(node, 0);
    return true;
}

// 写已有整数节点（保持类型；越界/非整数失败）。
bool w_set_i64(mc_nbt_tag* node, std::int64_t v) {
    return mc_nbt_set_int(node, v) != 0;
}

// 追加子项：失败释放 child 并返回 false（与旧值语义 w_add 一致）。
bool w_add(mc_nbt_tag* parent, mc_nbt_tag* child) {
    if (parent == nullptr || child == nullptr) {
        mc_nbt_free(child);
        return false;
    }
    if (!mc_nbt_append(parent, child)) {
        mc_nbt_free(child);
        return false;
    }
    return true;
}

// 同名替换/追加：失败释放 child 并返回 false。
bool w_set_child(mc_nbt_tag* parent, mc_nbt_tag* child) {
    if (parent == nullptr || child == nullptr) {
        mc_nbt_free(child);
        return false;
    }
    if (!mc_nbt_set(parent, child)) {
        mc_nbt_free(child);
        return false;
    }
    return true;
}

bool w_remove(mc_nbt_tag* parent, const char* name) {
    return mc_nbt_remove(parent, name) != 0;
}

mc_nbt_tag* w_find(mc_nbt_tag* parent, const char* name) {
    return mc_nbt_find(parent, name);
}

std::size_t w_count(const mc_nbt_tag* node) {
    return mc_nbt_count(node);
}

bool w_serialize(const mc_nbt_tag* root, std::vector<std::uint8_t>& out) {
    return mc_nbt::serialize_to(root, out);
}

// 解析根：失败返回 nullptr 并写 err（根必须是 Compound —— 与权威一致）。
mc_nbt_tag* w_parse_root(const std::uint8_t* buf, std::size_t len, std::string& err) {
    mc_nbt_tag* root = mc_nbt_parse(buf, len);
    if (root == nullptr) {
        err = "NBT: parse failed（不是合法 NBT 树或根不是 Compound）";
    }
    return root;
}

// ---------------------------------------------------------------- 压缩/解压
//  唯一实现同样在 bridge/nbt.cpp（mc_nbt::gzip_*/zlib_*）：gzip 保留位接受、
//  gzip CRC32/ISIZE 自校验、zlib Adler32 由 miniz 校验。这里只是薄封装。
bool zlib_compress(const std::vector<std::uint8_t>& in, std::vector<std::uint8_t>& out) {
    std::string err;
    return mc_nbt::zlib_compress(in, out, err);
}

bool gzip_compress(const std::vector<std::uint8_t>& in, std::vector<std::uint8_t>& out) {
    std::string err;
    return mc_nbt::gzip_compress(in, out, err);
}

bool gzip_decompress(const std::uint8_t* src, std::size_t n,
                     std::vector<std::uint8_t>& out, std::string& err) {
    return mc_nbt::gzip_decompress(src, n, out, err);
}

// ---------------------------------------------------------------- chunk 压缩
// 输出 4B BE 载荷长 + 1B 压缩类型 + 载荷，sector 对齐补零。
bool build_region_payload(const std::uint8_t* nbt, std::size_t nbt_len, int compression,
                          std::vector<std::uint8_t>& payload, std::string& err) {
    if (nbt == nullptr || nbt_len == 0) {
        err = "empty chunk NBT";
        return false;
    }
    std::vector<std::uint8_t> raw(nbt, nbt + nbt_len);
    std::vector<std::uint8_t> compressed;
    std::uint8_t comp_byte = 0;
    switch (compression) {
    case MC_WS_COMPRESS_GZIP:
        if (!gzip_compress(raw, compressed)) {
            err = "gzip compress failed";
            return false;
        }
        comp_byte = 1;
        break;
    case MC_WS_COMPRESS_ZLIB:
        if (!zlib_compress(raw, compressed)) {
            err = "zlib compress failed";
            return false;
        }
        comp_byte = 2;
        break;
    case MC_WS_COMPRESS_NONE:
        compressed = std::move(raw);
        comp_byte = 3;
        break;
    default:
        err = "invalid compression type (1=gzip 2=zlib 3=none)";
        return false;
    }
    const std::uint64_t total = 5U + static_cast<std::uint64_t>(compressed.size());
    if (total > MC_WS_MAX_CHUNK_BYTES) {
        char msg[192];
        std::snprintf(msg, sizeof(msg),
                      "chunk payload %llu bytes exceeds 1 MiB limit (%u bytes / 255 sectors)",
                      static_cast<unsigned long long>(total),
                      static_cast<unsigned>(MC_WS_MAX_CHUNK_BYTES));
        err = msg;
        return false;
    }
    const std::size_t sectors =
        (static_cast<std::size_t>(total) + kSectorBytes - 1U) / kSectorBytes;
    if (sectors == 0 || sectors > MC_WS_SECTORS_PER_SLOT_MAX) {
        err = "chunk payload sector count out of range (max 255)";
        return false;
    }
    payload.assign(sectors * kSectorBytes, 0U);
    put_be32(payload.data(), static_cast<std::uint32_t>(1U + compressed.size()));
    payload[4] = comp_byte;
    std::memcpy(payload.data() + 5, compressed.data(), compressed.size());
    return true;
}

int decompress_region_payload(const std::uint8_t* src, std::size_t src_len,
                              std::uint8_t comp, std::vector<std::uint8_t>& out,
                              std::string& err) {
    if (src == nullptr) {
        err = "empty chunk payload";
        return MC_WS_ERR_CORRUPT;
    }
    if (!mc_nbt::decompress_payload(src, src_len, comp, out, err)) {
        return MC_WS_ERR_CORRUPT;
    }
    return MC_WS_OK;
}

// ---------------------------------------------------------------- palette
// stateId -> palette 项（Compound{Name, Optional Properties}）。不可表示的 state 明确失败，
// 绝不静默写成 air（与 bridge/regionwrite 的 R13 语义一致）。
bool make_palette_entry(std::uint32_t state, mc_nbt_tag** out, std::string& err) {
    *out = nullptr;
    if (state >= mc_reg_state_count()) {
        char msg[160];
        std::snprintf(msg, sizeof(msg),
                      "stateId %u not representable (registry states=%u): refuse to "
                      "silently write air",
                      state, mc_reg_state_count());
        err = msg;
        return false;
    }
    TagOwner entry(mc_nbt_new_compound(nullptr));
    if (entry.t == nullptr) {
        err = "out of memory building palette entry";
        return false;
    }
    const std::uint32_t block_index = mc_reg_block_of_state_exact(state);
    const char* raw_name = mc_reg_block_name(block_index);
    std::string full_name = "minecraft:";
    full_name.append(raw_name != nullptr && raw_name[0] != '\0' ? raw_name : "air");
    if (!w_add(entry.t, mc_nbt_new_string("Name", full_name.c_str()))) {
        err = "out of memory building palette entry";
        return false;
    }
    const char* keys[kMaxProps] = {nullptr};
    const char* vals[kMaxProps] = {nullptr};
    const std::uint32_t n_props = mc_reg_state_props(state, keys, vals, kMaxProps);
    if (n_props > 0) {
        TagOwner props(mc_nbt_new_compound("Properties"));
        if (props.t == nullptr) {
            err = "out of memory building palette properties";
            return false;
        }
        for (std::uint32_t i = 0; i < n_props; ++i) {
            if (keys[i] == nullptr || vals[i] == nullptr) {
                continue;
            }
            if (!w_add(props.t, mc_nbt_new_string(keys[i], vals[i]))) {
                err = "out of memory building palette properties";
                return false;
            }
        }
        if (!w_add(entry.t, props.release())) {
            err = "out of memory building palette entry";
            return false;
        }
    }
    *out = entry.release();
    return true;
}

std::uint32_t ceil_log2_bits(std::size_t palette_count) {
    std::uint32_t bits = 4;
    std::uint64_t cap = std::uint64_t{1} << bits;
    while (cap < static_cast<std::uint64_t>(palette_count)) {
        ++bits;
        cap <<= 1;
    }
    return bits;
}

// 用 store 的 4096 个 state 重算 section 的 block_states。
// st == nullptr 表示整段全 air。create_if_air：新生成区块时为空段也写 air palette
// （既有区块的重写保持原语义：原本无 block_states 且 store 全 air -> 不创建）。
int fill_block_states(mc_nbt_tag* section, const std::uint16_t* st, bool create_if_air,
                      bool* replaced, std::string& err) {
    *replaced = false;
    if (section == nullptr) {
        err = "section is null";
        return MC_WS_ERR_DATA;
    }
    bool all_air = (st == nullptr);
    if (!all_air) {
        for (std::size_t i = 0; i < kBlocksPerSec; ++i) {
            if (st[i] != 0U) {
                all_air = false;
                break;
            }
        }
    }
    mc_nbt_tag* block_states = w_find(section, "block_states");
    if (block_states == nullptr) {
        if (all_air && !create_if_air) {
            return MC_WS_OK;  // 无 block_states + 全 air：语义相同，保持原样
        }
        TagOwner bs(mc_nbt_new_compound("block_states"));
        if (bs.t == nullptr) {
            err = "cannot add block_states compound";
            return MC_WS_ERR_DATA;
        }
        if (!w_add(section, bs.release())) {
            err = "cannot add block_states compound";
            return MC_WS_ERR_DATA;
        }
        block_states = w_find(section, "block_states");
    }
    if (block_states == nullptr || mc_nbt_type(block_states) != MC_NBT_COMPOUND) {
        return MC_WS_OK;  // 结构异常：保持原样（不静默改写）
    }

    std::vector<std::uint32_t> palette_states;
    std::vector<std::uint32_t> indices;
    if (all_air) {
        palette_states.push_back(0U);
    } else {
        indices.assign(kBlocksPerSec, 0U);
        std::unordered_map<std::uint32_t, std::uint32_t> seen;
        seen.reserve(128);
        palette_states.reserve(64);
        for (std::size_t i = 0; i < kBlocksPerSec; ++i) {
            std::uint32_t state = st[i];
            if (state >= mc_reg_state_count()) {
                char msg[160];
                std::snprintf(msg, sizeof(msg),
                              "block stateId %u at cell %zu not representable "
                              "(registry states=%u)",
                              state, i, mc_reg_state_count());
                err = msg;
                return MC_WS_ERR_DATA;
            }
            const auto it = seen.find(state);
            if (it != seen.end()) {
                indices[i] = it->second;
                continue;
            }
            const std::uint32_t pi = static_cast<std::uint32_t>(palette_states.size());
            palette_states.push_back(state);
            seen.emplace(state, pi);
            indices[i] = pi;
        }
    }

    TagOwner palette(mc_nbt_new_list("palette", MC_NBT_COMPOUND));
    if (palette.t == nullptr) {
        err = "cannot build palette";
        return MC_WS_ERR_DATA;
    }
    for (std::size_t pi = 0; pi < palette_states.size(); ++pi) {
        mc_nbt_tag* entry = nullptr;
        if (!make_palette_entry(palette_states[pi], &entry, err)) {
            return MC_WS_ERR_DATA;
        }
        if (!w_add(palette.t, entry)) {
            err = "cannot append palette entry";
            return MC_WS_ERR_DATA;
        }
    }
    if (!w_set_child(block_states, palette.release())) {
        err = "cannot set palette";
        return MC_WS_ERR_DATA;
    }
    if (palette_states.size() == 1U) {
        // 单 palette 项：data 省略（reader 语义即全 0）。
        w_remove(block_states, "data");
        *replaced = true;
        return MC_WS_OK;
    }
    const std::uint32_t bits = ceil_log2_bits(palette_states.size());
    const std::uint32_t per_long = 64U / bits;  // MC 1.16+：元素不跨 long
    const std::size_t word_count =
        (kBlocksPerSec + per_long - 1U) / static_cast<std::size_t>(per_long);
    std::vector<std::int64_t> words(word_count, 0);
    for (std::size_t i = 0; i < kBlocksPerSec; ++i) {
        const std::size_t w = i / per_long;
        const std::uint32_t shift = static_cast<std::uint32_t>((i % per_long) * bits);
        const std::uint64_t pack = static_cast<std::uint64_t>(indices[i]) << shift;
        words[w] = static_cast<std::int64_t>(static_cast<std::uint64_t>(words[w]) | pack);
    }
    if (!w_set_child(block_states,
                     mc_nbt_new_long_array("data", words.data(), words.size()))) {
        err = "cannot set block_states data";
        return MC_WS_ERR_DATA;
    }
    *replaced = true;
    return MC_WS_OK;
}

// ---------------------------------------------------------------- chunk NBT
using ChunkCoordinate = mc::containers::ChunkCoordinate;
using SectionStates = std::array<std::uint16_t, kBlocksPerSec>;
using ChunkStates = std::array<std::unique_ptr<SectionStates>, kSections>;

ChunkCoordinate chunk_region(const ChunkCoordinate& chunk) {
    return {region_of(chunk.first), region_of(chunk.second)};
}

// Compare decoded states so palette ordering, packing and explicit air sections
// do not turn a dirty mark into a persisted terrain or light change.
std::uint16_t saved_palette_state(mc_nbt_tag* entry) {
    const char* name = mc_nbt_get_string(w_find(entry, "Name"));
    if (name == nullptr) return UINT16_MAX;
    if (std::strncmp(name, "minecraft:", 10) == 0) name += 10;
    const auto block = mc_reg_find_block(name);
    if (block < 0) return UINT16_MAX;

    const char* keys[kMaxProps]{};
    const char* values[kMaxProps]{};
    auto* properties = w_find(entry, "Properties");
    std::uint32_t count = 0;
    if (mc_nbt_type(properties) == MC_NBT_COMPOUND) {
        for (std::size_t i = 0; i < w_count(properties) && count < kMaxProps; ++i) {
            auto* property = mc_nbt_at(properties, i);
            if (const char* value = mc_nbt_get_string(property)) {
                keys[count] = mc_nbt_name(property);
                values[count++] = value;
            }
        }
    }
    const auto block_index = static_cast<std::uint32_t>(block);
    auto state = mc_reg_state_of(block_index, keys, values, count);
    if (state == 0) state = mc_reg_block_default_state(block_index);
    return static_cast<std::uint16_t>(state);
}

bool neighbor_light_can_change(std::uint16_t before, std::uint16_t after) {
    // Unknown saved palette entries cannot be compared to a registered profile.
    return before == UINT16_MAX || after == UINT16_MAX || mc_light_state_changes(before, after) != 0;
}

struct BlockDiff {
    unsigned neighbor_mask = 0;

    void add_light_reach(std::size_t index) {
        // Horizontal light attenuates by at least one per step, including sky
        // light fed from a vertical shaft. A level of 15 can reach distance 14.
        constexpr int reach = MC_LIGHT_HALO;
        const int x = static_cast<int>(index & 15U);
        const int z = static_cast<int>((index >> 4U) & 15U);
        const int x_distance[] = {x + 1, 0, 16 - x};
        const int z_distance[] = {z + 1, 0, 16 - z};
        for (int dz = 0; dz < 3; ++dz) {
            for (int dx = 0; dx < 3; ++dx) {
                if (x_distance[dx] + z_distance[dz] <= reach) {
                    neighbor_mask |= 1U << (dz * 3 + dx);
                }
            }
        }
    }
};

bool compare_block_states(mc_nbt_tag* section, const std::uint16_t* states, BlockDiff& diff) {
    auto* block_states = w_find(section, "block_states");
    auto* palette = w_find(block_states, "palette");
    const std::size_t count = w_count(palette);
    auto* data = w_find(block_states, "data");
    const auto data_words = mc_nbt_type(data) == MC_NBT_LONG_ARRAY ? mc_nbt_array_len(data) : 0U;

    std::vector<std::uint16_t> decoded;
    if (mc_nbt_type(palette) == MC_NBT_LIST && count != 0 && count <= UINT16_MAX) {
        decoded.reserve(count);
        for (std::size_t i = 0; i < count; ++i) {
            decoded.push_back(saved_palette_state(mc_nbt_at(palette, i)));
        }
    }
    const auto first = decoded.empty() ? std::uint16_t{0} : decoded.front();
    if (states == nullptr && first == 0 && (decoded.size() <= 1 || data_words == 0)) return false;
    const auto bits = ceil_log2_bits(decoded.size());
    const auto per_long = 64U / bits;
    const auto mask = (std::uint64_t{1} << bits) - 1U;
    bool changed = false;
    std::uint64_t word = 0;
    for (std::size_t i = 0; i < kBlocksPerSec; ++i) {
        const auto bit_index = i % per_long;
        if (bit_index == 0) {
            const auto word_index = i / per_long;
            word = word_index < data_words
                ? static_cast<std::uint64_t>(mc_nbt_array_at(data, word_index, 0)) : 0;
        }
        const auto index = (word >> (bit_index * bits)) & mask;
        const auto before = index < decoded.size() ? decoded[index] : first;
        const auto after = states != nullptr ? states[i] : std::uint16_t{0};
        if (before == after) continue;
        changed = true;
        if (diff.neighbor_mask != 0x1FFU && neighbor_light_can_change(before, after)) {
            diff.add_light_reach(i);
        }
    }
    return changed;
}

mc_nbt_tag* chunk_data_node(mc_nbt_tag* root) {
    auto* level = w_find(root, "Level");
    return w_find(root, "sections") == nullptr && mc_nbt_type(level) == MC_NBT_COMPOUND
        ? level : root;
}

bool invalidate_saved_light(mc_nbt_tag* chunk) {
    auto* sections = w_find(chunk, "sections");
    for (std::size_t i = 0; i < w_count(sections); ++i) {
        auto* section = mc_nbt_at(sections, i);
        w_remove(section, "SkyLight");
        w_remove(section, "BlockLight");
    }
    return w_set_child(chunk, mc_nbt_new_byte("isLightOn", 0));
}

bool full_chunk_at(mc_nbt_tag* chunk, int cx, int cz, int data_version, int minimum = kMinSectionY) {
    const auto matches_int = [chunk](const char* name, int value) {
        const auto* tag = w_find(chunk, name);
        return mc_nbt_type(tag) == MC_NBT_INT && mc_nbt_get_int(tag, 0) == value;
    };
    const char* status = mc_nbt_get_string(w_find(chunk, "Status"));
    return status != nullptr && std::strcmp(status, "minecraft:full") == 0 &&
           matches_int("DataVersion", data_version) && matches_int("xPos", cx) &&
           matches_int("zPos", cz) && matches_int("yPos", minimum);
}

// A classic world is identified by its own format at both level and chunk
// scope. Rejecting alien or out-of-bounds records is safer than adopting a
// modern region and discarding sections on the way to the old wire.
bool classic_chunk(mc_nbt_tag* chunk, int cx, int cz) {
    using namespace mc::classic754;
    const auto* profile = mc_nbt_get_string(w_find(chunk, kProfileTag));
    if (!profile || std::strcmp(profile, kProfile) != 0 ||
        !full_chunk_at(chunk, cx, cz, MC_WS_DEFAULT_DATA_VERSION, 0)) return false;
    auto* sections = w_find(chunk, "sections");
    if (mc_nbt_type(sections) != MC_NBT_LIST || w_count(sections) != mc::classic754::kSections) return false;
    for (int i = 0; i < mc::classic754::kSections; ++i) {
        auto* section = mc_nbt_at(sections, i);
        if (mc_nbt_get_int(w_find(section, "Y"), -1) != i ||
            mc_nbt_type(w_find(section, "block_states")) != MC_NBT_COMPOUND ||
            mc_nbt_type(w_find(section, "biomes")) != MC_NBT_COMPOUND) return false;
    }
    for (const char* name : {"block_entities", "block_ticks", "fluid_ticks"}) {
        auto* list = w_find(chunk, name);
        if (mc_nbt_type(list) != MC_NBT_LIST) return false;
        for (std::size_t i = 0; i < w_count(list); ++i) {
            const auto y = mc_nbt_get_int(w_find(mc_nbt_at(list, i), "y"), -1);
            if (y < 0 || y >= kHeight) return false;
        }
    }
    return true;
}

bool possibly_authoritative_light(mc_nbt_tag* chunk, int cx, int cz) {
    const auto* light_on = w_find(chunk, "isLightOn");
    if (mc_nbt_type(light_on) != MC_NBT_BYTE || mc_nbt_get_int(light_on, 0) != 1 ||
        !full_chunk_at(chunk, cx, cz, MC_WS_DEFAULT_DATA_VERSION) ||
        w_find(chunk, "starlight.light_version") != nullptr) return false;
    auto* sections = w_find(chunk, "sections");
    bool has_light = false;
    unsigned seen = 0;
    for (std::size_t i = 0; i < w_count(sections); ++i) {
        auto* section = mc_nbt_at(sections, i);
        const auto* tag = w_find(section, "Y");
        constexpr int min_light_y = kMinSectionY - 1;
        constexpr int section_count = kSections + 2;
        const auto y = mc_nbt_get_int(tag, min_light_y - 1);
        if (mc_nbt_type(tag) != MC_NBT_BYTE || y < min_light_y ||
            y >= min_light_y + section_count) return false;
        const auto bit = 1U << (y - min_light_y);
        if (seen & bit) return false;
        seen |= bit;
        for (const char* name : {"SkyLight", "BlockLight"}) {
            if (const auto* array = w_find(section, name)) {
                if (mc_nbt_type(array) != MC_NBT_BYTE_ARRAY ||
                    mc_nbt_array_len(array) != kBlocksPerSec / 2) return false;
                has_light = true;
            }
        }
    }
    return has_light;
}

// Serialize store-backed saves from capture through publication. Container updates
// can continue after capture, while a later save cannot overtake an older capture.
std::mutex g_store_save_mutex;

struct SaveCapture {
    const mc_chunk_store* store;
    std::span<const ChunkCoordinate> chunks;
    std::vector<ChunkStates> block_states;
    mc::containers::SaveUpdates container_updates;
    // 模组方块侧车条目（第 25 轮）：区块本体把运行时 state 降级为空气，真实方块记到这里。
    std::vector<mc::modblocks::Entry> mod_blocks;
    std::vector<mc::chunkdata::Snapshot> extras;
    std::vector<mc::chunkdata::TimeUpdate> time_only{};

    void copy_states() {
        block_states.resize(chunks.size());
        extras.resize(chunks.size());
        mod_blocks.clear();
        for (std::size_t i = 0; i < chunks.size(); ++i) {
            const auto [cx, cz] = chunks[i];
            mc::chunkdata::read(store, cx, cz, extras[i]);
            for (int sy = 0; sy < kSections; ++sy) {
                const std::uint16_t* source = mc_store_section_ptr(store, cx, cz, sy);
                if (source == nullptr) continue;
                auto copy = std::make_unique_for_overwrite<SectionStates>();
                for (std::size_t j = 0; j < copy->size(); ++j) {
                    // Native writes use atomic_ref and Java uses aligned CAS. Ordinary
                    // changes can race this copy, and managed transitions hold the lock.
                    std::uint16_t value = std::atomic_ref<const std::uint16_t>(source[j])
                                              .load(std::memory_order_relaxed);
                    if (value >= mc_reg_state_count()) {
                        // 运行时模组方块（state 29671..32767，超出原版方块注册表 0..29670）：
                        // 区块 NBT 调色板无法表示 → 本体写占位空气，真实方块写入 modblocks
                        // 侧车（加载/模组注册后还原）。这样同区块的普通方块改动仍能落盘，
                        // 不再整块失败（第 24 轮 rc=-5 not representable）。
                        const int32_t bi = mc_reg_runtime_block_of_state(value);
                        const char* nm = (bi >= 0)
                            ? mc_reg_runtime_block_name(static_cast<std::uint32_t>(bi))
                            : nullptr;
                        if (nm != nullptr && nm[0] != '\0') {
                            const int lx = static_cast<int>(j & 15U);
                            const int lz = static_cast<int>((j >> 4) & 15U);
                            const int ly = static_cast<int>(j >> 8);
                            mod_blocks.push_back({cx, cz, cx * 16 + lx,
                                                  sy * 16 + ly - 64, cz * 16 + lz,
                                                  std::string(nm)});
                        }
                        value = 0;
                    }
                    (*copy)[j] = value;
                }
                block_states[i][static_cast<std::size_t>(sy)] = std::move(copy);
            }
        }
    }
};

bool add_flat_biome(mc_nbt_tag* section) {
    TagOwner biomes(mc_nbt_new_compound("biomes"));
    TagOwner palette(mc_nbt_new_list("palette", MC_NBT_STRING));
    return biomes.t != nullptr && palette.t != nullptr &&
           w_add(palette.t, mc_nbt_new_string(nullptr, "minecraft:plains")) &&
           w_add(biomes.t, palette.release()) && w_add(section, biomes.release());
}

// Region NBT always stores local palette indices. Generated chunks must keep
// the same 4x4x4 cells after their first dirty save, even in DIM-1 and DIM1.
// /fillbiome stays in its own sidecar, separate from this base image.
bool add_generated_biomes(mc_nbt_tag* section, const std::uint8_t* cells) {
    TagOwner biomes(mc_nbt_new_compound("biomes"));
    TagOwner palette(mc_nbt_new_list("palette", MC_NBT_STRING));
    if (!biomes.t || !palette.t) return false;
    std::array<std::uint8_t, mc::biomeoverrides::kBiomeCount> indices;
    indices.fill(0xff);
    unsigned count = 0;
    for (std::size_t i = 0; i < mc::biomes::kCells; ++i) {
        const auto wire = cells[i];
        if (wire >= indices.size()) return false;
        if (indices[wire] != 0xff) continue;
        const auto* key = mc_worldgen_biome_key(wire);
        if (!key || !w_add(palette.t, mc_nbt_new_string(nullptr, key))) return false;
        indices[wire] = static_cast<std::uint8_t>(count++);
    }
    if (!w_add(biomes.t, palette.release())) return false;
    if (count > 1) {
        const auto bits = mc::biomes::palette_bits(count);
        const auto per_word = 64u / bits;
        std::array<std::int64_t, 7> words{}; // ceil(64 / floor(64 / 6)) = 7
        const auto n = (mc::biomes::kCells + per_word - 1) / per_word;
        for (std::size_t i = 0; i < mc::biomes::kCells; ++i) {
            auto& word = words[i / per_word];
            const auto value = static_cast<std::uint64_t>(indices[cells[i]]);
            word = static_cast<std::int64_t>(static_cast<std::uint64_t>(word) |
                                             (value << ((i % per_word) * bits)));
        }
        if (!w_add(biomes.t, mc_nbt_new_long_array("data", words.data(), n))) return false;
    }
    return w_add(section, biomes.release());
}

// Standalone blank/flat chunks retain their default plains palette.
int build_new_chunk_node(int cx, int cz, const std::uint16_t* states, std::size_t state_count,
                         std::int32_t data_version, mc_nbt_tag** root, std::string& err,
                         const mc_chunk_store* generated = nullptr, bool classic = false) {
    *root = nullptr;
    std::uint8_t base[mc::biomeoverrides::kCellsPerChunk];
    if (generated && !mc_worldgen_store_chunk_biomes(generated, cx, cz, base)) {
        err = "missing biome data for generated chunk";
        return MC_WS_ERR_DATA;
    }
    if (states != nullptr &&
        state_count != static_cast<std::size_t>(kSections) * kBlocksPerSec) {
        char msg[160];
        std::snprintf(msg, sizeof(msg),
                      "states length %zu != %d sections x %u blocks (%zu)",
                      state_count, kSections, static_cast<unsigned>(kBlocksPerSec),
                      static_cast<std::size_t>(kSections) * kBlocksPerSec);
        err = msg;
        return MC_WS_ERR_ARG;
    }
    TagOwner cap(mc_nbt_new_compound(nullptr));
    if (cap.t == nullptr) {
        err = "out of memory building chunk NBT";
        return MC_WS_ERR_DATA;
    }
    const std::int32_t dv = data_version > 0 ? data_version : MC_WS_DEFAULT_DATA_VERSION;
    if (!w_add(cap.t, mc_nbt_new_int("DataVersion", dv))) {
        err = "cannot build DataVersion";
        return MC_WS_ERR_DATA;
    }
    const int first = classic ? mc::classic754::kSectionBase : 0;
    const int count = classic ? mc::classic754::kSections : kSections;
    if ((classic && !w_add(cap.t, mc_nbt_new_string(mc::classic754::kProfileTag, mc::classic754::kProfile))) ||
        !w_add(cap.t, mc_nbt_new_int("xPos", cx)) ||
        !w_add(cap.t, mc_nbt_new_int("zPos", cz)) ||
        !w_add(cap.t, mc_nbt_new_int("yPos", first + kMinSectionY))) {
        err = "cannot build chunk position";
        return MC_WS_ERR_DATA;
    }
    if (!w_add(cap.t, mc_nbt_new_string("Status", "minecraft:full"))) {
        err = "cannot build Status";
        return MC_WS_ERR_DATA;
    }
    if (!w_add(cap.t, mc_nbt_new_long("LastUpdate", 0)) ||
        !w_add(cap.t, mc_nbt_new_long("InhabitedTime", 0)) ||
        !w_add(cap.t, mc_nbt_new_byte("isLightOn", 0))) {
        err = "cannot build chunk counters";
        return MC_WS_ERR_DATA;
    }
    if (!w_add(cap.t, mc_nbt_new_list("block_entities", MC_NBT_END)) ||
        !w_add(cap.t, mc_nbt_new_list("block_ticks", MC_NBT_END)) ||
        !w_add(cap.t, mc_nbt_new_list("fluid_ticks", MC_NBT_END))) {
        err = "cannot build chunk entity/tick lists";
        return MC_WS_ERR_DATA;
    }

    // PostProcessing：List<List<Short>>（1.21 结构），每段一个空短数组。
    TagOwner post(mc_nbt_new_list("PostProcessing", MC_NBT_LIST));
    if (post.t == nullptr) {
        err = "cannot build PostProcessing";
        return MC_WS_ERR_DATA;
    }
    for (int sy = 0; sy < count; ++sy) {
        if (!w_add(post.t, mc_nbt_new_list(nullptr, MC_NBT_SHORT))) {
            err = "cannot build PostProcessing";
            return MC_WS_ERR_DATA;
        }
    }
    if (!w_add(cap.t, post.release())) {
        err = "cannot build PostProcessing";
        return MC_WS_ERR_DATA;
    }

    TagOwner structures(mc_nbt_new_compound("structures"));
    if (structures.t == nullptr) {
        err = "cannot build structures";
        return MC_WS_ERR_DATA;
    }
    if (!w_add(structures.t, mc_nbt_new_compound("starts")) ||
        !w_add(structures.t, mc_nbt_new_compound("References")) ||
        !w_add(cap.t, structures.release())) {
        err = "cannot build structures";
        return MC_WS_ERR_DATA;
    }

    TagOwner sections(mc_nbt_new_list("sections", MC_NBT_COMPOUND));
    if (sections.t == nullptr) {
        err = "cannot build sections";
        return MC_WS_ERR_DATA;
    }
    for (int sy = first; sy < first + count; ++sy) {
        TagOwner section(mc_nbt_new_compound(nullptr));
        if (section.t == nullptr) {
            err = "cannot build section";
            return MC_WS_ERR_DATA;
        }
        if (!w_add(section.t,
                   mc_nbt_new_byte("Y", static_cast<std::int8_t>(sy + kMinSectionY)))) {
            err = "cannot build section Y";
            return MC_WS_ERR_DATA;
        }
        if (!(generated ? add_generated_biomes(section.t, base + sy * mc::biomes::kCells)
                        : add_flat_biome(section.t))) {
            err = "cannot build biomes palette";
            return MC_WS_ERR_DATA;
        }
        const std::uint16_t* sec_states =
            (states != nullptr) ? states + static_cast<std::size_t>(sy) * kBlocksPerSec
                                : nullptr;
        bool replaced = false;
        const int rc = fill_block_states(section.t, sec_states, true, &replaced, err);
        if (rc != MC_WS_OK) {
            return rc;
        }
        if (!w_add(sections.t, section.release())) {
            err = "cannot append section";
            return MC_WS_ERR_DATA;
        }
    }
    if (!w_add(cap.t, sections.release())) {
        err = "cannot build sections";
        return MC_WS_ERR_DATA;
    }
    *root = cap.release();
    return MC_WS_OK;
}

// 解析源 region 文件里的一个 chunk -> 解压后的 NBT 字节（并做偏移表校验）。
int load_source_chunk_nbt(const std::vector<std::uint8_t>& src_file, bool src_exists,
                          int cx, int cz, std::vector<std::uint8_t>& nbt,
                          std::string& err, bool supported_compression_only = false) {
    nbt.clear();
    if (!src_exists) {
        char msg[160];
        std::snprintf(msg, sizeof(msg), "source region file missing for chunk (%d,%d)",
                      cx, cz);
        err = msg;
        return MC_WS_ERR_DATA;
    }
    if (src_file.size() < kHeaderBytes) {
        err = "source region file shorter than 8 KiB header";
        return MC_WS_ERR_CORRUPT;
    }
    const std::size_t slot = static_cast<std::size_t>(slot_of(cx, cz));
    const std::uint32_t entry = be32(src_file.data() + slot * 4U);
    const std::uint32_t sector_offset = entry >> 8;
    const std::uint32_t sector_count = entry & 0xFFU;
    if (entry != 0U && (sector_offset == 0U || sector_count == 0U)) {
        err = "source chunk has a partial location entry";
        return MC_WS_ERR_CORRUPT;
    }
    if (entry == 0U) {
        char msg[160];
        std::snprintf(msg, sizeof(msg), "source chunk (%d,%d) not present", cx, cz);
        err = msg;
        return MC_WS_ERR_DATA;
    }
    if (sector_offset < 2U || sector_offset > MC_WS_MAX_SECTOR_OFFSET) {
        err = "source region chunk offset invalid";
        return MC_WS_ERR_CORRUPT;
    }
    const std::uint64_t want =
        (static_cast<std::uint64_t>(sector_offset) + sector_count) * kSectorBytes;
    if (want > src_file.size()) {
        err = "source region chunk offset/sector count beyond EOF";
        return MC_WS_ERR_CORRUPT;
    }
    const std::size_t chunk_off = static_cast<std::size_t>(sector_offset) * kSectorBytes;
    const std::uint32_t payload_len = be32(src_file.data() + chunk_off);
    const std::uint8_t comp = src_file[chunk_off + 4U];
    if (payload_len < 1U) {
        err = "source chunk payload length invalid";
        return MC_WS_ERR_CORRUPT;
    }
    const std::size_t data_len = static_cast<std::size_t>(payload_len - 1U);
    if (data_len > static_cast<std::size_t>(sector_count) * kSectorBytes - 5U) {
        err = "source chunk payload out of range";
        return MC_WS_ERR_CORRUPT;
    }
    // External records and additional compression formats are also outside the
    // saved-light reader's support. Their bytes can still be preserved in a region.
    if (supported_compression_only && !compression_valid(comp)) return MC_WS_OK;
    return decompress_region_payload(src_file.data() + chunk_off + 5U, data_len, comp,
                                     nbt, err);
}

bool chunk_slot_empty(const std::vector<std::uint8_t>& file, bool exists, int cx, int cz) {
    return !exists || (file.size() >= kHeaderBytes &&
        be32(file.data() + static_cast<std::size_t>(slot_of(cx, cz)) * 4U) == 0U);
}

// Rewrite changed block states on the saved NBT tree and preserve other tags.
int rewrite_chunk_node(const mc_chunk_store* store, int cx, int cz, const ChunkStates& block_states,
                       const std::vector<std::uint8_t>& src_file, bool src_exists,
                       const mc::containers::ChunkUpdates& container_updates, bool field_changes,
                       mc::flat::Completion completion, const mc::flat::Preset& preset,
                       bool copied_to_output, mc_nbt_tag** root, std::uint64_t* sections_replaced,
                       BlockDiff& diff, std::string& err) {
    *sections_replaced = 0;
    *root = nullptr;
    const bool empty_slot = chunk_slot_empty(src_file, src_exists, cx, cz);
    if ((empty_slot && completion == mc::flat::Completion::existing) ||
        (!empty_slot && completion == mc::flat::Completion::missing && !copied_to_output)) {
        err = "source slot changed since flat chunk completion";
        return MC_WS_ERR_DATA;
    }
    const bool generated = mc_store_chunk_source(store, cx, cz) == 2;
    const bool classic = mc::classic754::enabled(store);
    if (classic) {
        for (std::size_t sy = 0; sy < block_states.size(); ++sy) {
            if ((sy < mc::classic754::kSectionBase ||
                 sy >= mc::classic754::kSectionBase + mc::classic754::kSections) && block_states[sy]) {
                err = "classic world has blocks outside 0..255";
                return MC_WS_ERR_DATA;
            }
        }
    }
    // Generation can occupy a previously empty slot in an existing region.
    // Never replace a populated slot or treat malformed source data as empty.
    if (!src_exists || (empty_slot && (generated || completion == mc::flat::Completion::missing))) {
        std::vector<std::uint16_t> states(kSections * kBlocksPerSec, 0);
        for (std::size_t sy = 0; sy < block_states.size(); ++sy) {
            if (const auto& section = block_states[sy]) {
                compare_block_states(nullptr, section->data(), diff);
                std::memcpy(states.data() + sy * kBlocksPerSec, section->data(),
                            kBlocksPerSec * sizeof(std::uint16_t));
            }
        }
        TagOwner created;
        const auto data_version = completion == mc::flat::Completion::missing
            ? preset.data_version : MC_WS_DEFAULT_DATA_VERSION;
        const int rc = build_new_chunk_node(cx, cz, states.data(), states.size(),
                                           data_version, &created.t, err, generated ? store : nullptr, classic);
        if (rc != MC_WS_OK) return rc;
        if (!mc::containers::apply_chunk(container_updates, created.t, err)) return MC_WS_ERR_DATA;
        *root = created.release();
        return MC_WS_OK;
    }
    std::vector<std::uint8_t> nbt;
    const int rc = load_source_chunk_nbt(src_file, src_exists, cx, cz, nbt, err);
    if (rc != MC_WS_OK) {
        return rc;
    }
    TagOwner owned(w_parse_root(nbt.data(), nbt.size(), err));
    if (owned.t == nullptr) {
        return MC_WS_ERR_CORRUPT;
    }
    if (classic && !classic_chunk(owned.t, cx, cz)) {
        err = "refusing a foreign chunk in a classic world";
        return MC_WS_ERR_DATA;
    }
    const bool completed_output = copied_to_output && completion != mc::flat::Completion::none &&
        full_chunk_at(owned.t, cx, cz, preset.data_version, classic ? 0 : kMinSectionY);
    const bool finish_flat = completion == mc::flat::Completion::existing && !completed_output;
    if ((finish_flat && !mc::flat::can_complete(owned.t, cx, cz, preset)) ||
        (completion == mc::flat::Completion::missing && !completed_output)) {
        err = "source changed since flat chunk completion";
        return MC_WS_ERR_DATA;
    }
    auto* chunk = chunk_data_node(owned.t);
    auto* sections = w_find(chunk, "sections");
    if (sections == nullptr || mc_nbt_type(sections) != MC_NBT_LIST) {
        err = "chunk missing sections list";
        return MC_WS_ERR_DATA;
    }
    bool present[kSections] = {false};
    const std::size_t section_count = mc_nbt_count(sections);
    for (std::size_t i = 0; i < section_count; ++i) {
        mc_nbt_tag* section = mc_nbt_at(sections, i);
        if (section == nullptr || mc_nbt_type(section) != MC_NBT_COMPOUND) {
            continue;
        }
        mc_nbt_tag* y_tag = w_find(section, "Y");
        std::int64_t y = 0;
        if (y_tag == nullptr || !w_get_i64(y_tag, y)) {
            continue;
        }
        const int sy = static_cast<int>(y) - kMinSectionY;
        if (sy < 0 || sy >= kSections) {
            continue;  // 超出 store 段域：原样保留
        }
        present[sy] = true;
        const auto& captured = block_states[static_cast<std::size_t>(sy)];
        const std::uint16_t* st = captured ? captured->data() : nullptr;
        bool replaced = false;
        if (finish_flat && w_find(section, "biomes") == nullptr && !add_flat_biome(section)) {
            err = "cannot fill flat section biome";
            return MC_WS_ERR_DATA;
        }
        const bool changed = compare_block_states(section, st, diff);
        if (!finish_flat && !changed) continue;
        const int frc = fill_block_states(section, st, finish_flat, &replaced, err);
        if (frc != MC_WS_OK) {
            return frc;
        }
        if (replaced) {
            ++(*sections_replaced);
        }
    }
    // store 有数据但原 chunk 没有对应 section（例如新写入了更高的段）：补 section。
    for (int sy = 0; sy < kSections; ++sy) {
        if (present[sy]) {
            continue;
        }
        const auto& captured = block_states[static_cast<std::size_t>(sy)];
        const std::uint16_t* st = captured ? captured->data() : nullptr;
        const bool changed = compare_block_states(nullptr, st, diff);
        if (!finish_flat && !changed) continue;
        TagOwner section(mc_nbt_new_compound(nullptr));
        if (section.t == nullptr) {
            err = "cannot append new section";
            return MC_WS_ERR_DATA;
        }
        if (!w_add(section.t,
                   mc_nbt_new_byte("Y", static_cast<std::int8_t>(sy + kMinSectionY)))) {
            err = "cannot append new section";
            return MC_WS_ERR_DATA;
        }
        bool replaced = false;
        if (finish_flat && !add_flat_biome(section.t)) {
            err = "cannot fill flat section biome";
            return MC_WS_ERR_DATA;
        }
        const int frc = fill_block_states(section.t, st, true, &replaced, err);
        if (frc != MC_WS_OK) {
            return frc;
        }
        if (!w_add(sections, section.release())) {
            err = "cannot append new section";
            return MC_WS_ERR_DATA;
        }
        if (replaced) {
            ++(*sections_replaced);
        }
    }
    if (finish_flat) {
        // These maps describe the old all-air protochunk. Vanilla rebuilds
        // absent heightmaps on full-chunk load.
        w_remove(owned.t, "Heightmaps");
        if (!w_set_child(owned.t, mc_nbt_new_string("Status", "minecraft:full"))) {
            err = "cannot update flat chunk status";
            return MC_WS_ERR_DATA;
        }
    }
    if ((finish_flat || *sections_replaced != 0) && !invalidate_saved_light(chunk)) {
        err = "cannot invalidate saved light";
        return MC_WS_ERR_DATA;
    }
    if (!finish_flat && *sections_replaced == 0 && container_updates.empty() && !field_changes) {
        return MC_WS_OK;
    }
    if (!mc::containers::apply_chunk(container_updates, owned.t, err)) return MC_WS_ERR_DATA;
    *root = owned.release();
    return MC_WS_OK;
}

// ---------------------------------------------------------------- region 镜像
struct WsSlot {
    bool present = false;
    bool edited = false;
    std::vector<std::uint8_t> payload;  // sector 对齐
    std::uint32_t timestamp = 0;
};

}  // namespace

bool mc::worldsave::write_data_file(const std::string& path,
                                     const std::vector<std::uint8_t>& bytes, std::string& error) {
    return write_whole_file_atomic(path, bytes, error);
}

int mc::worldsave::read_chunk_nbt(const mc_chunk_store* store, int cx, int cz,
                                  std::vector<std::uint8_t>& nbt, std::string& error) {
    if (store == nullptr || !coord_valid(cx, cz)) return MC_WS_ERR_ARG;
    const char* source = mc_store_source_dir(store);
    if (source == nullptr || *source == '\0') return MC_WS_ERR_DATA;
    const std::string path = join_path(source, region_file_name(region_of(cx), region_of(cz)));
    std::vector<std::uint8_t> file;
    bool exists = false;
    if (!read_whole_file(path, file, exists, error)) return MC_WS_ERR_IO;
    return load_source_chunk_nbt(file, exists, cx, cz, nbt, error);
}

struct mc_ws_region {
    std::string path;
    int compression = MC_WS_COMPRESS_ZLIB;
    std::array<WsSlot, MC_WS_SLOTS_PER_REGION> slots{};
};

namespace {

// 解析既有 region 文件到镜像（只校验/拷贝，不重压缩）。
int region_parse(const std::string& path, const std::vector<std::uint8_t>& data,
                 mc_ws_region& img, std::string& err) {
    img.slots = {};
    if (data.empty()) {
        return MC_WS_OK;  // 0 字节视为空 region（新建）
    }
    if (data.size() < kHeaderBytes) {
        char msg[192];
        std::snprintf(msg, sizeof(msg),
                      "region file shorter than 8 KiB header: %s (%zu bytes)",
                      path.c_str(), data.size());
        err = msg;
        return MC_WS_ERR_CORRUPT;
    }
    for (std::size_t slot = 0; slot < kSlotCount; ++slot) {
        const std::uint32_t entry = be32(data.data() + slot * 4U);
        const std::uint32_t timestamp = be32(data.data() + kTimestampOff + slot * 4U);
        if (entry == 0U) {
            continue;
        }
        const std::uint32_t sector_offset = entry >> 8;
        const std::uint32_t sector_count = entry & 0xFFU;
        if (sector_offset == 0U || sector_count == 0U) {
            char msg[192];
            std::snprintf(msg, sizeof(msg),
                          "region slot %zu half entry (offset=%u sectors=%u)",
                          slot, sector_offset, sector_count);
            err = msg;
            return MC_WS_ERR_CORRUPT;
        }
        if (sector_offset < 2U || sector_offset > MC_WS_MAX_SECTOR_OFFSET) {
            char msg[192];
            std::snprintf(msg, sizeof(msg),
                          "region slot %zu offset %u invalid (header is sectors 0..1)",
                          slot, sector_offset);
            err = msg;
            return MC_WS_ERR_CORRUPT;
        }
        const std::uint64_t end_off =
            (static_cast<std::uint64_t>(sector_offset) + sector_count) * kSectorBytes;
        if (end_off > data.size()) {
            char msg[256];
            std::snprintf(msg, sizeof(msg),
                          "region slot %zu beyond EOF (needs %llu bytes, file %zu)",
                          slot, static_cast<unsigned long long>(end_off), data.size());
            err = msg;
            return MC_WS_ERR_CORRUPT;
        }
        WsSlot& s = img.slots[slot];
        s.present = true;
        s.timestamp = timestamp;
        const std::size_t off = static_cast<std::size_t>(sector_offset) * kSectorBytes;
        s.payload.assign(data.begin() + static_cast<std::ptrdiff_t>(off),
                         data.begin() + static_cast<std::ptrdiff_t>(end_off));
    }
    return MC_WS_OK;
}

// 打开目标镜像：目标存在 -> 以目标为基线；否则以 base_path（源 region）为基线；
// 都不存在 -> 空 region。
int region_open_image(const std::string& path, const std::string& base_path, int compression,
                      mc_ws_region& img, std::string& err) {
    img = mc_ws_region{};
    img.path = path;
    img.compression = compression;
    std::vector<std::uint8_t> data;
    bool exists = false;
    if (!read_whole_file(path, data, exists, err)) {
        return MC_WS_ERR_IO;
    }
    if (exists) {
        return region_parse(path, data, img, err);
    }
    if (!base_path.empty() && base_path != path) {
        std::vector<std::uint8_t> base;
        bool base_exists = false;
        std::string base_err;
        if (!read_whole_file(base_path, base, base_exists, base_err)) {
            err = base_err;
            return MC_WS_ERR_IO;
        }
        if (base_exists) {
            return region_parse(base_path, base, img, err);
        }
    }
    return MC_WS_OK;
}

int region_apply_edit(mc_ws_region& img, const mc_ws_chunk_edit& e,
                      mc_ws_stats* stats, std::string& err) {
    if (!coord_valid(e.cx, e.cz)) {
        char msg[192];
        std::snprintf(msg, sizeof(msg),
                      "chunk coordinate (%d,%d) out of range (|c| <= %d)",
                      e.cx, e.cz, static_cast<int>(MC_WS_MAX_CHUNK_COORD));
        err = msg;
        return MC_WS_ERR_BOUNDS;
    }
    WsSlot& slot = img.slots[static_cast<std::size_t>(slot_of(e.cx, e.cz))];
    if (e.nbt == nullptr || e.nbt_len == 0U) {
        if (slot.present) {
            slot = WsSlot{};
            ++stats->chunks_deleted;
        }
        return MC_WS_OK;
    }
    std::vector<std::uint8_t> payload;
    if (!build_region_payload(e.nbt, e.nbt_len, img.compression, payload, err)) {
        // 载荷超限 / 压缩失败：错误码按边界处理（消息里写明具体原因）。
        return MC_WS_ERR_BOUNDS;
    }
    const bool existed = slot.present;
    slot.present = true;
    slot.edited = true;
    slot.payload = std::move(payload);
    if (e.timestamp < 0) {
        slot.timestamp = static_cast<std::uint32_t>(now_unix() & 0xFFFFFFFFLL);
    } else if (e.timestamp > 0xFFFFFFFFLL) {
        err = "chunk timestamp out of 32-bit range";
        return MC_WS_ERR_BOUNDS;
    } else {
        slot.timestamp = static_cast<std::uint32_t>(e.timestamp);
    }
    ++stats->chunks_written;
    if (!existed) {
        ++stats->chunks_created;
    }
    ++stats->timestamps_updated;
    return MC_WS_OK;
}

// 装配 + 原子写盘。输出 = 8 KiB 头（offset 表 + timestamp 表）+ sector 对齐数据区。
int region_commit(mc_ws_region& img, std::uint64_t* bytes_out, std::string& err) {
    if (path_is_fixture(img.path.c_str())) {
        err = "refusing to write into fixture world-20261209 (case-insensitive)";
        return MC_WS_ERR_ARG;
    }
    std::uint64_t next_sector = 2;  // sectors 0..1 = header
    std::vector<std::uint8_t> out(kHeaderBytes, 0U);
    std::vector<std::uint8_t> timestamps(kTimestampOff, 0U);
    for (std::size_t slot = 0; slot < kSlotCount; ++slot) {
        const WsSlot& s = img.slots[slot];
        if (!s.present) {
            continue;
        }
        if (s.payload.empty() || s.payload.size() % kSectorBytes != 0U) {
            char msg[160];
            std::snprintf(msg, sizeof(msg), "slot %zu payload not sector aligned (%zu)",
                          slot, s.payload.size());
            err = msg;
            return MC_WS_ERR_DATA;
        }
        const std::size_t sectors = s.payload.size() / kSectorBytes;
        if (sectors == 0U || sectors > MC_WS_SECTORS_PER_SLOT_MAX) {
            char msg[160];
            std::snprintf(msg, sizeof(msg), "slot %zu sector count %zu out of range",
                          slot, sectors);
            err = msg;
            return MC_WS_ERR_BOUNDS;
        }
        if (next_sector > MC_WS_MAX_SECTOR_OFFSET) {
            char msg[192];
            std::snprintf(msg, sizeof(msg),
                          "output region exceeds 24-bit sector offset (%llu > 0x%X)",
                          static_cast<unsigned long long>(next_sector),
                          static_cast<unsigned>(MC_WS_MAX_SECTOR_OFFSET));
            err = msg;
            return MC_WS_ERR_BOUNDS;
        }
        const std::uint32_t entry =
            (static_cast<std::uint32_t>(next_sector) << 8) |
            static_cast<std::uint32_t>(sectors);
        put_be32(out.data() + slot * 4U, entry);
        put_be32(timestamps.data() + slot * 4U, s.timestamp);
        const std::size_t append_at = out.size();
        out.resize(append_at + s.payload.size());
        std::memcpy(out.data() + append_at, s.payload.data(), s.payload.size());
        next_sector += static_cast<std::uint64_t>(sectors);
    }
    std::memcpy(out.data() + kTimestampOff, timestamps.data(), timestamps.size());
    std::vector<std::uint8_t> final_out = std::move(out);
    if (!write_whole_file_atomic(img.path, final_out, err)) {
        return MC_WS_ERR_IO;
    }
    mc::anvil::invalidate_region_cache();
    *bytes_out += static_cast<std::uint64_t>(final_out.size());
    return MC_WS_OK;
}

// 打开镜像 -> 应用 edits -> 原子提交。base_path 仅在目标不存在时用于保留未编辑区块。
int region_write_edits(const std::string& path, const std::string& base_path,
                       const mc_ws_chunk_edit* edits, std::size_t n_edits,
                       int compression, mc_ws_stats* stats) {
    if (!compression_valid(compression)) {
        return ws_fail(stats, MC_WS_ERR_ARG,
                       "invalid compression type (1=gzip 2=zlib 3=none)");
    }
    std::string err;
    mc_ws_region img;
    const int orc = region_open_image(path, base_path, compression, img, err);
    if (orc != MC_WS_OK) {
        char msg[512];
        std::snprintf(msg, sizeof(msg), "%s: %s", err.c_str(), path.c_str());
        return ws_fail(stats, orc, "%s", msg);
    }
    for (std::size_t i = 0; i < n_edits; ++i) {
        const int rc = region_apply_edit(img, edits[i], stats, err);
        if (rc != MC_WS_OK) {
            return ws_fail(stats, rc, "%s", err.c_str());
        }
    }
    std::uint64_t preserved = 0;
    for (const WsSlot& s : img.slots) {
        if (s.present && !s.edited) {
            ++preserved;
        }
    }
    stats->chunks_preserved += preserved;
    const int crc = region_commit(img, &stats->bytes_out, err);
    if (crc != MC_WS_OK) {
        return ws_fail(stats, crc, "%s", err.c_str());
    }
    return MC_WS_OK;
}

// ---------------------------------------------------------------- store 写回
struct SavedRegion {
    std::vector<std::uint8_t> file;
    bool exists = false;
    bool from_source = false;
};

int read_saved_region(const std::string& src, const std::string& dst,
                      SavedRegion& region, std::string& err) {
    if (!read_whole_file(dst, region.file, region.exists, err)) return MC_WS_ERR_IO;
    if (!region.exists && src != dst) {
        if (!read_whole_file(src, region.file, region.exists, err)) return MC_WS_ERR_IO;
        region.from_source = region.exists;
    }
    return MC_WS_OK;
}

struct PlannedChunk {
    ChunkCoordinate coordinate;
    std::vector<std::uint8_t> nbt;
    std::int64_t timestamp = -1;
};

struct RegionSavePlan {
    std::vector<PlannedChunk> terrain;
    std::vector<PlannedChunk> cross_region_light;
    std::vector<std::size_t> captured_indices;
    std::vector<std::size_t> time_indices;
    bool copy_source = false;
};

using LightTargets = std::map<ChunkCoordinate, bool>; // true requires a pre-terrain commit
using RegionSavePlans = std::map<ChunkCoordinate, RegionSavePlan>;

void collect_light_targets(const ChunkCoordinate& changed, const BlockDiff& diff,
                           LightTargets& targets) {
    for (int dz = -1; dz <= 1; ++dz) {
        for (int dx = -1; dx <= 1; ++dx) {
            if ((dx == 0 && dz == 0) ||
                !(diff.neighbor_mask & (1U << ((dz + 1) * 3 + dx + 1)))) continue;
            const ChunkCoordinate neighbor{changed.first + dx, changed.second + dz};
            if (!coord_valid(neighbor.first, neighbor.second)) continue;
            auto& cross_region = targets[neighbor];
            cross_region = cross_region || chunk_region(changed) != chunk_region(neighbor);
        }
    }
}

int plan_light_invalidations(RegionSavePlans& plans, const LightTargets& targets,
                             const std::string& source_dir, const char* region_dir,
                             mc_ws_stats* stats) {
    std::map<ChunkCoordinate, std::vector<std::pair<ChunkCoordinate, bool>>> grouped;
    for (const auto& target : targets) grouped[chunk_region(target.first)].push_back(target);
    for (const auto& [region, invalidations] : grouped) {
        const auto name = region_file_name(region.first, region.second);
        SavedRegion saved;
        std::string err;
        const int rc = read_saved_region(join_path(source_dir, name), join_path(region_dir, name),
                                         saved, err);
        if (rc != MC_WS_OK) return ws_fail(stats, rc, "%s", err.c_str());
        for (const auto& [coordinate, cross_region] : invalidations) {
            const auto [cx, cz] = coordinate;
            // First patch any new record being written by this save. An export
            // can insert a source record into a slot missing from the output.
            if (const auto plan = plans.find(region); plan != plans.end()) {
                const auto terrain = std::find_if(plan->second.terrain.begin(), plan->second.terrain.end(),
                    [&](const PlannedChunk& chunk) { return chunk.coordinate == coordinate; });
                if (terrain != plan->second.terrain.end()) {
                    TagOwner pending(w_parse_root(terrain->nbt.data(), terrain->nbt.size(), err));
                    if (!pending.t) return ws_fail(stats, MC_WS_ERR_DATA, "%s", err.c_str());
                    if (possibly_authoritative_light(pending.t, cx, cz) &&
                        (!invalidate_saved_light(pending.t) || !w_serialize(pending.t, terrain->nbt))) {
                        return ws_fail(stats, MC_WS_ERR_DATA, "cannot serialize pending light invalidation");
                    }
                    if (!cross_region) continue;
                }
            }
            if (chunk_slot_empty(saved.file, saved.exists, cx, cz)) continue;
            std::vector<std::uint8_t> nbt;
            const int load_rc = load_source_chunk_nbt(saved.file, saved.exists, cx, cz, nbt, err, true);
            if (load_rc != MC_WS_OK) {
                return ws_fail(stats, load_rc, "light neighbor (%d,%d): %s", cx, cz, err.c_str());
            }
            if (nbt.empty()) continue;
            TagOwner root(w_parse_root(nbt.data(), nbt.size(), err));
            if (!root.t) return ws_fail(stats, MC_WS_ERR_CORRUPT, "%s", err.c_str());
            if (!possibly_authoritative_light(root.t, cx, cz)) continue;
            if (!invalidate_saved_light(root.t) || !w_serialize(root.t, nbt)) {
                return ws_fail(stats, MC_WS_ERR_DATA, "cannot serialize saved light invalidation");
            }
            const auto timestamp = be32(saved.file.data() + kTimestampOff + slot_of(cx, cz) * 4U);
            auto& plan = plans[region];
            auto& edits = cross_region ? plan.cross_region_light : plan.terrain;
            edits.push_back({coordinate, std::move(nbt), timestamp});
        }
    }
    return MC_WS_OK;
}

int commit_planned_edits(const std::vector<PlannedChunk>& chunks, const std::string& dst,
                         const std::string& src, int compression, mc_ws_stats* stats) {
    std::vector<mc_ws_chunk_edit> edits;
    edits.reserve(chunks.size());
    for (const auto& chunk : chunks) {
        const auto [cx, cz] = chunk.coordinate;
        edits.push_back({cx, cz, chunk.nbt.data(), chunk.nbt.size(), chunk.timestamp});
    }
    return region_write_edits(dst, src, edits.data(), edits.size(), compression, stats);
}

// Overlay only explicitly changed fields. Metadata alone leaves saved light and
// height maps intact, and an empty PDC removes only its own compound.
bool apply_chunk_extras(mc_nbt_tag* root, const mc::chunkdata::Snapshot& extra) {
    using namespace mc::chunkdata;
    if (extra.replace_time && !w_set_child(root, mc_nbt_new_long(kTime, extra.inhabited))) return false;
    const auto apply = [&](const char* name, const std::shared_ptr<const Bytes>& doc) {
        if (!doc) return !w_find(root, name) || w_remove(root, name);
        const auto prefix = 3U + std::strlen(name);
        return doc->size() > prefix && w_set_child(root, mc_nbt_new_raw_compound(
            name, doc->data() + prefix, doc->size() - prefix));
    };
    if (extra.replace_beacons && (extra.invalid_beacons || !extra.beacons ||
        !mc::beacons::apply(chunk_data_node(root), *extra.beacons, true))) return false;
    if (extra.replace_gateways && (extra.invalid_gateways || !extra.gateways ||
        !mc::gateways::apply(chunk_data_node(root), *extra.gateways))) return false;
    if (extra.replace_spawners && (extra.invalid_spawners || !extra.spawners ||
        !mc::spawners::apply(chunk_data_node(root), *extra.spawners))) return false;
    if (extra.replace_signs && (extra.invalid_signs || !extra.signs ||
        !mc::signs::apply(chunk_data_node(root), *extra.signs))) return false;
    if (extra.replace_beacons &&
        !mc::beacons::apply(chunk_data_node(root), *extra.beacons, false)) return false;
    return (!extra.replace_values || apply(kValues, extra.values)) &&
           (!extra.replace_structures || apply(mc::structures::kRoot, extra.structures));
}

int write_captured_chunks(mc_chunk_store* s, const char* region_dir, int compression,
                          SaveCapture& captured, mc_ws_stats* stats) {
    if (!compression_valid(compression)) return ws_fail(stats, MC_WS_ERR_ARG, "invalid compression type");
    const char* source_dir = mc_store_source_dir(s);
    if (source_dir == nullptr || *source_dir == '\0') {
        return ws_fail(stats, MC_WS_ERR_DATA, "store has no source region dir (load a region first)");
    }
    RegionSavePlans plans;
    LightTargets light_targets;
    for (std::size_t i = 0; i < captured.chunks.size(); ++i) {
        plans[chunk_region(captured.chunks[i])].captured_indices.push_back(i);
    }
    for (std::size_t i = 0; i < captured.time_only.size(); ++i) {
        const auto& time = captured.time_only[i];
        plans[chunk_region({time.cx, time.cz})].time_indices.push_back(i);
    }
    const mc::containers::ChunkUpdates empty;
    for (auto& [region, plan] : plans) {
        const auto name = region_file_name(region.first, region.second);
        const auto src_path = join_path(source_dir, name);
        const auto dst_path = join_path(region_dir, name);
        SavedRegion saved;
        std::string err;
        const int rc = read_saved_region(src_path, dst_path, saved, err);
        if (rc != MC_WS_OK) return ws_fail(stats, rc, "%s", err.c_str());
        plan.copy_source = saved.from_source;
        std::error_code equivalent_error;
        const bool in_place = src_path == dst_path ||
                              std::filesystem::equivalent(src_path, dst_path, equivalent_error);
        SavedRegion source;
        bool source_read = false;
        const auto baseline_for = [&](int cx, int cz) -> const SavedRegion* {
            if (saved.from_source || in_place || !chunk_slot_empty(saved.file, saved.exists, cx, cz)) {
                return &saved;
            }
            if (!source_read) {
                if (!read_whole_file(src_path, source.file, source.exists, err)) return nullptr;
                source_read = true;
            }
            return &source;
        };
        // For unchanged terrain, patch just the root long without copying
        // 24 sections, decoding palettes or reserializing arbitrary plugin NBT.
        for (const auto index : plan.time_indices) {
            const auto [cx, cz, ticks, needs_terrain] = captured.time_only[index];
            const auto* baseline = baseline_for(cx, cz);
            if (!baseline) return ws_fail(stats, MC_WS_ERR_IO, "%s", err.c_str());
            std::vector<std::uint8_t> nbt;
            const int load_rc = load_source_chunk_nbt(baseline->file, baseline->exists, cx, cz, nbt, err);
            if (load_rc != MC_WS_OK) return ws_fail(stats, load_rc, "%s", err.c_str());
            if (!mc::anvil::put_inhabited_time(nbt, ticks)) {
                return ws_fail(stats, MC_WS_ERR_CORRUPT, "chunk (%d,%d): invalid InhabitedTime", cx, cz);
            }
            plan.terrain.push_back({{cx, cz}, std::move(nbt)});
        }
        for (const auto index : plan.captured_indices) {
            const auto& coordinate = captured.chunks[index];
            const auto [cx, cz] = coordinate;
            const auto update = captured.container_updates.find(coordinate);
            const auto& updates = update == captured.container_updates.end() ? empty : update->second;
            const auto completion = mc::store_detail::flat_completion(s, cx, cz);
            const auto* input = baseline_for(cx, cz);
            if (!input) return ws_fail(stats, MC_WS_ERR_IO, "%s", err.c_str());
            const auto& baseline = *input;
            const bool missing_output_slot = input == &source;
            const bool copied_to_output = !in_place && !saved.from_source && !missing_output_slot;
            TagOwner root;
            std::uint64_t replaced = 0;
            BlockDiff diff;
            const int rewrite_rc = rewrite_chunk_node(s, cx, cz, captured.block_states[index],
                baseline.file, baseline.exists, updates, captured.extras[index].changed(), completion,
                mc::store_detail::flat_preset(s), copied_to_output, &root.t, &replaced, diff, err);
            if (rewrite_rc != MC_WS_OK) {
                return ws_fail(stats, rewrite_rc, "chunk (%d,%d): %s", cx, cz, err.c_str());
            }
            // The rewritten tree and light diff own everything used after this point.
            captured.block_states[index] = {};
            if (root.t) {
                if (!apply_chunk_extras(root.t, captured.extras[index])) {
                    return ws_fail(stats, MC_WS_ERR_DATA, "chunk (%d,%d): metadata write failed", cx, cz);
                }
                std::vector<std::uint8_t> nbt;
                if (!w_serialize(root.t, nbt)) {
                    return ws_fail(stats, MC_WS_ERR_DATA, "chunk (%d,%d): NBT serialize failed", cx, cz);
                }
                plan.terrain.push_back({coordinate, std::move(nbt)});
                stats->sections_replaced += replaced;
                collect_light_targets(coordinate, diff, light_targets);
            } else if (missing_output_slot) {
                std::vector<std::uint8_t> nbt;
                const int load_rc = load_source_chunk_nbt(baseline.file, baseline.exists, cx, cz, nbt, err);
                if (load_rc != MC_WS_OK) return ws_fail(stats, load_rc, "%s", err.c_str());
                plan.terrain.push_back({coordinate, std::move(nbt)});
            }
        }
    }
    const int light_rc = plan_light_invalidations(plans, light_targets, source_dir, region_dir, stats);
    if (light_rc != MC_WS_OK) return light_rc;

    // Invalidate all cross-region neighbors before publishing changed terrain. A
    // failed save or a restart between commits can leave dirty light on unchanged
    // terrain, but cannot leave trusted old light next to newly published terrain.
    for (const auto& [region, plan] : plans) {
        if (plan.cross_region_light.empty()) continue;
        const auto name = region_file_name(region.first, region.second);
        const int rc = commit_planned_edits(plan.cross_region_light, join_path(region_dir, name),
                                           join_path(source_dir, name), compression, stats);
        if (rc != MC_WS_OK) return rc;
    }
    for (const auto& [region, plan] : plans) {
        const auto name = region_file_name(region.first, region.second);
        const auto src_path = join_path(source_dir, name);
        const auto dst_path = join_path(region_dir, name);
        if (!plan.terrain.empty() || (plan.copy_source && plan.cross_region_light.empty())) {
            const int rc = commit_planned_edits(plan.terrain, dst_path, src_path, compression, stats);
            if (rc != MC_WS_OK) return rc;
        }
        std::error_code ec;
        if (src_path == dst_path || std::filesystem::equivalent(src_path, dst_path, ec)) {
            for (const auto index : plan.captured_indices) {
                const auto [cx, cz] = captured.chunks[index];
                mc::store_detail::flat_saved(s, cx, cz);
            }
        }
    }
    return MC_WS_OK;
}

// 模组方块侧车（第 25 轮）：region 写回成功后，按本次保存的区块重建侧车条目；
// 未保存区块保留旧条目（可能未装载，只能沿用旧快照）。旧文件不可读时不覆盖。
void update_modblocks_sidecar(const char* region_dir,
                              const std::vector<std::pair<int, int>>& saved_chunks_vec,
                              const std::vector<mc::modblocks::Entry>& entries) {
    if (region_dir == nullptr || region_dir[0] == '\0') {
        return;
    }
    const std::string sidecar = mc::modblocks::sidecar_path_for_region_dir(region_dir);
    std::error_code exists_ec;
    const bool old_exists = std::filesystem::exists(sidecar, exists_ec);
    std::vector<mc::modblocks::Entry> old;
    std::string load_err;
    if (!mc::modblocks::load(sidecar, old, load_err)) {
        std::fprintf(stderr, "[modblocks] 侧车读取失败（保留旧文件不覆盖）: %s\n",
                     load_err.c_str());
        return;
    }
    std::set<std::pair<int, int>> saved;
    for (const auto& c : saved_chunks_vec) {
        saved.emplace(c.first, c.second);
    }
    std::vector<mc::modblocks::Entry> merged;
    merged.reserve(old.size() + entries.size());
    for (auto& e : old) {
        if (saved.find({e.cx, e.cz}) == saved.end()) {
            merged.push_back(std::move(e));
        }
    }
    for (const auto& e : entries) {
        merged.push_back(e);
    }
    if (merged.empty() && !old_exists) {
        return;
    }
    std::string save_err;
    if (!mc::modblocks::save(sidecar, merged, save_err)) {
        std::fprintf(stderr,
                     "[modblocks] 侧车写回失败（本次保存的模组方块重启后不可恢复）: %s\n",
                     save_err.c_str());
    } else if (!merged.empty()) {
        std::fprintf(stderr, "[modblocks] 侧车已写回 %zu 个模组方块 -> %s\n",
                     merged.size(), sidecar.c_str());
    }
}

int save_chunks_grouped(mc_chunk_store* s, const char* region_dir, int compression,
                        const std::vector<ChunkCoordinate>& chunk_list, mc_ws_stats* stats) {
    for (const auto& [cx, cz] : chunk_list) {
        if (!coord_valid(cx, cz)) {
            return ws_fail(stats, MC_WS_ERR_BOUNDS,
                           "chunk coordinate (%d,%d) out of range", cx, cz);
        }
    }
    std::lock_guard save_guard(g_store_save_mutex);
    SaveCapture captured{s, chunk_list, {}, {}, {}, {}};
    captured.container_updates = mc::containers::capture_for_save(s, &captured,
        [](void* context) -> std::span<const ChunkCoordinate> {
            auto& capture = *static_cast<SaveCapture*>(context);
            capture.copy_states();
            return capture.chunks;
        });
    const int save_rc = write_captured_chunks(s, region_dir, compression, captured, stats);
    if (save_rc == MC_WS_OK) {
        update_modblocks_sidecar(region_dir, chunk_list, captured.mod_blocks);
    }
    return save_rc;
}

int collect_loaded_chunks(mc_chunk_store* s, int rx, int rz,
                          std::vector<std::pair<int, int>>& out) {
    int cx0 = 0, cz0 = 0, cx1 = 0, cz1 = 0;
    if (!mc_store_chunk_bounds(s, &cx0, &cz0, &cx1, &cz1)) {
        return MC_WS_ERR_DATA;
    }
    const int cx_lo = std::max(rx * 32, cx0);
    const int cx_hi = std::min((rx + 1) * 32, cx1);
    const int cz_lo = std::max(rz * 32, cz0);
    const int cz_hi = std::min((rz + 1) * 32, cz1);
    for (int cz = cz_lo; cz < cz_hi; ++cz) {
        for (int cx = cx_lo; cx < cx_hi; ++cx) {
            if (mc_store_has_chunk(s, cx, cz)) {
                out.emplace_back(cx, cz);
            }
        }
    }
    return MC_WS_OK;
}

}  // namespace

// ============================================================================
#include "classic_754.inl"

// 低层 region API
// ============================================================================
extern "C" mc_ws_region* mc_ws_region_open(const char* path, int compression,
                                           mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (path == nullptr || path[0] == '\0') {
        ws_fail(out, MC_WS_ERR_ARG, "region path is empty");
        return nullptr;
    }
    if (!compression_valid(compression)) {
        ws_fail(out, MC_WS_ERR_ARG, "invalid compression type (1=gzip 2=zlib 3=none)");
        return nullptr;
    }
    auto* img = new (std::nothrow) mc_ws_region();
    if (img == nullptr) {
        ws_fail(out, MC_WS_ERR_IO, "out of memory opening region");
        return nullptr;
    }
    std::string err;
    const int rc = region_open_image(path, std::string(), compression, *img, err);
    if (rc != MC_WS_OK) {
        ws_fail(out, rc, "%s", err.c_str());
        delete img;
        return nullptr;
    }
    return img;
}

extern "C" void mc_ws_region_close(mc_ws_region* r) {
    delete r;
}

extern "C" int mc_ws_region_put_raw(mc_ws_region* r, int cx, int cz,
                                    const std::uint8_t* nbt, std::size_t nbt_len,
                                    std::int64_t timestamp, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    if (r == nullptr) {
        return ws_fail(out, MC_WS_ERR_ARG, "region handle is null");
    }
    mc_ws_chunk_edit edit{};
    edit.cx = cx;
    edit.cz = cz;
    edit.nbt = nbt;
    edit.nbt_len = nbt_len;
    edit.timestamp = timestamp;
    std::string err;
    const int rc = region_apply_edit(*r, edit, out, err);
    if (rc != MC_WS_OK) {
        return ws_fail(out, rc, "%s", err.c_str());
    }
    return MC_WS_OK;
}

extern "C" int mc_ws_region_delete_slot(mc_ws_region* r, int cx, int cz,
                                        mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    if (r == nullptr) {
        return ws_fail(out, MC_WS_ERR_ARG, "region handle is null");
    }
    mc_ws_chunk_edit edit{};
    edit.cx = cx;
    edit.cz = cz;
    edit.nbt = nullptr;
    edit.nbt_len = 0;
    edit.timestamp = -1;
    std::string err;
    const int rc = region_apply_edit(*r, edit, out, err);
    if (rc != MC_WS_OK) {
        return ws_fail(out, rc, "%s", err.c_str());
    }
    return MC_WS_OK;
}

extern "C" int mc_ws_region_slot_present(const mc_ws_region* r, int cx, int cz) {
    if (r == nullptr || !coord_valid(cx, cz)) {
        return -1;
    }
    return r->slots[static_cast<std::size_t>(slot_of(cx, cz))].present ? 1 : 0;
}

extern "C" int mc_ws_region_commit(mc_ws_region* r, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    if (r == nullptr) {
        return ws_fail(out, MC_WS_ERR_ARG, "region handle is null");
    }
    std::uint64_t preserved = 0;
    for (const WsSlot& s : r->slots) {
        if (s.present && !s.edited) {
            ++preserved;
        }
    }
    out->chunks_preserved += preserved;
    std::string err;
    const int rc = region_commit(*r, &out->bytes_out, err);
    if (rc != MC_WS_OK) {
        return ws_fail(out, rc, "%s", err.c_str());
    }
    return MC_WS_OK;
}

// ============================================================================
// 批量编辑
// ============================================================================
extern "C" int mc_world_save_edits(const char* region_path,
                                   const mc_ws_chunk_edit* edits, std::size_t n_edits,
                                   int compression, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (region_path == nullptr || region_path[0] == '\0') {
        return ws_fail(out, MC_WS_ERR_ARG, "region path is empty");
    }
    if (n_edits > kSlotCount) {
        return ws_fail(out, MC_WS_ERR_BOUNDS,
                       "chunk edit count %zu exceeds %zu slots per region", n_edits,
                       kSlotCount);
    }
    if (n_edits > 0 && edits == nullptr) {
        return ws_fail(out, MC_WS_ERR_ARG, "edits is null");
    }
    if (path_is_fixture(region_path)) {
        return ws_fail(out, MC_WS_ERR_ARG,
                       "refusing to write into fixture world-20261209 (case-insensitive)");
    }
    return region_write_edits(region_path, std::string(), edits, n_edits, compression,
                              out);
}

// ============================================================================
// store 写回
// ============================================================================
extern "C" int mc_world_save_chunk(struct mc_chunk_store* s, const char* region_dir,
                                   int cx, int cz, int compression, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (s == nullptr || region_dir == nullptr || region_dir[0] == '\0') {
        return ws_fail(out, MC_WS_ERR_ARG, "invalid store/region_dir");
    }
    if (path_is_fixture(region_dir)) {
        return ws_fail(out, MC_WS_ERR_ARG,
                       "refusing to write into fixture world-20261209 (case-insensitive)");
    }
    if (!coord_valid(cx, cz)) {
        return ws_fail(out, MC_WS_ERR_BOUNDS, "chunk coordinate (%d,%d) out of range",
                       cx, cz);
    }
    if (!mc_store_has_chunk(s, cx, cz)) {
        return ws_fail(out, MC_WS_ERR_DATA, "chunk (%d,%d) is not loaded in store", cx, cz);
    }
    const int wrc = check_store_writeable(s, out);
    if (wrc != MC_WS_OK) {
        return wrc;
    }
    std::vector<std::pair<int, int>> chunks{{cx, cz}};
    return save_chunks_grouped(s, region_dir, compression, chunks, out);
}

extern "C" int mc_world_save_region_from_store(struct mc_chunk_store* s,
                                               const char* region_dir, int rx, int rz,
                                               int compression, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (s == nullptr || region_dir == nullptr || region_dir[0] == '\0') {
        return ws_fail(out, MC_WS_ERR_ARG, "invalid store/region_dir");
    }
    if (path_is_fixture(region_dir)) {
        return ws_fail(out, MC_WS_ERR_ARG,
                       "refusing to write into fixture world-20261209 (case-insensitive)");
    }
    const int wrc = check_store_writeable(s, out);
    if (wrc != MC_WS_OK) {
        return wrc;
    }
    std::vector<std::pair<int, int>> loaded;
    const int rc = collect_loaded_chunks(s, rx, rz, loaded);
    if (rc != MC_WS_OK) {
        return ws_fail(out, rc, "store has no loaded chunk bounds");
    }
    if (loaded.empty()) {
        return ws_fail(out, MC_WS_ERR_DATA,
                       "region (%d,%d) has no loaded chunks in store", rx, rz);
    }
    return save_chunks_grouped(s, region_dir, compression, loaded, out);
}

extern "C" int mc_world_save_all(struct mc_chunk_store* s, const char* region_dir,
                                 int compression, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (s == nullptr || region_dir == nullptr || region_dir[0] == '\0') {
        return ws_fail(out, MC_WS_ERR_ARG, "invalid store/region_dir");
    }
    if (path_is_fixture(region_dir)) {
        return ws_fail(out, MC_WS_ERR_ARG,
                       "refusing to write into fixture world-20261209 (case-insensitive)");
    }
    const int wrc = check_store_writeable(s, out);
    if (wrc != MC_WS_OK) {
        return wrc;
    }
    int cx0 = 0, cz0 = 0, cx1 = 0, cz1 = 0;
    if (!mc_store_chunk_bounds(s, &cx0, &cz0, &cx1, &cz1)) {
        return ws_fail(out, MC_WS_ERR_DATA, "store has no loaded chunks");
    }
    std::vector<std::pair<int, int>> loaded;
    for (int cz = cz0; cz < cz1; ++cz) {
        for (int cx = cx0; cx < cx1; ++cx) {
            if (mc_store_has_chunk(s, cx, cz)) {
                loaded.emplace_back(cx, cz);
            }
        }
    }
    if (loaded.empty()) {
        return ws_fail(out, MC_WS_ERR_DATA, "store has no loaded chunks");
    }
    return save_chunks_grouped(s, region_dir, compression, loaded, out);
}

extern "C" int mc_world_save_new_chunk(const char* region_dir, int cx, int cz,
                                       const std::uint16_t* states, std::size_t state_count,
                                       int compression, std::int32_t data_version,
                                       std::int64_t timestamp, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (region_dir == nullptr || region_dir[0] == '\0') {
        return ws_fail(out, MC_WS_ERR_ARG, "region_dir is empty");
    }
    if (path_is_fixture(region_dir)) {
        return ws_fail(out, MC_WS_ERR_ARG,
                       "refusing to write into fixture world-20261209 (case-insensitive)");
    }
    if (!coord_valid(cx, cz)) {
        return ws_fail(out, MC_WS_ERR_BOUNDS, "chunk coordinate (%d,%d) out of range",
                       cx, cz);
    }
    if (states != nullptr &&
        state_count != static_cast<std::size_t>(kSections) * kBlocksPerSec) {
        return ws_fail(out, MC_WS_ERR_ARG,
                       "states length %zu != %d x %u (98304)", state_count, kSections,
                       static_cast<unsigned>(kBlocksPerSec));
    }
    TagOwner root;
    std::string err;
    const int brc = build_new_chunk_node(cx, cz, states, state_count, data_version,
                                         &root.t, err);
    if (brc != MC_WS_OK) {
        return ws_fail(out, brc, "%s", err.c_str());
    }
    std::vector<std::uint8_t> nbt;
    if (!w_serialize(root.t, nbt)) {
        return ws_fail(out, MC_WS_ERR_DATA, "NBT serialize failed for new chunk");
    }
    mc_ws_chunk_edit edit{};
    edit.cx = cx;
    edit.cz = cz;
    edit.nbt = nbt.data();
    edit.nbt_len = nbt.size();
    edit.timestamp = timestamp;
    const std::string path = join_path(region_dir, region_file_name(region_of(cx),
                                                                    region_of(cz)));
    const int rc = region_write_edits(path, std::string(), &edit, 1, compression, out);
    if (rc != MC_WS_OK) {
        return rc;
    }
    out->sections_replaced += static_cast<std::uint64_t>(kSections);
    return MC_WS_OK;
}

extern "C" int mc_world_delete_chunk(const char* region_dir, int cx, int cz,
                                     mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (region_dir == nullptr || region_dir[0] == '\0') {
        return ws_fail(out, MC_WS_ERR_ARG, "region_dir is empty");
    }
    if (path_is_fixture(region_dir)) {
        return ws_fail(out, MC_WS_ERR_ARG,
                       "refusing to write into fixture world-20261209 (case-insensitive)");
    }
    if (!coord_valid(cx, cz)) {
        return ws_fail(out, MC_WS_ERR_BOUNDS, "chunk coordinate (%d,%d) out of range",
                       cx, cz);
    }
    mc_ws_chunk_edit edit{};
    edit.cx = cx;
    edit.cz = cz;
    edit.nbt = nullptr;
    edit.nbt_len = 0;
    edit.timestamp = -1;
    const std::string path = join_path(region_dir, region_file_name(region_of(cx),
                                                                    region_of(cz)));
    return region_write_edits(path, std::string(), &edit, 1, MC_WS_COMPRESS_ZLIB, out);
}

// ============================================================================
// 卸载刷盘（脏集合）
// ============================================================================
struct mc_world_saver {
    mc_chunk_store* store = nullptr;
    std::string region_dir;
    int compression = MC_WS_COMPRESS_ZLIB;
    std::set<std::pair<int, int>> dirty;
};

extern "C" mc_world_saver* mc_world_saver_create(struct mc_chunk_store* s,
                                                 const char* region_dir, int compression) {
    if (s == nullptr || region_dir == nullptr || region_dir[0] == '\0') {
        return nullptr;
    }
    if (!compression_valid(compression)) {
        return nullptr;
    }
    auto* sv = new (std::nothrow) mc_world_saver();
    if (sv == nullptr) {
        return nullptr;
    }
    sv->store = s;
    sv->region_dir = region_dir;
    sv->compression = compression;
    return sv;
}

extern "C" void mc_world_saver_destroy(mc_world_saver* sv) {
    delete sv;
}

extern "C" int mc_world_saver_mark_dirty(mc_world_saver* sv, int cx, int cz) {
    if (sv == nullptr) {
        return MC_WS_ERR_ARG;
    }
    if (!coord_valid(cx, cz)) {
        return MC_WS_ERR_BOUNDS;
    }
    sv->dirty.insert({cx, cz});
    return MC_WS_OK;
}

extern "C" std::uint64_t mc_world_saver_dirty_count(const mc_world_saver* sv) {
    return sv != nullptr ? static_cast<std::uint64_t>(sv->dirty.size()) : 0U;
}

extern "C" int mc_world_saver_flush(mc_world_saver* sv, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (sv == nullptr || sv->store == nullptr) {
        return ws_fail(out, MC_WS_ERR_ARG, "saver is null");
    }
    if (sv->dirty.empty()) {
        return MC_WS_OK;
    }
    const int wrc = check_store_writeable(sv->store, out);
    if (wrc != MC_WS_OK) {
        return wrc;
    }
    std::vector<std::pair<int, int>> list(sv->dirty.begin(), sv->dirty.end());
    for (const auto& c : list) {
        if (!mc_store_has_chunk(sv->store, c.first, c.second)) {
            char msg[256];
            std::snprintf(msg, sizeof(msg),
                          "dirty chunk (%d,%d) no longer loaded before flush "
                          "(would lose data; flush before unload)",
                          c.first, c.second);
            return ws_fail(out, MC_WS_ERR_DATA, "%s", msg);
        }
    }
    const int rc = save_chunks_grouped(sv->store, sv->region_dir.c_str(),
                                       sv->compression, list, out);
    if (rc != MC_WS_OK) {
        return rc;  // 脏集合保留（可重试）
    }
    sv->dirty.clear();
    return MC_WS_OK;
}

extern "C" int mc_world_saver_flush_all(mc_world_saver* sv, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (sv == nullptr || sv->store == nullptr) {
        return ws_fail(out, MC_WS_ERR_ARG, "saver is null");
    }
    const int rc = mc_world_save_all(sv->store, sv->region_dir.c_str(), sv->compression,
                                     out);
    if (rc == MC_WS_OK) {
        sv->dirty.clear();
    }
    return rc;
}

// ============================================================================
// 进程级脏区块登记（P0 持久化接线）
//
// 单例（进程级）：一台宿主只有一个权威 store，网络连接线程（放块/破块/红石）
// 与交主 tick 线程（方块刻引擎）都会 mark，因此用 mutex 保护；flush 只在停服
// 清理链 / Java World.save()（tick 线程）显式调用，不在 tick 循环里。
// ============================================================================
namespace {
std::mutex g_dirty_mutex;
// B2：键 = (dimension, cx, cz)。旧 API 一律按维度 0（overworld）或当前 store 维度。
using DirtyKey = std::tuple<int, int, int>;
std::set<DirtyKey> g_dirty_chunks;

// 块坐标 -> 区块坐标（floor 除法；负数正确：-1 >> 4 == -1）。
int chunk_of_block(int c) { return c >> 4; }
int current_dirty_dim() {
    const int d = mc_store_dimension(mc_store_current());
    return d >= 0 && d <= 2 ? d : 0;
}
}  // namespace

void mc::worldsave::mark_dirty_chunks(std::span<const std::pair<int, int>> chunks) {
    mark_dirty_chunks(0, chunks);
}

void mc::worldsave::mark_dirty_chunks(int dimension, std::span<const std::pair<int, int>> chunks) {
    std::set<DirtyKey> pending;
    for (const auto& c : chunks) pending.emplace(dimension, c.first, c.second);
    std::lock_guard guard(g_dirty_mutex);
    g_dirty_chunks.merge(pending);
}

void mc::worldsave::publish_dirty_chunk(int cx, int cz, void* context,
                                        void (*publish)(void*) noexcept) {
    std::lock_guard guard(g_dirty_mutex);
    g_dirty_chunks.emplace(0, cx, cz);
    publish(context);
}

extern "C" int mc_world_dirty_mark_chunk_dim(int dim, int cx, int cz) {
    if (dim < 0 || dim > 2 || !coord_valid(cx, cz)) {
        return MC_WS_ERR_BOUNDS;
    }
    std::lock_guard<std::mutex> guard(g_dirty_mutex);
    g_dirty_chunks.emplace(dim, cx, cz);
    return MC_WS_OK;
}

extern "C" int mc_world_dirty_mark_chunk(int cx, int cz) {
    return mc_world_dirty_mark_chunk_dim(current_dirty_dim(), cx, cz);
}

extern "C" int mc_world_dirty_mark_block_dim(int dim, int x, int y, int z) {
    (void)y;  // 区块只按 (x,z) 分块
    return mc_world_dirty_mark_chunk_dim(dim, chunk_of_block(x), chunk_of_block(z));
}

extern "C" int mc_world_dirty_mark_block(int x, int y, int z) {
    return mc_world_dirty_mark_block_dim(current_dirty_dim(), x, y, z);
}

extern "C" std::uint64_t mc_world_dirty_count(void) {
    std::lock_guard<std::mutex> guard(g_dirty_mutex);
    return static_cast<std::uint64_t>(g_dirty_chunks.size());
}

extern "C" std::uint64_t mc_world_dirty_count_dim(int dim) {
    std::lock_guard<std::mutex> guard(g_dirty_mutex);
    std::uint64_t n = 0;
    for (const auto& c : g_dirty_chunks) {
        if (std::get<0>(c) == dim) ++n;
    }
    return n;
}

extern "C" void mc_world_dirty_clear(void) {
    std::lock_guard<std::mutex> guard(g_dirty_mutex);
    g_dirty_chunks.clear();
}

extern "C" std::size_t mc_world_dirty_snapshot_dim(int dim, int* cx, int* cz, std::size_t cap) {
    std::lock_guard<std::mutex> guard(g_dirty_mutex);
    std::size_t total = 0;
    for (const auto& c : g_dirty_chunks) {
        if (std::get<0>(c) == dim) ++total;
    }
    if (cx == nullptr || cz == nullptr || cap == 0U) {
        return total;
    }
    std::size_t n = 0U;
    for (const auto& c : g_dirty_chunks) {
        if (std::get<0>(c) != dim) continue;
        if (n >= cap) {
            break;
        }
        cx[n] = std::get<1>(c);
        cz[n] = std::get<2>(c);
        ++n;
    }
    return n;
}

extern "C" std::size_t mc_world_dirty_snapshot(int* cx, int* cz, std::size_t cap) {
    return mc_world_dirty_snapshot_dim(0, cx, cz, cap);
}

// Java 直写通知环 -> 脏区块登记（布局与 bridge/store.h 的冻结契约逐字段一致：
//   +0 magic("MCCMDRG1") +8 abi +16 capacity +24 head +32 tail +40 dropped +48/56 保留
//   +64 记录区，每条 32B：+0 u32 x +4 u32 y +8 u32 z +12 new +16 old +20 flags +24 u64 seq
// 这里只读 [head, tail)（不推进 head —— 随后由 store 的 drain 正常消费）。
extern "C" std::uint64_t mc_world_dirty_mark_from_ring(void) {
    std::uint64_t* const ring = mc_store_cmd_ring();
    if (ring == nullptr) {
        return 0;
    }
    using word_ref = std::atomic_ref<std::uint64_t>;
    constexpr std::uint64_t kMagic = 0x4D43434D44524731ULL;  // "MCCMDRG1"
    constexpr std::uint64_t kAbi = 1ULL;
    constexpr std::size_t kHeaderWords = 8U;   // 64 B 头
    constexpr std::size_t kRecordWords = 4U;   // 32 B 记录
    if (word_ref(ring[0]).load(std::memory_order_acquire) != kMagic) {
        return 0;  // 未初始化
    }
    if (word_ref(ring[1]).load(std::memory_order_relaxed) != kAbi) {
        return 0;
    }
    const std::uint64_t cap = word_ref(ring[2]).load(std::memory_order_relaxed);
    if (cap == 0U || cap > (1ULL << 24)) {
        return 0;
    }
    std::uint64_t head = word_ref(ring[3]).load(std::memory_order_relaxed);
    const std::uint64_t tail = word_ref(ring[4]).load(std::memory_order_acquire);
    if (tail <= head) {
        return 0;
    }
    std::uint64_t avail = tail - head;
    if (avail > cap) {
        head = tail - cap;  // 生产者越过容量（防御）：只标记最近 cap 条
        avail = cap;
    }
    std::uint64_t marked = 0;
    for (std::uint64_t i = 0; i < avail; ++i) {
        std::uint64_t* const rec =
            ring + kHeaderWords +
            static_cast<std::size_t>((head + i) % cap) * kRecordWords;
        const std::uint64_t w0 = word_ref(rec[0]).load(std::memory_order_relaxed);
        const std::uint64_t w1 = word_ref(rec[1]).load(std::memory_order_relaxed);
        const auto flags = static_cast<std::uint32_t>(
            word_ref(rec[2]).load(std::memory_order_relaxed) >> 32);
        if ((flags & mc::net::kCmdRingFlagKindMask) == mc::net::kCmdRingFlagDropGuard) {
            continue;
        }
        const int x = static_cast<int>(static_cast<std::uint32_t>(w0 & 0xFFFFFFFFULL));
        const int z = static_cast<int>(
            static_cast<std::uint32_t>(w1 & 0xFFFFFFFFULL));
        if (mc_world_dirty_mark_block(x, 0, z) == MC_WS_OK) {
            ++marked;
        }
    }
    return marked;
}

extern "C" int mc_world_dirty_flush(struct mc_chunk_store* s, const char* region_dir,
                                    int compression, mc_ws_stats* out) {
    mc_ws_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_stats{};
    if (s == nullptr || region_dir == nullptr || region_dir[0] == '\0') {
        return ws_fail(out, MC_WS_ERR_ARG, "invalid store/region_dir for dirty flush");
    }
    if (!compression_valid(compression)) {
        return ws_fail(out, MC_WS_ERR_ARG,
                       "invalid compression type (1=gzip 2=zlib 3=none)");
    }
    std::lock_guard save_guard(g_store_save_mutex);
    const int store_dim = mc_store_dimension(s) >= 0 ? mc_store_dimension(s) : 0;
    struct DirtyCapture {
        SaveCapture data;
        std::set<DirtyKey> selected;
        std::vector<ChunkCoordinate> loaded;
        std::vector<mc::chunkdata::TimeUpdate> activity;
        bool saved = false;
        int dim = 0;

        ~DirtyCapture() {
            if (!saved && !selected.empty()) {
                std::lock_guard dirty_guard(g_dirty_mutex);
                g_dirty_chunks.merge(selected);
            }
        }
    } capture{{s, {}, {}, {}, {}, {}}, {}, {}, {}, false, store_dim};
    try {
        capture.data.container_updates = mc::containers::capture_for_save(s, &capture,
            [](void* context) -> std::span<const ChunkCoordinate> {
                auto& pending = *static_cast<DirtyCapture*>(context);
                // Managed writers take repository_mutex before marking dirty. Reverse
                // ordering here would deadlock and separate one transaction from its marks.
                {
                    std::lock_guard dirty_guard(g_dirty_mutex);
                    for (auto it = g_dirty_chunks.begin(); it != g_dirty_chunks.end();) {
                        if (std::get<0>(*it) == pending.dim) {
                            pending.selected.insert(*it);
                            it = g_dirty_chunks.erase(it);
                        } else {
                            ++it;
                        }
                    }
                }
                pending.loaded.reserve(pending.selected.size());
                for (const auto& key : pending.selected) {
                    const int cx = std::get<1>(key);
                    const int cz = std::get<2>(key);
                    if (mc_store_has_chunk(pending.data.store, cx, cz)) {
                        pending.loaded.push_back({cx, cz});
                    }
                }
                pending.activity = mc::chunkdata::capture_activity(pending.data.store);
                for (const auto& time : pending.activity) {
                    if (pending.selected.contains({pending.dim, time.cx, time.cz})) continue;
                    if (time.needs_terrain) pending.loaded.emplace_back(time.cx, time.cz);
                    else pending.data.time_only.push_back(time);
                }
                pending.data.chunks = pending.loaded;
                pending.data.copy_states();
                return pending.data.chunks;
            });
        for (const auto& key : capture.selected) {
            const int cx = std::get<1>(key);
            const int cz = std::get<2>(key);
            if (!mc_store_has_chunk(s, cx, cz)) {
                std::fprintf(stderr,
                             "[worldsave] 脏区块 (%d,%d) 已不在 store 中装载，跳过写回\n",
                             cx, cz);
            }
        }
        if (!capture.loaded.empty()) {
            const int writable = check_store_writeable(s, out);
            if (writable != MC_WS_OK) return writable;
        }
        if (!capture.loaded.empty() || !capture.data.time_only.empty()) {
            const int result = write_captured_chunks(s, region_dir, compression, capture.data, out);
            if (result != MC_WS_OK) return result;
            // 模组方块侧车（第 25 轮）：shutdown 走本路径（mc_world_dirty_flush），
            // 与 region 写回同一事务后重建侧车条目。
            if (!capture.loaded.empty()) {
                update_modblocks_sidecar(region_dir, capture.loaded, capture.data.mod_blocks);
            }
            // Exporting to another directory never makes the resident source current.
            std::error_code ec;
            const char* source = mc_store_source_dir(s);
            if (!capture.activity.empty() && source &&
                (std::strcmp(source, region_dir) == 0 || std::filesystem::equivalent(source, region_dir, ec))) {
                mc::chunkdata::acknowledge_activity(s, capture.activity);
            }
        }
        capture.saved = true;
        return MC_WS_OK;
    } catch (const std::bad_alloc&) {
        return ws_fail(out, MC_WS_ERR_DATA, "out of memory in dirty save");
    }
}

// ============================================================================
// level.dat 安全写回
// ============================================================================
namespace {

struct LdFieldDesc {
    const char* name;
    int32_t set;
    std::int64_t value;
    std::uint8_t canonical_kind;
};

void ld_set_error(mc_ws_leveldat_stats* out, int code, const char* fmt, ...) {
    if (out == nullptr) {
        return;
    }
    out->code = code;
    va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(out->error, sizeof(out->error), fmt, ap);
    va_end(ap);
}

bool ld_find_data(mc_nbt_tag* root, mc_nbt_tag** data) {
    *data = nullptr;
    if (root == nullptr || mc_nbt_type(root) != MC_NBT_COMPOUND) {
        return false;
    }
    mc_nbt_tag* d = w_find(root, "Data");
    if (d == nullptr || mc_nbt_type(d) != MC_NBT_COMPOUND) {
        return false;
    }
    *data = d;
    return true;
}

// 校验一组原始标签名在新树里全部仍在；返回保留数。
std::int32_t ld_count_preserved(mc_nbt_tag* data,
                                const std::vector<std::string>& names) {
    std::int32_t preserved = 0;
    for (const std::string& n : names) {
        if (w_find(data, n.c_str()) != nullptr) {
            ++preserved;
        }
    }
    return preserved;
}

constexpr const char* kAdvanceTime = "minecraft:advance_time";
constexpr const char* kSpawnDimension = "minecraft:overworld";
constexpr const char* kLegacySpawnCoords[] = {"SpawnX", "SpawnY", "SpawnZ"};

// Update the nested record in place: addons may attach unknown tags under spawn.
// Legacy fields take priority in old readers, so keep any that exist consistent.
bool ld_patch_spawn(mc_nbt_tag* data, const mc_ws_spawn_patch& patch, std::int32_t& added) {
    auto* spawn = w_find(data, "spawn");
    if (!spawn) {
        if (!w_add(data, mc_nbt_new_compound("spawn"))) return false;
        spawn = w_find(data, "spawn");
        ++added;
    }
    if (mc_nbt_type(spawn) != MC_NBT_COMPOUND ||
        !w_set_child(spawn, mc_nbt_new_int_array("pos", patch.spawn_pos, 3)) ||
        !w_set_child(spawn, mc_nbt_new_float("yaw", patch.spawn_yaw)) ||
        !w_set_child(spawn, mc_nbt_new_float("pitch", patch.spawn_pitch)) ||
        !w_set_child(spawn, mc_nbt_new_string("dimension", kSpawnDimension))) return false;
    if (!w_find(data, "paperSpawnDimension")) ++added;
    if (!w_set_child(data, mc_nbt_new_string("paperSpawnDimension", kSpawnDimension))) return false;
    for (int i = 0; i < 3; ++i) {
        const char* key = kLegacySpawnCoords[i];
        if (w_find(data, key) && !w_set_child(data, mc_nbt_new_int(key, patch.spawn_pos[i]))) return false;
    }
    return !w_find(data, "SpawnAngle") ||
           w_set_child(data, mc_nbt_new_float("SpawnAngle", patch.spawn_yaw));
}

bool ld_spawn_ok(mc_nbt_tag* data, const mc_ws_spawn_patch* requested) {
    if (!requested) return true;
    const auto& patch = *requested;
    const auto dimension_ok = [](mc_nbt_tag* tag) {
        const char* id = mc_nbt_get_string(tag);
        return id && std::strcmp(id, kSpawnDimension) == 0;
    };
    const auto angle_ok = [](const mc_nbt_tag* tag, float expected) {
        return tag && mc_nbt_type(tag) == MC_NBT_FLOAT && mc_nbt_get_double(tag, 0) == expected;
    };
    auto* spawn = w_find(data, "spawn");
    if (!spawn || !dimension_ok(w_find(spawn, "dimension")) ||
        !dimension_ok(w_find(data, "paperSpawnDimension")) ||
        !angle_ok(w_find(spawn, "yaw"), patch.spawn_yaw) ||
        !angle_ok(w_find(spawn, "pitch"), patch.spawn_pitch)) return false;
    const auto* pos = w_find(spawn, "pos");
    if (!pos || mc_nbt_type(pos) != MC_NBT_INT_ARRAY || mc_nbt_array_len(pos) != 3) return false;
    for (int i = 0; i < 3; ++i) {
        if (mc_nbt_array_at(pos, i, 0) != patch.spawn_pos[i]) return false;
        if (const auto* legacy = w_find(data, kLegacySpawnCoords[i])) {
            if (mc_nbt_type(legacy) != MC_NBT_INT || mc_nbt_get_int(legacy, 0) != patch.spawn_pos[i]) return false;
        }
    }
    const auto* angle = w_find(data, "SpawnAngle");
    return !angle || angle_ok(angle, patch.spawn_yaw);
}

bool ld_patch_advance_time(mc_nbt_tag* data, bool advance, std::int32_t& tags_added) {
    auto* rules = w_find(data, "game_rules");
    if (rules == nullptr) {
        TagOwner child(mc_nbt_new_compound("game_rules"));
        if (child.t == nullptr || !mc_nbt_append(data, child.t)) {
            return false;
        }
        // append moves the tag into the parent and deletes the input.
        (void)child.release();
        rules = w_find(data, "game_rules");
        if (!rules) return false;
        ++tags_added;
    }
    TagOwner value(mc_nbt_new_byte(kAdvanceTime, advance ? 1 : 0));
    if (value.t == nullptr || !mc_nbt_set(rules, value.t)) {
        return false;
    }
    (void)value.release();
    auto* legacy = w_find(data, "GameRules");
    if (legacy != nullptr && w_find(legacy, "doDaylightCycle") != nullptr) {
        TagOwner old_value(mc_nbt_new_string("doDaylightCycle", advance ? "true" : "false"));
        if (old_value.t == nullptr || !mc_nbt_set(legacy, old_value.t)) {
            return false;
        }
        (void)old_value.release();
    }
    return true;
}

bool ld_advance_time_ok(mc_nbt_tag* data, const mc_ws_leveldat_patch& patch) {
    if (!patch.set_advance_time) {
        return true;
    }
    std::int64_t got = 0;
    auto* rules = w_find(data, "game_rules");
    return rules != nullptr && w_get_i64(w_find(rules, kAdvanceTime), got)
           && got == (patch.advance_time != 0 ? 1 : 0);
}

// round 145：运行期 gamerules 写回 helper。只写新式 game_rules 复合（缺失时创建）；
// 已有数值键保持原 NBT 类型（w_set_i64），缺失键按规范类型添加（Byte/Int）。
bool ld_set_rule(mc_nbt_tag* data, const char* key, bool as_int, std::int64_t value,
                 std::int32_t& tags_added) {
    auto* rules = w_find(data, "game_rules");
    if (rules == nullptr) {
        TagOwner child(mc_nbt_new_compound("game_rules"));
        if (child.t == nullptr || !mc_nbt_append(data, child.t)) {
            return false;
        }
        (void)child.release();
        rules = w_find(data, "game_rules");
        if (!rules) return false;
        ++tags_added;
    } else if (mc_nbt_type(rules) != MC_NBT_COMPOUND) {
        return false;
    }
    auto* existing = w_find(rules, key);
    if (existing != nullptr) {
        const int type = mc_nbt_type(existing);
        if (type != MC_NBT_BYTE && type != MC_NBT_SHORT && type != MC_NBT_INT &&
            type != MC_NBT_LONG) {
            return false;
        }
        return w_set_i64(existing, value);
    }
    TagOwner n(mc_nbt_new_integer(key, as_int ? MC_NBT_INT : MC_NBT_BYTE, value));
    if (n.t == nullptr || !mc_nbt_set(rules, n.t)) {
        return false;
    }
    (void)n.release();
    return true;
}

bool ld_patch_gamerules(mc_nbt_tag* data, const mc_ws_leveldat_patch& patch,
                        const mc_ws_extra_rules* extra, std::int32_t& tags_added) {
    if (extra && extra->gameplay.present) {
        const auto& values = extra->gameplay;
        if (values.present & ~mc::rules::valid_mask) return false;
        for (unsigned i = 0; i < mc::rules::specs.size(); ++i) {
            if (!mc::rules::contains(values, i)) continue;
            const auto& spec = mc::rules::specs[i];
            const std::string key = std::string("minecraft:") + spec.path;
            if (!spec.valid(values.value[i]) ||
                !ld_set_rule(data, key.c_str(), spec.integer, values.value[i], tags_added)) return false;
        }
    }
    if (extra && extra->set_natural_regeneration &&
        !ld_set_rule(data, "minecraft:natural_health_regeneration", false,
                     extra->natural_regeneration != 0 ? 1 : 0, tags_added)) return false;
    if (extra && extra->set_fire_spread_radius &&
        (extra->fire_spread_radius < -1 ||
         !ld_set_rule(data, "minecraft:fire_spread_radius_around_player", true,
                      extra->fire_spread_radius, tags_added))) return false;
    if (!patch.set_gamerules) {
        return true;
    }
    const auto clamp_i = [](int32_t v) -> std::int64_t {
        if (v < 0) return 0;
        if (v > 4096) return 4096;
        return v;
    };
    if (!ld_set_rule(data, "minecraft:pvp", false, patch.gr_pvp != 0 ? 1 : 0, tags_added) ||
        !ld_set_rule(data, "minecraft:block_drops", false,
                     patch.gr_do_tile_drops != 0 ? 1 : 0, tags_added) ||
        !ld_set_rule(data, "minecraft:mob_drops", false,
                     patch.gr_do_mob_loot != 0 ? 1 : 0, tags_added) ||
        !ld_set_rule(data, "minecraft:spawn_mobs", false,
                     patch.gr_do_mob_spawning != 0 ? 1 : 0, tags_added) ||
        !ld_set_rule(data, "minecraft:random_tick_speed", true,
                     clamp_i(patch.gr_random_tick_speed), tags_added) ||
        !ld_set_rule(data, "minecraft:advance_weather", false,
                     patch.gr_do_weather_cycle != 0 ? 1 : 0, tags_added)) {
        return false;
    }
    // Old C callers may only have the boolean projection. Preserve an existing
    // exact radius (including -1) when those callers save an enabled rule.
    if (!extra || !extra->set_fire_spread_radius) {
        std::int64_t prior = 0;
        auto* rules = w_find(data, "game_rules");
        if (rules && mc_nbt_type(rules) == MC_NBT_COMPOUND) {
            auto* t = w_find(rules, "minecraft:fire_spread_radius_around_player");
            if (t) (void)w_get_i64(t, prior);
        }
        const auto radius = patch.gr_do_fire_tick == 0 ? 0
                : (prior == -1 || (prior > 0 && prior <= INT32_MAX)) ? prior : 128;
        if (!ld_set_rule(data, "minecraft:fire_spread_radius_around_player", true, radius,
                         tags_added)) return false;
    }
    if (!ld_set_rule(data, "minecraft:keep_inventory", false,
                     patch.gr_keep_inventory != 0 ? 1 : 0, tags_added) ||
        !ld_set_rule(data, "minecraft:immediate_respawn", false,
                     patch.gr_immediate_respawn != 0 ? 1 : 0, tags_added)) {
        return false;
    }
    std::int64_t max_blocks = patch.gr_max_block_modifications;
    if (max_blocks < 1) {
        max_blocks = 1;
    }
    if (!ld_set_rule(data, "minecraft:max_block_modifications", true, max_blocks,
                     tags_added)) {
        return false;
    }
    return true;
}

bool ld_gamerules_ok(mc_nbt_tag* data, const mc_ws_leveldat_patch& patch,
                      const mc_ws_extra_rules* extra) {
    auto get = [&](const char* key, std::int64_t* out) -> bool {
        auto* rules = w_find(data, "game_rules");
        if (rules == nullptr || mc_nbt_type(rules) != MC_NBT_COMPOUND) {
            return false;
        }
        auto* t = w_find(rules, key);
        return t != nullptr && w_get_i64(t, *out);
    };
    std::int64_t v = 0;
    const auto want_bool = [&](const char* key, int32_t expected) -> bool {
        return get(key, &v) && v == (expected != 0 ? 1 : 0);
    };
    if (extra && extra->gameplay.present) {
        for (unsigned i = 0; i < mc::rules::specs.size(); ++i) {
            if (!mc::rules::contains(extra->gameplay, i)) continue;
            const std::string key = std::string("minecraft:") + mc::rules::specs[i].path;
            if (!get(key.c_str(), &v) || v != extra->gameplay.value[i]) return false;
        }
    }
    if (extra && extra->set_natural_regeneration &&
        !want_bool("minecraft:natural_health_regeneration", extra->natural_regeneration)) return false;
    if (extra && extra->set_fire_spread_radius &&
        (!get("minecraft:fire_spread_radius_around_player", &v) ||
         v != extra->fire_spread_radius)) return false;
    if (!patch.set_gamerules) return true;
    if (!want_bool("minecraft:pvp", patch.gr_pvp) ||
        !want_bool("minecraft:block_drops", patch.gr_do_tile_drops) ||
        !want_bool("minecraft:mob_drops", patch.gr_do_mob_loot) ||
        !want_bool("minecraft:spawn_mobs", patch.gr_do_mob_spawning) ||
        !want_bool("minecraft:advance_weather", patch.gr_do_weather_cycle) ||
        !want_bool("minecraft:keep_inventory", patch.gr_keep_inventory) ||
        !want_bool("minecraft:immediate_respawn", patch.gr_immediate_respawn)) {
        return false;
    }
    int32_t speed = patch.gr_random_tick_speed;
    if (speed < 0) speed = 0;
    if (speed > 4096) speed = 4096;
    if (!get("minecraft:random_tick_speed", &v) || v != speed) {
        return false;
    }
    if (!get("minecraft:fire_spread_radius_around_player", &v)) {
        return false;
    }
    if ((!extra || !extra->set_fire_spread_radius) &&
        (patch.gr_do_fire_tick != 0) != (v != 0)) {
        return false;
    }
    std::int32_t max_blocks = patch.gr_max_block_modifications;
    if (max_blocks < 1) {
        max_blocks = 1;
    }
    return get("minecraft:max_block_modifications", &v) && v == max_blocks;
}

bool ld_patch_values_ok(mc_nbt_tag* data, const LdFieldDesc* fields, std::size_t n) {
    for (std::size_t i = 0; i < n; ++i) {
        if (fields[i].set == 0) {
            continue;
        }
        std::int64_t got = 0;
        mc_nbt_tag* t = w_find(data, fields[i].name);
        if (t == nullptr || !w_get_i64(t, got) || got != fields[i].value) {
            return false;
        }
    }
    return true;
}

}  // namespace

extern "C" int mc_world_save_leveldat(const char* level_dat_path,
                                      const mc_ws_leveldat_patch* patch,
                                      mc_ws_leveldat_stats* out) {
    return mc_world_save_leveldat_with_spawn(level_dat_path, patch, nullptr, out);
}

extern "C" int mc_world_save_leveldat_with_spawn(const char* level_dat_path,
                                                 const mc_ws_leveldat_patch* patch,
                                                 const mc_ws_spawn_patch* spawn_patch,
                                                 mc_ws_leveldat_stats* out) {
    return mc_world_save_leveldat_with_rules(level_dat_path, patch, spawn_patch, nullptr, out);
}

namespace {
namespace wd = mc::worlddata;

bool read_values(mc_nbt_tag* data, const char* name, wd::Bytes& bytes) {
    // Reject ambiguous input. A second field with the same key must never be
    // left behind when a plugin removes its last value.
    bool seen = false;
    for (std::size_t i = 0; i < w_count(data); ++i) {
        auto* tag = mc_nbt_at(data, i);
        const char* key = mc_nbt_name(tag);
        if (!key || std::strcmp(key, name) != 0) continue;
        if (seen || mc_nbt_type(tag) != MC_NBT_COMPOUND ||
            mc_nbt_serialized_size(tag) > mc::chunkdata::kMaxBytes || !w_serialize(tag, bytes)) return false;
        seen = true;
    }
    return true;
}

bool same_values(mc_nbt_tag* data, const wd::Changes& changes) {
    for (std::size_t i = 0; i < changes.size(); ++i) {
        if (!changes[i].dirty()) continue;
        wd::Bytes bytes;
        if (!read_values(data, wd::keys[i], bytes) || bytes != *changes[i].current) return false;
    }
    return true;
}

bool apply_values(mc_nbt_tag* data, const wd::Changes& changes, std::vector<std::string>& preserved,
                  std::int32_t& fields, std::int32_t& added) {
    for (std::size_t i = 0; i < changes.size(); ++i) {
        const auto& change = changes[i];
        if (!change.dirty()) continue;
        const char* name = wd::keys[i];
        wd::Bytes actual;
        if (!change.disk || !change.current || !read_values(data, name, actual)
            || actual != *change.disk) return false;
        const auto& next = *change.current;
        if (next.empty()) {
            if (!actual.empty()) {
                if (!w_remove(data, name)) return false;
                std::erase(preserved, name);
            }
        } else {
            TagOwner tag(mc_nbt_parse(next.data(), next.size()));
            if (!tag.t || !mc_nbt_name(tag.t) || std::strcmp(mc_nbt_name(tag.t), name) != 0
                || !w_set_child(data, tag.release())) return false;
            if (actual.empty()) ++added;
        }
        ++fields;
    }
    return true;
}
} // namespace

mc::worlddata::Document mc::worlddata::load(const std::string& level_path, int dim) {
    if (level_path.empty() || dim < 0 || static_cast<std::size_t>(dim) >= keys.size()) return {};
    std::vector<std::uint8_t> compressed, nbt;
    std::string error;
    bool exists = false;
    if (!read_whole_file(level_path, compressed, exists, error) || !exists ||
        !gzip_decompress(compressed.data(), compressed.size(), nbt, error)) return {};
    TagOwner root(w_parse_root(nbt.data(), nbt.size(), error));
    mc_nbt_tag* data = nullptr;
    auto bytes = std::make_shared<Bytes>();
    if (!ld_find_data(root.t, &data) || !read_values(data, keys[dim], *bytes)) return {};
    return bytes;
}

bool mc::worlddata::valid(const Bytes& bytes, int dim) {
    if (dim < 0 || static_cast<std::size_t>(dim) >= keys.size()
        || bytes.size() > mc::chunkdata::kMaxBytes) return false;
    if (bytes.empty()) return true;
    TagOwner tag(mc_nbt_parse(bytes.data(), bytes.size()));
    if (!tag.t || !mc_nbt_name(tag.t) || std::strcmp(mc_nbt_name(tag.t), keys[dim]) != 0) return false;
    Bytes exact;
    return w_serialize(tag.t, exact) && exact == bytes;
}

extern "C" int mc_world_save_leveldat_with_rules(const char* level_dat_path,
                                                 const mc_ws_leveldat_patch* patch,
                                                 const mc_ws_spawn_patch* spawn_patch,
                                                 const mc_ws_extra_rules* extra,
                                                 mc_ws_leveldat_stats* out) {
    return mc::worlddata::save(level_dat_path, patch, spawn_patch, extra, out, {});
}

int mc::worlddata::save(const char* level_dat_path, const mc_ws_leveldat_patch* patch,
                        const mc_ws_spawn_patch* spawn_patch, const mc_ws_extra_rules* extra,
                        mc_ws_leveldat_stats* out, const Changes& changes) {
    mc_ws_leveldat_stats local{};
    if (out == nullptr) {
        out = &local;
    }
    *out = mc_ws_leveldat_stats{};
    if (level_dat_path == nullptr || level_dat_path[0] == '\0' || patch == nullptr) {
        ld_set_error(out, MC_WS_ERR_ARG, "level.dat path / patch is null");
        return MC_WS_ERR_ARG;
    }
    // 只允许写我们管理的字段：patch 必须至少指定一项。
    const LdFieldDesc fields[] = {
        {"Time", patch->set_time, patch->time, MC_NBT_LONG},
        {"DayTime", patch->set_day_time, patch->day_time, MC_NBT_LONG},
        {"rainTime", patch->set_rain_time, patch->rain_time, MC_NBT_INT},
        {"thunderTime", patch->set_thunder_time, patch->thunder_time, MC_NBT_INT},
        {"clearWeatherTime", patch->set_clear_weather_time, patch->clear_weather_time,
         MC_NBT_INT},
        {"raining", patch->set_raining, patch->raining, MC_NBT_BYTE},
        {"thundering", patch->set_thundering, patch->thundering, MC_NBT_BYTE},
        {"Difficulty", patch->set_difficulty, patch->difficulty, MC_NBT_BYTE},
        {"DifficultyLocked", patch->set_difficulty_locked, patch->difficulty_locked, MC_NBT_BYTE},
    };
    const std::size_t n_fields = sizeof(fields) / sizeof(fields[0]);
    std::size_t requested = 0;
    for (std::size_t i = 0; i < n_fields; ++i) {
        if (fields[i].set != 0) {
            ++requested;
        }
    }
    const bool any_rules = patch->set_gamerules ||
                           (extra && (extra->set_natural_regeneration || extra->set_fire_spread_radius ||
                                      extra->gameplay.present));
    if (requested == 0 && !patch->set_advance_time && !spawn_patch && !any_rules
        && std::none_of(changes.begin(), changes.end(), [](const Change& change) { return change.dirty(); })) {
        ld_set_error(out, MC_WS_ERR_ARG, "patch specifies no managed field");
        return MC_WS_ERR_ARG;
    }

    // 1) 读原文件（必须存在：不凭空创建 level.dat）
    std::vector<std::uint8_t> original;
    bool exists = false;
    std::string err;
    if (!read_whole_file(level_dat_path, original, exists, err)) {
        ld_set_error(out, MC_WS_ERR_IO, "%s", err.c_str());
        return MC_WS_ERR_IO;
    }
    if (!exists) {
        ld_set_error(out, MC_WS_ERR_IO, "level.dat not found: %s", level_dat_path);
        return MC_WS_ERR_IO;
    }
    // 2) gzip 解压（唯一实现在 bridge/nbt.cpp；CRC32/ISIZE 自校验）
    std::vector<std::uint8_t> nbt;
    if (!gzip_decompress(original.data(), original.size(), nbt, err)) {
        ld_set_error(out, MC_WS_ERR_CORRUPT, "%s", err.c_str());
        return MC_WS_ERR_CORRUPT;
    }
    // 3) 解析 NBT 树（唯一实现在 bridge/nbt.cpp）
    TagOwner root(w_parse_root(nbt.data(), nbt.size(), err));
    if (root.t == nullptr) {
        ld_set_error(out, MC_WS_ERR_CORRUPT, "%s", err.c_str());
        return MC_WS_ERR_CORRUPT;
    }
    mc_nbt_tag* data = nullptr;
    if (!ld_find_data(root.t, &data)) {
        ld_set_error(out, MC_WS_ERR_CORRUPT, "level.dat root missing compound Data tag");
        return MC_WS_ERR_CORRUPT;
    }
    const std::int32_t original_tags = static_cast<std::int32_t>(w_count(data));
    std::vector<std::string> original_names;
    original_names.reserve(mc_nbt_count(data));
    for (std::size_t i = 0; i < mc_nbt_count(data); ++i) {
        const char* child_name = mc_nbt_name(mc_nbt_at(data, i));
        original_names.push_back(child_name != nullptr ? child_name : "");
    }
    std::int64_t dv_value = 0;
    mc_nbt_tag* dv = w_find(data, "DataVersion");
    out->data_version = (dv != nullptr && w_get_i64(dv, dv_value))
                            ? static_cast<std::int32_t>(dv_value) : 0;

    // 4) 只改受管字段（类型保持既有类型；缺失时补规范类型）
    std::int32_t fields_written = 0;
    std::int32_t tags_added = 0;
    for (std::size_t i = 0; i < n_fields; ++i) {
        if (fields[i].set == 0) {
            continue;
        }
        mc_nbt_tag* t = w_find(data, fields[i].name);
        if (t != nullptr) {
            const int type = mc_nbt_type(t);
            if (type != MC_NBT_BYTE && type != MC_NBT_SHORT && type != MC_NBT_INT &&
                type != MC_NBT_LONG) {
                ld_set_error(out, MC_WS_ERR_DATA,
                             "managed field %s has non-numeric NBT type %d",
                             fields[i].name, type);
                return MC_WS_ERR_DATA;
            }
            if (!w_set_i64(t, fields[i].value)) {
                ld_set_error(out, MC_WS_ERR_BOUNDS,
                             "managed field %s value %lld out of range for its NBT type",
                             fields[i].name,
                             static_cast<long long>(fields[i].value));
                return MC_WS_ERR_BOUNDS;
            }
            ++fields_written;
        } else {
            TagOwner n(mc_nbt_new_integer(fields[i].name, fields[i].canonical_kind,
                                          fields[i].value));
            if (n.t == nullptr) {
                ld_set_error(out, MC_WS_ERR_BOUNDS,
                             "managed field %s value out of range", fields[i].name);
                return MC_WS_ERR_BOUNDS;
            }
            if (!w_add(data, n.release())) {
                ld_set_error(out, MC_WS_ERR_DATA, "cannot add managed field %s",
                             fields[i].name);
                return MC_WS_ERR_DATA;
            }
            ++fields_written;
            ++tags_added;
        }
    }
    if (spawn_patch) {
        if (!ld_patch_spawn(data, *spawn_patch, tags_added)) {
            ld_set_error(out, MC_WS_ERR_DATA, "cannot update world spawn");
            return MC_WS_ERR_DATA;
        }
        ++fields_written;
    }
    if (patch->set_advance_time) {
        if (!ld_patch_advance_time(data, patch->advance_time != 0, tags_added)) {
            ld_set_error(out, MC_WS_ERR_DATA, "cannot update advance_time game rule");
            return MC_WS_ERR_DATA;
        }
        ++fields_written;
    }
    if (any_rules) {
        if (!ld_patch_gamerules(data, *patch, extra, tags_added)) {
            ld_set_error(out, MC_WS_ERR_DATA, "cannot update runtime gamerules");
            return MC_WS_ERR_DATA;
        }
        ++fields_written;
    }

    // 5) 序列化 + 内存内自校验（所有原有标签仍在、受管字段值正确、数量守恒）
    if (!apply_values(data, changes, original_names, fields_written, tags_added)) {
        ld_set_error(out, MC_WS_ERR_DATA, "world persistent data changed on disk or invalid");
        return MC_WS_ERR_DATA;
    }
    const auto retained = static_cast<std::int32_t>(original_names.size());

    std::vector<std::uint8_t> new_nbt;
    if (!w_serialize(root.t, new_nbt)) {
        ld_set_error(out, MC_WS_ERR_DATA, "NBT serialize failed");
        return MC_WS_ERR_DATA;
    }
    {
        std::string cerr;
        TagOwner check(w_parse_root(new_nbt.data(), new_nbt.size(), cerr));
        if (check.t == nullptr) {
            ld_set_error(out, MC_WS_ERR_VERIFY, "re-parse after edit failed: %s",
                         cerr.c_str());
            return MC_WS_ERR_VERIFY;
        }
        mc_nbt_tag* cdata = nullptr;
        if (!ld_find_data(check.t, &cdata)) {
            ld_set_error(out, MC_WS_ERR_VERIFY, "re-parse lost Data compound");
            return MC_WS_ERR_VERIFY;
        }
        const std::int32_t preserved = ld_count_preserved(cdata, original_names);
        if (preserved != retained) {
            ld_set_error(out, MC_WS_ERR_VERIFY,
                         "tag preservation self-check failed: %d/%d original tags "
                         "survived",
                         preserved, retained);
            return MC_WS_ERR_VERIFY;
        }
        const char* mismatch = !ld_patch_values_ok(cdata, fields, n_fields) ? "fields" :
            !ld_advance_time_ok(cdata, *patch) ? "advance_time" :
            !ld_gamerules_ok(cdata, *patch, extra) ? "game_rules" :
            !ld_spawn_ok(cdata, spawn_patch) ? "spawn" :
            !same_values(cdata, changes) ? "custom fields" : nullptr;
        if (mismatch) {
            ld_set_error(out, MC_WS_ERR_VERIFY, "patched field value self-check failed: %s", mismatch);
            return MC_WS_ERR_VERIFY;
        }
        if (static_cast<std::int32_t>(w_count(cdata)) != retained + tags_added) {
            ld_set_error(out, MC_WS_ERR_VERIFY,
                         "Data tag count changed unexpectedly (%d -> %d)",
                         original_tags, static_cast<int>(w_count(cdata)));
            return MC_WS_ERR_VERIFY;
        }
    }
    // 6) gzip 压缩（唯一实现在 bridge/nbt.cpp；自校验的 gzip member）
    std::vector<std::uint8_t> compressed;
    if (!gzip_compress(new_nbt, compressed)) {
        ld_set_error(out, MC_WS_ERR_DATA, "gzip compress failed");
        return MC_WS_ERR_DATA;
    }
    // 7) 写前备份 .bak（保存**写前**原件字节）
    const std::string backup = std::string(level_dat_path) + ".bak";
    std::string bk_err;
    if (!write_whole_file_atomic(backup, original, bk_err)) {
        ld_set_error(out, MC_WS_ERR_IO, "backup failed: %s", bk_err.c_str());
        return MC_WS_ERR_IO;
    }
    {
        const std::size_t cap = sizeof(out->backup_path);
        std::snprintf(out->backup_path, cap, "%s", backup.c_str());
    }
    // 8) 原子写回
    std::string wr_err;
    if (!write_whole_file_atomic(level_dat_path, compressed, wr_err)) {
        ld_set_error(out, MC_WS_ERR_IO, "%s", wr_err.c_str());
        return MC_WS_ERR_IO;
    }
    // 9) 写后回读校验；失败从 .bak 还原
    bool verified = false;
    std::int64_t time_after = 0;
    std::int64_t day_after = 0;
    std::string verify_err;
    {
        std::vector<std::uint8_t> reread;
        bool r_exists = false;
        std::string r_err;
        if (!read_whole_file(level_dat_path, reread, r_exists, r_err) || !r_exists) {
            verify_err = "post-write re-read failed: " + r_err;
        } else {
            std::vector<std::uint8_t> r_nbt;
            if (!gzip_decompress(reread.data(), reread.size(), r_nbt, r_err)) {
                verify_err = "post-write gzip check failed: " + r_err;
            } else {
                std::string perr;
                TagOwner r_root(w_parse_root(r_nbt.data(), r_nbt.size(), perr));
                if (r_root.t == nullptr) {
                    verify_err = "post-write NBT parse failed: " + perr;
                } else {
                    mc_nbt_tag* r_data = nullptr;
                    if (!ld_find_data(r_root.t, &r_data)) {
                        verify_err = "post-write re-read lost Data compound";
                    } else {
                        const std::int32_t preserved =
                            ld_count_preserved(r_data, original_names);
                        const bool values_ok = ld_patch_values_ok(r_data, fields, n_fields)
                                               && ld_advance_time_ok(r_data, *patch)
                                               && ld_gamerules_ok(r_data, *patch, extra)
                                               && ld_spawn_ok(r_data, spawn_patch)
                                               && same_values(r_data, changes);
                        std::int64_t tv = 0;
                        std::int64_t dva = 0;
                        (void)w_get_i64(w_find(r_data, "Time"), tv);
                        (void)w_get_i64(w_find(r_data, "DayTime"), dva);
                        time_after = tv;
                        day_after = dva;
                        if (preserved != retained) {
                            verify_err = "post-write re-read lost original tags";
                        } else if (!values_ok) {
                            verify_err = "post-write re-read managed field mismatch";
                        } else {
                            verified = true;
                        }
                    }
                }
            }
        }
        if (!verified) {
            // 还原备份（宁可回到写前状态，也不留下校验不过的文件）
            std::string restore_err;
            if (!write_whole_file_atomic(level_dat_path, original, restore_err)) {
                ld_set_error(out, MC_WS_ERR_IO,
                             "post-write verification failed AND restore failed: %s",
                             restore_err.c_str());
                return MC_WS_ERR_IO;
            }
            ld_set_error(out, MC_WS_ERR_VERIFY, "%s (restored from .bak)",
                         verify_err.c_str());
            return MC_WS_ERR_VERIFY;
        }
    }
    out->valid = 1;
    out->original_tags = original_tags;
    out->preserved_tags = retained;
    out->tags_added = tags_added;
    out->fields_written = fields_written;
    out->time_after = time_after;
    out->day_time_after = day_after;
    out->code = MC_WS_OK;
    out->error[0] = '\0';
    std::printf("[worldsave] 已写回 level.dat（保留 %d 个原有标签，改写 %d 个受管字段，"
                "新增 %d，备份 %s）\n",
                static_cast<int>(retained), static_cast<int>(fields_written),
                static_cast<int>(tags_added), backup.c_str());
    std::fflush(stdout);
    return MC_WS_OK;
}
