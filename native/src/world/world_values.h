#pragma once

#include "worldsave.h"

#include <array>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

// The three logical worlds share one level.dat. The primary key is Paper's
// native field. The other two names are private to Astrium's shared save.
namespace mc::worlddata {
using Bytes = std::vector<std::uint8_t>;
using Document = std::shared_ptr<const Bytes>;
inline constexpr std::array<const char*, 3> keys{
    "BukkitValues", "AstriumNetherBukkitValues", "AstriumEndBukkitValues"};

struct Change {
    Document disk;
    Document current;
    bool dirty() const noexcept { return disk != current; }
};
using Changes = std::array<Change, keys.size()>;

// nullptr is unavailable/corrupt, an empty byte vector is an absent tag.
Document load(const std::string& level_path, int dim);
bool valid(const Bytes& bytes, int dim);
int save(const char* level_path, const mc_ws_leveldat_patch* patch,
         const mc_ws_spawn_patch* spawn, const mc_ws_extra_rules* rules,
         mc_ws_leveldat_stats* stats, const Changes& changes);
} // namespace mc::worlddata
