#pragma once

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

// Lives with store_chunk, including lazy chunks. The save plan retains immutable
// bytes after it releases the store lock. Invalid source fields stay opaque.
struct Snapshot {
    std::shared_ptr<const Bytes> values;
    std::shared_ptr<const Bytes> structures;
    std::int64_t inhabited = 0;
    bool invalid_values = false;
    bool invalid_time = false;
    bool replace_values = false;
    bool replace_time = false;
    bool invalid_structures = false;
    bool replace_structures = false;
    bool changed() const noexcept { return replace_values || replace_time || replace_structures; }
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
void advance(mc_chunk_store* store, std::span<const PlayerPoint> players, int simulation_distance);
bool has_activity(const mc_chunk_store* store);
std::vector<TimeUpdate> capture_activity(const mc_chunk_store* store);
void acknowledge_activity(mc_chunk_store* store, std::span<const TimeUpdate> saved);

bool read(const mc_chunk_store* store, int cx, int cz, Snapshot& result);
bool set_values(mc_chunk_store* store, int cx, int cz, Bytes bytes);
bool set_structure_data(mc_chunk_store* store, int cx, int cz, const char* key, bool generated,
                        bool add_reference, std::span<const std::uint8_t> values);
bool set_time(mc_chunk_store* store, int cx, int cz, std::int64_t ticks);
} // namespace mc::chunkdata
