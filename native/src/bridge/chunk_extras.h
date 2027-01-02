#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <span>
#include <vector>

struct mc_chunk_store;

namespace mc::chunkdata {
inline constexpr char kValues[] = "ChunkBukkitValues";
inline constexpr char kTime[] = "InhabitedTime";
inline constexpr std::size_t kMaxBytes = 2U * 1024U * 1024U;
using Bytes = std::vector<std::uint8_t>;

// Process-local identity follows a tile across document updates, not across
// physical removal. No identifier is written to Anvil or exposed on PLAY.
// 0 = unavailable, 1 = implicit gateway in an older block-only chunk.
inline std::uint64_t next_tile_instance() noexcept {
    static std::atomic<std::uint64_t> sequence{2};
    return sequence.fetch_add(1, std::memory_order_relaxed);
}

// A nullptr list costs no per-cell storage. Empty nbt on a changed row
// removes exactly one block entity while preserving unrelated list entries.
struct Gateway {
    int x, y, z;
    Bytes nbt;
    bool changed = false;
    std::uint64_t instance = next_tile_instance();
};
using Gateways = std::vector<Gateway>;

// Ordinary standing and wall signs. The identical immutable data pointer
// acts as a revision token. Breaking and replacing even a blank sign must
// invalidate the previous editor. Only the public text is sent over PLAY.
struct Sign {
    int x = 0, y = 0, z = 0;
    std::shared_ptr<const Bytes> data;
    std::shared_ptr<const Bytes> display;
    bool editable = false;
    bool changed = false;
};
using Signs = std::vector<Sign>;

// A beacon's instance is fixed until the block is replaced. Changes to its
// level or powers publish a new immutable document under that same instance.
struct Beacon {
    int x = 0, y = 0, z = 0, levels = 0;
    std::uint64_t instance = 0;
    int primary = 0, secondary = 0; // Menu properties. Zero or one-based effect ID.
    std::shared_ptr<const Bytes> data, display, presentation;
    bool changed = false;
};
using Beacons = std::vector<Beacon>;

// Spawner timers are mutable during play. Keep the full source row immutable
// so advancing a countdown never re-encodes NBT or loses custom fields.
struct Spawner {
    int x = 0, y = 0, z = 0;
    std::shared_ptr<const Bytes> data;
    int entity_type = -1; // No template. Opaque data also has delay < -1.
    int delay = -2; // -2 opaque/inactive, -1 initialise, 0 ready, >0 remaining ticks
    int min_delay = 200, max_delay = 800, count = 4;
    int limit = 6, activation = 16, range = 4;
    bool changed = false;
    std::uint64_t instance = next_tile_instance();
};
using Spawners = std::vector<Spawner>;
inline constexpr std::size_t kMaxSpawnerRows = 256;

// Lives with store_chunk, including lazy chunks. The save plan retains immutable
// bytes after it releases the store lock. Invalid source fields stay opaque.
struct Snapshot {
    std::shared_ptr<const Bytes> values;
    std::shared_ptr<const Bytes> structures;
    std::shared_ptr<const Gateways> gateways;
    std::shared_ptr<const Spawners> spawners;
    std::shared_ptr<const Signs> signs;
    std::shared_ptr<const Beacons> beacons;
    std::int64_t inhabited = 0;
    bool invalid_values = false;
    bool invalid_time = false;
    bool replace_values = false;
    bool replace_time = false;
    bool invalid_structures = false;
    bool replace_structures = false;
    bool invalid_gateways = false;
    bool replace_gateways = false;
    bool invalid_spawners = false;
    bool replace_spawners = false;
    bool invalid_beacons = false;
    bool replace_beacons = false;
    bool invalid_signs = false;
    bool replace_signs = false;
    bool changed() const noexcept {
        return replace_values || replace_time || replace_structures || replace_gateways ||
               replace_spawners || replace_signs || replace_beacons;
    }
};

struct PlayerPoint {
    double x, z;
};

struct TimeUpdate {
    int cx, cz;
    std::int64_t ticks;
    bool needs_terrain;
};

// Server tick only. Resident simulated chunks count a tick once, independently
// of the number of overlapping players. Loading a chunk never enqueues a save.
void advance(mc_chunk_store* store, std::span<const PlayerPoint> players, int simulation_distance,
             Beacons* active_beacons = nullptr);
bool has_activity(const mc_chunk_store* store);
std::vector<TimeUpdate> capture_activity(const mc_chunk_store* store);
void acknowledge_activity(mc_chunk_store* store, std::span<const TimeUpdate> saved);

bool read(const mc_chunk_store* store, int cx, int cz, Snapshot& result);
bool set_values(mc_chunk_store* store, int cx, int cz, Bytes bytes);
bool set_structure_data(mc_chunk_store* store, int cx, int cz, const char* key, bool generated,
                        bool add_reference, std::span<const std::uint8_t> values);
std::uint64_t tile_instance(const mc_chunk_store* store, int x, int y, int z);
bool set_gateway(mc_chunk_store* store, int x, int y, int z, std::uint64_t instance,
                 const Bytes& expected, Bytes proposal);
bool set_gateway(mc_chunk_store* store, int x, int y, int z, const Bytes& expected, Bytes proposal);
bool set_spawner_delay(mc_chunk_store* store, const Spawner& expected, int delay);
void advance_spawners(mc_chunk_store* store, int cx, int cz, const Spawners& expected,
                      std::span<const std::uint16_t> indices);
bool has_spawners(const mc_chunk_store* store) noexcept;
std::shared_ptr<const Spawners> spawners_in(const mc_chunk_store* store, int cx, int cz, bool active_only = false);
bool set_time(mc_chunk_store* store, int cx, int cz, std::int64_t ticks);
} // namespace mc::chunkdata
