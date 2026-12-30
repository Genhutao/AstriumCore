#include "structure_starts.h"

#include "anvil.h"
#include "nbt.h"
#include "store.h"
#include "worldgen.h"

#include <algorithm>
#include <array>
#include <bitset>
#include <charconv>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <list>
#include <map>
#include <optional>
#include <string>
#include <string_view>
#include <tuple>
#include <utility>

namespace mc::structures {
namespace {
using Coord = std::pair<int, int>;
using Mask = std::uint64_t;
constexpr int kTreasure = 12;
constexpr int kMaxChunk = 1875000;

struct Summary {
    Mask starts = 0, unexplored = 0;
};

bool valid_piece(mc_nbt_tag* children) {
    if (mc_nbt_type(children) != MC_NBT_LIST) return false;
    for (std::size_t i = 0; i < mc_nbt_count(children); ++i) {
        auto* box = mc_nbt_find(mc_nbt_at(children, i), "BB");
        if (mc_nbt_type(box) != MC_NBT_INT_ARRAY || mc_nbt_array_len(box) != 6) continue;
        if (mc_nbt_array_at(box, 0, 0) <= mc_nbt_array_at(box, 3, 0) &&
            mc_nbt_array_at(box, 1, 0) <= mc_nbt_array_at(box, 4, 0) &&
            mc_nbt_array_at(box, 2, 0) <= mc_nbt_array_at(box, 5, 0)) return true;
    }
    return false;
}

Summary summarize(const Document& doc, int cx, int cz) {
    Summary result;
    if (!doc) return result;
    std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)> root(
        mc_nbt_parse(doc->data(), doc->size()), mc_nbt_free);
    if (!root) return result;
    for (auto* name : {"starts", kStarts}) {
        auto* starts = mc_nbt_find(root.get(), name);
        if (mc_nbt_type(starts) != MC_NBT_COMPOUND) continue;
        for (std::size_t i = 0; i < mc_nbt_count(starts); ++i) {
            auto* node = mc_nbt_at(starts, i);
            const int id = kind(mc_nbt_name(node));
            if (id < 0 || kind(mc_nbt_get_string(mc_nbt_find(node, "id"))) != id ||
                mc_nbt_get_int(mc_nbt_find(node, "ChunkX"), INT32_MIN) != cx ||
                mc_nbt_get_int(mc_nbt_find(node, "ChunkZ"), INT32_MIN) != cz ||
                !valid_piece(mc_nbt_find(node, "Children"))) continue;
            result.starts |= Mask{1} << id;
            const auto* refs = mc_nbt_find(node, "references");
            if (!refs || mc_nbt_get_int(refs, -1) == 0) result.unexplored |= Mask{1} << id;
        }
    }
    return result;
}

std::optional<Coord> region_name(std::string_view name) {
    if (!name.starts_with("r.") || !name.ends_with(".mca") || name.size() < 9) return {};
    const auto* end = name.data() + name.size() - 4;
    int x = 0, z = 0;
    const auto a = std::from_chars(name.data() + 2, end, x);
    if (a.ec != std::errc{} || a.ptr == end || *a.ptr != '.') return {};
    const auto b = std::from_chars(a.ptr + 1, end, z);
    if (b.ec != std::errc{} || b.ptr != end || x < -(kMaxChunk >> 5) - 1 ||
        x > (kMaxChunk >> 5) || z < -(kMaxChunk >> 5) - 1 || z > (kMaxChunk >> 5)) return {};
    return Coord{x, z};
}

int slot(int x, int z) noexcept { return ((z & 31) << 5) + (x & 31); }

struct Region {
    Coord pos;
    anvil::RegionFileVersion version;
    std::bitset<1024> present;
    std::bitset<1024> scanned;
    std::array<Summary, 1024> summaries{};
    bool valid = false;

    Region(Coord coord, anvil::RegionFileVersion stamp, const std::string& path)
        : pos(coord), version(stamp) {
        std::array<std::uint32_t, 1024> header;
        std::ifstream input(path, std::ios::binary);
        if (!input.read(reinterpret_cast<char*>(header.data()), sizeof(header))) return;
        for (std::size_t i = 0; i < header.size(); ++i) present.set(i, header[i] != 0);
        valid = true;
    }
};

struct Match {
    mc_chunk_store* store;
    int x, z, radius;
    bool unexplored;
    std::span<const int> kinds;
    std::int64_t best = INT64_MAX;
    int target = -1, bx = 0, bz = 0;

    bool within(int cx, int cz) const {
        return std::abs(cx - (x >> 4)) <= radius && std::abs(cz - (z >> 4)) <= radius;
    }
    std::int64_t distance(int px, int pz) const {
        const auto dx = static_cast<std::int64_t>(x) - px;
        const auto dz = static_cast<std::int64_t>(z) - pz;
        return dx * dx + dz * dz;
    }
    bool possible(int cx, int cz, int width = 1) const {
        const int x0 = cx * 16, z0 = cz * 16;
        return distance(std::clamp(x, x0, x0 + width * 16 - 1),
                        std::clamp(z, z0, z0 + width * 16 - 1)) <= best;
    }
    void consider(int index, int px, int pz) {
        const auto d = distance(px, pz);
        if (d < best || (d == best && std::tuple{px, pz, index} < std::tuple{bx, bz, target})) {
            best = d;
            target = index;
            bx = px;
            bz = pz;
        }
    }
    void saved(int cx, int cz, Summary summary) {
        const Mask mask = unexplored ? summary.unexplored : summary.starts;
        for (std::size_t i = 0; mask && i < kinds.size(); ++i) {
            if (kinds[i] < 0 || !(mask & (Mask{1} << kinds[i]))) continue;
            const int offset = kinds[i] == kTreasure ? 9 : 0;
            consider(static_cast<int>(i), cx * 16 + offset, cz * 16 + offset);
        }
    }
};

void inspect_resident(void* opaque, int cx, int cz) {
    auto& match = *static_cast<Match*>(opaque);
    if (!match.within(cx, cz) || !match.possible(cx, cz)) return;
    chunkdata::Snapshot extra;
    if (chunkdata::read(match.store, cx, cz, extra) && !extra.invalid_structures && extra.structures) {
        match.saved(cx, cz, summarize(extra.structures, cx, cz));
    }
}
} // namespace

// One small, bounded index per world. Only visited slots are inflated. No file
// leases, terrain or plugin bytes survive the query. The host owns this on its tick.
struct SearchIndex {
    std::list<Region> regions;

    Region& open(const char* dir, Coord coord, const std::string& path) {
        anvil::RegionFileVersion version;
        const bool reusable = anvil::region_file_version_at(dir, coord.first, coord.second, version);
        for (auto it = regions.begin(); it != regions.end(); ++it) {
            if (it->pos != coord) continue;
            if (reusable && it->valid && it->version == version) {
                regions.splice(regions.begin(), regions, it);
                return regions.front();
            }
            regions.erase(it);
            break;
        }
        if (regions.size() >= 64) regions.pop_back();
        return regions.emplace_front(coord, reusable ? version : anvil::RegionFileVersion{}, path);
    }

    void inspect(const char* dir, Coord coord, const std::string& path, Match& match) {
        const int x0 = coord.first * 32, z0 = coord.second * 32;
        if (!match.possible(x0, z0, 32)) return;
        auto& region = open(dir, coord, path);
        if (!region.valid) return;
        anvil::RegionFileLease lease;
        for (int i = 0; i < 1024; ++i) {
            if (!region.present[i]) continue;
            const int cx = x0 + (i & 31), cz = z0 + (i >> 5);
            if (!match.within(cx, cz) || !match.possible(cx, cz) ||
                mc_store_has_chunk(match.store, cx, cz)) continue;
            if (!region.scanned[i]) {
                anvil::ChunkRecordSource source;
                if (!lease) {
                    source = anvil::read_chunk_record_source(path.c_str(), cx, cz);
                    if (source.error) continue;
                    lease = std::move(source.region);
                }
                const std::uint8_t* record = nullptr;
                std::size_t length = 0;
                if (lease) {
                    if (anvil::inline_record(*lease, i, record, length)) continue;
                } else if (source.oversized) {
                    record = source.record.data();
                    length = source.record.size();
                } else continue;
                region.summaries[i] = summarize(anvil::read_structure_record(record, length), cx, cz);
                region.scanned.set(i);
            }
            match.saved(cx, cz, region.summaries[i]);
        }
    }
};

bool locate(mc_chunk_store* store, int x, int z, int radius, bool unexplored,
            std::span<const int> kinds, int (&result)[3]) {
    if (!store || radius < 0 || x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000 ||
        kinds.empty() || std::any_of(kinds.begin(), kinds.end(), [](int k) { return k < 0 || k >= 64; })) return false;
    const char* dir = mc_store_source_dir(store);
    if (!dir || !*dir) return false;
    radius = std::min(radius, 2 * kMaxChunk);
    Match match{store, x, z, radius, unexplored, kinds};
    mc_store_visit_chunks(store, inspect_resident, &match);
    auto& cache = search_index(store);
    if (!cache) cache = std::make_shared<SearchIndex>();
    std::map<Coord, std::string> paths;
    std::error_code ec;
    for (std::filesystem::directory_iterator it(dir, ec), end; !ec && it != end; it.increment(ec)) {
        const auto coord = region_name(it->path().filename().string());
        if (!coord) continue;
        const auto [rx, rz] = *coord;
        if (rx < (((x >> 4) - radius) >> 5) || rx > (((x >> 4) + radius) >> 5) ||
            rz < (((z >> 4) - radius) >> 5) || rz > (((z >> 4) + radius) >> 5)) continue;
        paths.emplace(*coord, it->path().string());
    }
    // A dimension's region directory is created only by its first terrain
    // write. Its generator and resident starts are already usable before that.
    if (ec && ec != std::errc::no_such_file_or_directory) return false;
    if (mc_store_worldgen_enabled(store)) {
        const auto dim = mc_store_dimension(store);
        const auto seed = mc_store_worldgen_seed(store);
        const worldgen::StructureScope scope{radius, [&](int cx, int cz) {
            if (mc_store_has_chunk(store, cx, cz)) return false;
            const Coord coord{cx >> 5, cz >> 5};
            const auto path = paths.find(coord);
            if (path == paths.end()) return true;
            const auto& region = cache->open(dir, coord, path->second);
            return region.valid && !region.present[slot(cx, cz)];
        }};
        for (std::size_t i = 0; i < kinds.size(); ++i) {
            if (mc_worldgen_locate_structure_dim(kinds[i]) != dim) continue;
            int bx = 0, bz = 0;
            if (worldgen::locate_structure_impl(seed, dim, kinds[i], x, z, (radius + 1) * 23,
                                               &bx, &bz, &scope)) {
                match.consider(static_cast<int>(i), bx, bz);
            }
        }
    }
    for (const auto& [coord, path] : paths) cache->inspect(dir, coord, path, match);
    if (match.target < 0) return false;
    result[0] = match.target;
    result[1] = match.bx;
    result[2] = match.bz;
    return true;
}
}
