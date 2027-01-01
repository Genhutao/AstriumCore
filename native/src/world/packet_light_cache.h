#pragma once

#include "light.h"
#include "anvil.h"

#include <array>
#include <cstdint>
#include <list>
#include <mutex>
#include <vector>

namespace mc::lighting {

// A center and its eight neighbors span at most four Anvil regions.
// Zero revisions denote nonresidents whose transient data comes from disk.
using Revisions = std::array<std::uint64_t, 9>;
void revisions(const mc_chunk_store* store, int cx, int cz, Revisions& out) noexcept;

struct LightStamp {
    Revisions chunks{};
    std::array<mc::anvil::RegionFileVersion, 4> files{};
    bool read(const mc_chunk_store* store, int cx, int cz, bool allow_saved);
    bool operator==(const LightStamp&) const = default;
};

// Uniform sections dominate normal skylight. Store their constant value
// separately and keep exact bytes for all nonuniform light sections.
class PacketLight {
    std::array<std::uint8_t, 2 * MC_LIGHT_SECTIONS> encoding_{};
    std::vector<std::uint8_t> arrays_;
    std::uint32_t sky_ = 0, block_ = 0, flags_ = 0;
public:
    static bool reusable(const mc_light_chunk& light) noexcept;
    explicit PacketLight(const mc_light_chunk& light);
    void restore(mc_light_chunk& light, int cx, int cz) const;
    int sample(int x, int y, int z) const noexcept;
    std::size_t bytes() const noexcept { return arrays_.capacity(); }
};

class PacketLightCache {
    struct Entry {
        int cx, cz;
        bool allow_saved;
        LightStamp stamp;
        PacketLight light;
        std::size_t bytes() const noexcept { return sizeof(Entry) + light.bytes(); }
    };
    struct Shard {
        std::mutex mutex;
        std::list<Entry> entries;
        std::size_t used = 0;
    };
    std::array<Shard, 32> shards_;
    std::size_t shard_limit_;

public:
    PacketLightCache();
    // Host tick queries must not wait behind an unrelated chunk build.
    // -1 means cache miss, -2 means busy. Neither represents darkness.
    int sample(const mc_chunk_store* store, int x, int y, int z, bool allow_saved);
    void clear() noexcept;

    using Build = void (*)(mc_light_chunk*, mc_chunk_store*, int, int, bool);
    // Return true only on a hit. On a miss the caller's normal lighting path
    // runs exactly once. No shard lock is held while encoding or sending.
    bool prepare(mc_light_chunk* light, mc_chunk_store* store, int cx, int cz,
                 bool allow_saved, Build build);
};

PacketLightCache& packet_cache(mc_chunk_store* store) noexcept;

}  // namespace mc::lighting
