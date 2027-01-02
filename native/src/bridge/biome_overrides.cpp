#include "biome_overrides.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <map>
#include <mutex>
#include <system_error>
#include <vector>

#include "store.h"
#include "../world/classic_754.h"
#include "../net/play_state.h"

namespace mc::biomeoverrides {
namespace {

constexpr char kMagic[8] = {'M', 'C', 'B', 'I', 'O', 'M', 'E', '1'};
constexpr std::size_t kMaxChunksOnDisk = 1u << 20; // 1M chunks 上限（防损坏文件 OOM）
constexpr std::size_t kMaxFileBytes = 128u * 1024u * 1024u;

struct Cell {
    std::uint16_t index;
    std::uint8_t value;
};
using Cells = std::vector<Cell>;
using ChunkMap = std::map<std::uint64_t, std::shared_ptr<const Cells>>;

}  // namespace

// Immutable reader snapshots avoid holding a lock through sidecar I/O, packet
// encoding or noise sampling. Only entries of touched chunks are rebuilt.
struct State {
    std::mutex writer;
    std::atomic<std::shared_ptr<const ChunkMap>> chunks;
    std::atomic<std::size_t> count{0};
    std::string path;
    bool writable = true;
};

namespace {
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
        if (!ec) return true;
        err = "cannot inspect " + path + ": " + ec.message();
        return false;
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
        auto cells = std::make_shared<Cells>();
        cells->reserve(n);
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
            if (!cells->empty() && cells->back().index >= cell) {
                err = "duplicate or unordered biome cells in " + path;
                return false;
            }
            cells->push_back({cell, wire});
        }
        const auto key = chunk_key(static_cast<std::int32_t>(cx_u), static_cast<std::int32_t>(cz_u));
        if (!out.emplace(key, std::move(cells)).second) {
            err = "duplicate biome chunk in " + path;
            return false;
        }
    }
    if (off != bytes.size()) {
        err = "trailing bytes in biomes sidecar: " + std::to_string(bytes.size() - off);
        return false;
    }
    return true;
}

bool persist(const std::string& path, const ChunkMap& chunks, std::string* err) {
    if (path.empty()) return true;
    std::size_t size = sizeof(kMagic) + 4 + 12 * chunks.size();
    for (const auto& entry : chunks) size += 3 * entry.second->size();
    if (size > kMaxFileBytes || chunks.size() > kMaxChunksOnDisk) {
        if (err) *err = "biomes sidecar would exceed readable limits";
        return false;
    }
    std::vector<std::uint8_t> out;
    out.reserve(size);
    out.insert(out.end(), kMagic, kMagic + sizeof(kMagic));
    put_u32(out, static_cast<std::uint32_t>(chunks.size()));
    for (const auto& chunk : chunks) {
        put_u32(out, static_cast<std::uint32_t>(chunk.first >> 32));
        put_u32(out, static_cast<std::uint32_t>(chunk.first & 0xFFFFFFFFu));
        put_u32(out, static_cast<std::uint32_t>(chunk.second->size()));
        for (const auto& cell : *chunk.second) {
            out.push_back(static_cast<std::uint8_t>(cell.index & 0xFFu));
            out.push_back(static_cast<std::uint8_t>((cell.index >> 8) & 0xFFu));
            out.push_back(cell.value);
        }
    }
    std::error_code ec;
    const auto parent = std::filesystem::path(path).parent_path();
    if (!parent.empty()) std::filesystem::create_directories(parent, ec);
    if (ec) {
        if (err) *err = "cannot create biome directory: " + ec.message();
        return false;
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
        file.close();
        if (!file) {
            if (err != nullptr) *err = "write failed: " + tmp;
            return false;
        }
    }
    // Never unlink the previous image. A failed rename must leave it intact.
    std::filesystem::rename(tmp, path, ec);
    if (ec) {
        if (err != nullptr) *err = "rename failed: " + path + ": " + ec.message();
        return false;
    }
    return true;
}

} // namespace

std::shared_ptr<State> load(const std::string& region_dir) {
    auto st = std::make_shared<State>();
    auto image = std::make_shared<ChunkMap>();
    if (!region_dir.empty()) {
        st->path = sidecar_path(region_dir);
        std::string err;
        if (!load_file(st->path, *image, err)) {
            image->clear();
            st->writable = false;
            std::fprintf(stderr, "[biomes] 侧车读取失败，已禁止覆盖: %s\n", err.c_str());
        } else if (!image->empty()) {
            std::fprintf(stderr, "[biomes] 侧车已加载: %zu 个区块的群系覆盖 (%s)\n",
                         image->size(), st->path.c_str());
        }
    }
    st->count.store(image->size(), std::memory_order_relaxed);
    st->chunks.store(std::move(image), std::memory_order_release);
    return st;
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

std::shared_ptr<const Cells> lookup(const mc_chunk_store* store, int cx, int cz) {
    const auto* st = state(store);
    if (!st || st->count.load(std::memory_order_acquire) == 0) return {};
    const auto image = st->chunks.load(std::memory_order_acquire);
    const auto it = image->find(chunk_key(cx, cz));
    return it != image->end() ? it->second : nullptr;
}

}  // namespace

std::size_t chunk_count(const mc_chunk_store* store) {
    const auto* st = state(store);
    return st ? st->count.load(std::memory_order_acquire) : 0;
}

std::uint32_t apply_chunk(const mc_chunk_store* store, int cx, int cz, std::uint8_t* out,
                          const std::uint8_t* base, std::uint32_t sections, std::uint8_t fallback) {
    const auto cells = lookup(store, cx, cz);
    if (!cells || !out) return 0;
    std::uint32_t mask = 0;
    for (const auto& c : *cells) {
        const auto section = c.index / kCellsPerSection;
        const auto bit = 1u << section;
        if (!(mask & bit)) {
            const auto offset = section * kCellsPerSection;
            if (base && (sections & bit)) {
                std::memcpy(out + offset, base + offset, kCellsPerSection);
            } else {
                std::memset(out + offset, fallback, kCellsPerSection);
            }
            mask |= bit;
        }
        out[c.index] = c.value;
    }
    return mask;
}

std::uint16_t read_layer(const mc_chunk_store* store, int cx, int cz, int y, std::uint8_t* out) {
    if (!out || y < kMinY || y > kMaxY) return 0;
    const auto cells = lookup(store, cx, cz);
    if (!cells) return 0;
    const int first = ((y - kMinY) >> 2) * 16;
    auto it = std::lower_bound(cells->begin(), cells->end(), first,
                               [](const Cell& c, int index) { return c.index < index; });
    std::uint16_t mask = 0;
    for (; it != cells->end() && it->index < first + 16; ++it) {
        const int index = it->index - first;
        out[index] = it->value;
        mask |= static_cast<std::uint16_t>(1u << index);
    }
    return mask;
}

FillStatus fill(mc_chunk_store* store, int x0, int y0, int z0, int x1, int y1, int z1,
                const int* targets, int count, const int* filter, int filters,
                int* out_cells, int* out_chunks, std::string* err) {
    if (out_cells) *out_cells = 0;
    if (out_chunks) *out_chunks = 0;
    auto* st = state(store);
    if (!st) return kNotLoaded;
    if (!st->writable) {
        if (err) *err = "refusing to overwrite unreadable biomes.dat";
        return kPersistFailed;
    }
    const int dim = mc_store_dimension(store);
    const bool short_world = dim != 0 || mc::classic754::enabled(store);
    const auto valid = [](int id) { return id >= 0 && id < kBiomeCount; };
    if (!targets || count < 1 || count > kBiomeCount || filters < 0 || filters > kBiomeCount
            || !std::all_of(targets, targets + count, valid)
            || (filters && (!filter || !std::all_of(filter, filter + filters, valid)))
            || ((x0 | x1 | y0 | y1 | z0 | z1) & 3) != 0
            || x0 > x1 || y0 > y1 || z0 > z1 || y0 < (short_world ? 0 : kMinY)
            || y1 > (short_world ? 255 : kMaxY) || x0 < -(1 << 20) || x1 >= (1 << 20)
            || z0 < -(1 << 20) || z1 >= (1 << 20)) return kInvalid;
    // A store holds at most 4096 chunks. Never loop through a larger, impossible box.
    const int cx0 = x0 >> 4, cx1 = x1 >> 4, cz0 = z0 >> 4, cz1 = z1 >> 4;
    if (static_cast<std::int64_t>(cx1 - cx0 + 1) * (cz1 - cz0 + 1) > 4096) return kNotLoaded;
    for (int cz = cz0; cz <= cz1; ++cz) {
        for (int cx = cx0; cx <= cx1; ++cx) {
            if (!mc_store_chunk_is_loaded(store, cx, cz)) return kNotLoaded;
        }
    }
    std::array<bool, kBiomeCount> allowed{};
    for (int i = 0; i < filters; ++i) allowed[filter[i]] = true;
    std::lock_guard lock(st->writer);
    const auto old = st->chunks.load(std::memory_order_acquire);
    auto next = std::make_shared<ChunkMap>(*old);
    std::vector<std::uint64_t> dirty;
    int matched = 0;
    for (int cz = cz0; cz <= cz1; ++cz) {
        for (int cx = cx0; cx <= cx1; ++cx) {
            const auto key = chunk_key(cx, cz);
            std::array<std::uint8_t, kCellsPerChunk> values;
            values.fill(0xff);
            const auto prev = old->find(key);
            if (prev != old->end()) {
                for (const auto& c : *prev->second) values[c.index] = c.value;
            }
            std::uint8_t base[kCellsPerChunk];
            std::uint32_t base_mask = 0;
            bool base_read = false, changed = false;
            for (int y = y0; y <= y1; y += 4) {
                const int layer = ((y - kMinY) >> 2) * 16;
                for (int z = std::max(z0, cz * 16); z <= std::min(z1, cz * 16 + 12); z += 4) {
                    for (int x = std::max(x0, cx * 16); x <= std::min(x1, cx * 16 + 12); x += 4) {
                        const int index = layer + (z & 12) + ((x & 15) >> 2);
                        auto& value = values[index];
                        if (filters) {
                            if (value == 0xff && !base_read) {
                                base_mask = read_base(store, cx, cz, base);
                                base_read = true;
                            }
                            if (value == 0xff && !(base_mask & (1u << (index / kCellsPerSection)))) {
                                return kMissingSource;
                            }
                            const int id = value == 0xff ? base[index] : value;
                            if (!valid(id)) return kMissingSource;
                            if (!allowed[id]) continue;
                        }
                        ++matched;
                        const int id = pick_tag_biome(targets, count, x, y, z);
                        if (value != id) {
                            value = static_cast<std::uint8_t>(id);
                            changed = true;
                        }
                    }
                }
            }
            if (!changed) continue;
            auto cells = std::make_shared<Cells>();
            for (int i = 0; i < kCellsPerChunk; ++i) {
                if (values[i] != 0xff) cells->push_back({static_cast<std::uint16_t>(i), values[i]});
            }
            (*next)[key] = std::move(cells);
            dirty.push_back(key);
        }
    }
    if (!dirty.empty()) {
        if (!persist(st->path, *next, err)) return kPersistFailed;
        const auto n = next->size();
        st->chunks.store(std::move(next), std::memory_order_release);
        st->count.store(n, std::memory_order_release);
        mc::net::play_request_biome_resync(dim, dirty);
    }
    if (out_cells) *out_cells = matched;
    if (out_chunks) *out_chunks = static_cast<int>(dirty.size());
    return kOk;
}

FillStatus fill_region(int x0, int y0, int z0, int x1, int y1, int z1, int id,
                       int* cells, int* chunks, std::string* err) {
    return fill(mc_store_current(), x0, y0, z0, x1, y1, z1, &id, 1, nullptr, 0, cells, chunks, err);
}

FillStatus fill_region_multi(int x0, int y0, int z0, int x1, int y1, int z1,
                             const int* ids, int n, int* cells, int* chunks, std::string* err) {
    return fill(mc_store_current(), x0, y0, z0, x1, y1, z1, ids, n, nullptr, 0, cells, chunks, err);
}

}  // namespace mc::biomeoverrides
