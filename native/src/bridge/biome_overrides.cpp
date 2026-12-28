#include "biome_overrides.h"

#include <atomic>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <map>
#include <mutex>
#include <system_error>
#include <unordered_map>
#include <vector>

#include "store.h"
#include "../net/play_state.h"

namespace mc::biomeoverrides {
namespace {

constexpr char kMagic[8] = {'M', 'C', 'B', 'I', 'O', 'M', 'E', '1'};
constexpr std::size_t kMaxChunksOnDisk = 1u << 20; // 1M chunks 上限（防损坏文件 OOM）
constexpr std::size_t kMaxFileBytes = 128u * 1024u * 1024u;

using CellMap = std::map<std::uint16_t, std::uint8_t>;
using ChunkMap = std::map<std::uint64_t, CellMap>;

struct State {
    std::mutex mu;
    ChunkMap overrides;
    std::string region_dir;
    bool loaded = false;
};

State& state() {
    static State s;
    return s;
}

std::atomic<std::uint64_t> g_generation{0};

std::uint64_t chunk_key(int cx, int cz) noexcept {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx)) << 32) |
           static_cast<std::uint64_t>(static_cast<std::uint32_t>(cz));
}

std::string sidecar_path(const std::string& region_dir) {
    std::filesystem::path p(region_dir);
    if (p.filename() == "region") {
        p = p.parent_path();
    }
    if (p.empty()) {
        p = ".";
    }
    return (p / "biomes.dat").string();
}

void put_u32(std::vector<std::uint8_t>& out, std::uint32_t v) {
    out.push_back(static_cast<std::uint8_t>(v & 0xFFu));
    out.push_back(static_cast<std::uint8_t>((v >> 8) & 0xFFu));
    out.push_back(static_cast<std::uint8_t>((v >> 16) & 0xFFu));
    out.push_back(static_cast<std::uint8_t>((v >> 24) & 0xFFu));
}

bool get_u32(const std::vector<std::uint8_t>& in, std::size_t& off, std::uint32_t& out) {
    if (off + 4 > in.size()) return false;
    out = static_cast<std::uint32_t>(in[off]) |
          (static_cast<std::uint32_t>(in[off + 1]) << 8) |
          (static_cast<std::uint32_t>(in[off + 2]) << 16) |
          (static_cast<std::uint32_t>(in[off + 3]) << 24);
    off += 4;
    return true;
}

bool get_u16(const std::vector<std::uint8_t>& in, std::size_t& off, std::uint16_t& out) {
    if (off + 2 > in.size()) return false;
    out = static_cast<std::uint16_t>(in[off] | (in[off + 1] << 8));
    off += 2;
    return true;
}

// 读侧车到 out；文件不存在 → true（空）。损坏 → false + err（out 清空）。
bool load_file(const std::string& path, ChunkMap& out, std::string& err) {
    out.clear();
    err.clear();
    std::error_code ec;
    if (!std::filesystem::exists(path, ec)) {
        return true;
    }
    const auto size = std::filesystem::file_size(path, ec);
    if (ec || size > kMaxFileBytes) {
        err = "biomes sidecar unreadable or too large: " + path;
        return false;
    }
    std::ifstream in(path, std::ios::binary);
    if (!in) {
        err = "cannot open " + path;
        return false;
    }
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
    if (size > 0 && !in.read(reinterpret_cast<char*>(bytes.data()),
                             static_cast<std::streamsize>(size))) {
        err = "cannot read " + path;
        return false;
    }
    if (bytes.size() < sizeof(kMagic) + 4 ||
        std::memcmp(bytes.data(), kMagic, sizeof(kMagic)) != 0) {
        err = "bad biomes sidecar magic: " + path;
        return false;
    }
    std::size_t off = sizeof(kMagic);
    std::uint32_t count = 0;
    if (!get_u32(bytes, off, count) || count > kMaxChunksOnDisk) {
        err = "bad biomes sidecar chunk count: " + path;
        return false;
    }
    for (std::uint32_t i = 0; i < count; ++i) {
        std::uint32_t cx_u = 0, cz_u = 0, n = 0;
        if (!get_u32(bytes, off, cx_u) || !get_u32(bytes, off, cz_u) ||
            !get_u32(bytes, off, n) || n > static_cast<std::uint32_t>(kCellsPerChunk)) {
            err = "truncated/invalid biomes sidecar at chunk " + std::to_string(i);
            return false;
        }
        CellMap cells;
        for (std::uint32_t k = 0; k < n; ++k) {
            std::uint16_t cell = 0;
            if (!get_u16(bytes, off, cell) || off >= bytes.size()) {
                err = "truncated biomes sidecar entry at chunk " + std::to_string(i);
                return false;
            }
            const std::uint8_t wire = bytes[off++];
            if (cell >= static_cast<std::uint16_t>(kCellsPerChunk) || wire > 64u) {
                err = "invalid biomes sidecar cell/wire id at chunk " + std::to_string(i);
                return false;
            }
            cells[cell] = wire;
        }
        out[chunk_key(static_cast<int>(static_cast<std::int32_t>(cx_u)),
                      static_cast<int>(static_cast<std::int32_t>(cz_u)))] = std::move(cells);
    }
    if (off != bytes.size()) {
        err = "trailing bytes in biomes sidecar: " + std::to_string(bytes.size() - off);
        return false;
    }
    return true;
}

// 调用方须持锁。world_dir 为空 → 不落盘（返回 true）。
bool save_locked(std::string* err) {
    State& st = state();
    if (st.region_dir.empty()) {
        return true;
    }
    const std::string path = sidecar_path(st.region_dir);
    std::vector<std::uint8_t> out;
    out.reserve(sizeof(kMagic) + 4 +
                st.overrides.size() * 16u + 1024u);
    out.insert(out.end(), kMagic, kMagic + sizeof(kMagic));
    put_u32(out, static_cast<std::uint32_t>(st.overrides.size()));
    for (const auto& chunk : st.overrides) {
        put_u32(out, static_cast<std::uint32_t>(chunk.first >> 32));
        put_u32(out, static_cast<std::uint32_t>(chunk.first & 0xFFFFFFFFu));
        put_u32(out, static_cast<std::uint32_t>(chunk.second.size()));
        for (const auto& cell : chunk.second) {
            out.push_back(static_cast<std::uint8_t>(cell.first & 0xFFu));
            out.push_back(static_cast<std::uint8_t>((cell.first >> 8) & 0xFFu));
            out.push_back(cell.second);
        }
    }
    const std::string tmp = path + ".tmp";
    {
        std::ofstream file(tmp, std::ios::binary | std::ios::trunc);
        if (!file) {
            if (err != nullptr) *err = "cannot open " + tmp;
            return false;
        }
        file.write(reinterpret_cast<const char*>(out.data()),
                   static_cast<std::streamsize>(out.size()));
        file.flush();
        if (!file) {
            if (err != nullptr) *err = "write failed: " + tmp;
            return false;
        }
    }
    std::error_code ec;
    std::filesystem::remove(path, ec);
    ec.clear();
    std::filesystem::rename(tmp, path, ec);
    if (ec) {
        if (err != nullptr) *err = "rename failed: " + path + ": " + ec.message();
        return false;
    }
    return true;
}

} // namespace

void set_region_dir(const std::string& region_dir) {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mu);
    if (st.loaded && st.region_dir == region_dir) {
        return;
    }
    st.overrides.clear();
    st.region_dir = region_dir;
    st.loaded = true;
    g_generation.fetch_add(1, std::memory_order_acq_rel);
    if (region_dir.empty()) {
        return;
    }
    const std::string path = sidecar_path(region_dir);
    std::string err;
    ChunkMap loaded;
    if (!load_file(path, loaded, err)) {
        std::fprintf(stderr, "[biomes] 侧车读取失败（群系覆盖不会还原）: %s\n", err.c_str());
        return;
    }
    if (!loaded.empty()) {
        std::fprintf(stderr, "[biomes] 侧车已加载: %zu 个区块的群系覆盖 (%s)\n",
                     loaded.size(), path.c_str());
    }
    st.overrides = std::move(loaded);
}

namespace {

// 多群系（tag）填充：每个 cell 以量化原点 (bx,by,bz) 的确定性哈希从候选集选一个（与 salt 混合）。
int pick_tag_biome(const int* wire_ids, int id_count, int bx, int by, int bz) noexcept {
    if (id_count <= 1) return wire_ids[0];
    std::uint64_t h = 0x9E3779B97F4A7C15ULL;
    h ^= static_cast<std::uint64_t>(static_cast<std::uint32_t>(bx)) * 0x9E3779B97F4A7C15ULL;
    h = (h ^ (h >> 30)) * 0xBF58476D1CE4E5B9ULL;
    h ^= static_cast<std::uint64_t>(static_cast<std::uint32_t>(by)) * 0xC2B2AE3D27D4EB4FULL;
    h = (h ^ (h >> 27)) * 0x94D049BB133111EBULL;
    h ^= static_cast<std::uint64_t>(static_cast<std::uint32_t>(bz)) * 0x165667B19E3779F9ULL;
    h = (h ^ (h >> 31)) * 0xD6E8FEB86659FD93ULL;
    h ^= h >> 31;
    return wire_ids[static_cast<int>(h % static_cast<std::uint64_t>(id_count))];
}

FillStatus fill_region_impl(int min_x, int min_y, int min_z, int max_x, int max_y, int max_z,
                            const int* wire_ids, int id_count, int* out_cells,
                            int* out_chunks, std::string* err) {
    if (out_cells != nullptr) *out_cells = 0;
    if (out_chunks != nullptr) *out_chunks = 0;
    if (wire_ids == nullptr || id_count < 1 || id_count > 64) {
        if (err != nullptr) *err = "wire biome id set invalid";
        return kInvalid;
    }
    for (int i = 0; i < id_count; ++i) {
        if (wire_ids[i] < 0 || wire_ids[i] > 64) {
            if (err != nullptr) *err = "wire biome id out of range";
            return kInvalid;
        }
    }
    if ((min_x & 3) != 0 || (min_y & 3) != 0 || (min_z & 3) != 0 ||
        (max_x & 3) != 0 || (max_y & 3) != 0 || (max_z & 3) != 0) {
        if (err != nullptr) *err = "fill region is not 4-block quantized";
        return kInvalid;
    }
    if (min_x > max_x || min_y > max_y || min_z > max_z) {
        if (err != nullptr) *err = "inverted fill region";
        return kInvalid;
    }
    if (min_y < kMinY || max_y > kMaxY) {
        if (err != nullptr) *err = "fill region outside world height [-64, 319]";
        return kInvalid;
    }
    // 世界域（与 store 的区块域一致）：|x|,|z| < 2^20（区块坐标 < 2^16）。
    if (min_x < -(1 << 20) || max_x >= (1 << 20) || min_z < -(1 << 20) || max_z >= (1 << 20)) {
        if (err != nullptr) *err = "fill region outside world bounds";
        return kInvalid;
    }
    const int c0x = min_x >> 4;
    const int c1x = max_x >> 4;
    const int c0z = min_z >> 4;
    const int c1z = max_z >> 4;
    mc_chunk_store* store = mc_store_current();
    if (store == nullptr) {
        if (err != nullptr) *err = "no chunk store attached";
        return kNotLoaded;
    }
    for (int cz = c0z; cz <= c1z; ++cz) {
        for (int cx = c0x; cx <= c1x; ++cx) {
            if (mc_store_chunk_is_loaded(store, cx, cz) == 0) {
                if (err != nullptr) {
                    *err = "chunk (" + std::to_string(cx) + "," + std::to_string(cz) +
                           ") is not loaded";
                }
                return kNotLoaded;
            }
        }
    }
    const int nx = (max_x - min_x) / 4 + 1;
    const int ny = (max_y - min_y) / 4 + 1;
    const int nz = (max_z - min_z) / 4 + 1;
    const int cells = nx * ny * nz;
    const int chunks = (c1x - c0x + 1) * (c1z - c0z + 1);
    {
        State& st = state();
        std::lock_guard<std::mutex> lock(st.mu);
        for (int by = min_y; by <= max_y; by += 4) {
            const int si = (by - kMinY) >> 4;
            const int ly = ((by - kMinY) & 15) >> 2;
            for (int bx = min_x; bx <= max_x; bx += 4) {
                const int cx = bx >> 4;
                const int lx = (bx & 15) >> 2;
                for (int bz = min_z; bz <= max_z; bz += 4) {
                    const int cz = bz >> 4;
                    const int lz = (bz & 15) >> 2;
                    const std::uint16_t idx = static_cast<std::uint16_t>(
                        si * kCellsPerSection + (ly * 4 + lz) * 4 + lx);
                    st.overrides[chunk_key(cx, cz)][idx] = static_cast<std::uint8_t>(
                        pick_tag_biome(wire_ids, id_count, bx, by, bz));
                }
            }
        }
        g_generation.fetch_add(1, std::memory_order_acq_rel);
    }
    // 通知所有在线连接重发已发送区块（连接线程在 ≤200ms 循环里处理）。
    mc::net::play_request_chunk_resync_all();
    std::string save_err;
    if (!save(&save_err)) {
        if (err != nullptr) *err = save_err;
        return kPersistFailed;
    }
    if (out_cells != nullptr) *out_cells = cells;
    if (out_chunks != nullptr) *out_chunks = chunks;
    return kOk;
}

} // namespace

FillStatus fill_region(int min_x, int min_y, int min_z, int max_x, int max_y, int max_z,
                       int wire_id, int* out_cells, int* out_chunks, std::string* err) {
    return fill_region_impl(min_x, min_y, min_z, max_x, max_y, max_z, &wire_id, 1,
                            out_cells, out_chunks, err);
}

FillStatus fill_region_multi(int min_x, int min_y, int min_z, int max_x, int max_y, int max_z,
                             const int* wire_ids, int id_count, int* out_cells,
                             int* out_chunks, std::string* err) {
    return fill_region_impl(min_x, min_y, min_z, max_x, max_y, max_z, wire_ids, id_count,
                            out_cells, out_chunks, err);
}

std::uint32_t apply_chunk(int cx, int cz, std::uint8_t* cells_1536) {
    if (cells_1536 == nullptr) return 0;
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mu);
    const auto it = st.overrides.find(chunk_key(cx, cz));
    if (it == st.overrides.end()) return 0;
    std::uint32_t mask = 0;
    for (const auto& cell : it->second) {
        cells_1536[cell.first] = cell.second;
        mask |= std::uint32_t{1} << (cell.first / kCellsPerSection);
    }
    return mask;
}

std::uint64_t generation() {
    return g_generation.load(std::memory_order_acquire);
}

std::size_t chunk_count() {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mu);
    return st.overrides.size();
}

bool save(std::string* err) {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mu);
    return save_locked(err);
}

void reset() {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mu);
    st.overrides.clear();
    st.region_dir.clear();
    st.loaded = false;
    g_generation.fetch_add(1, std::memory_order_acq_rel);
}

} // namespace mc::biomeoverrides
