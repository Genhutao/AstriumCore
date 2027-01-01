#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

// Only call at the host lifecycle barriers: before accepting PLAY clients and
// after joining the network threads. Returns the item count, or -1 on failure.
extern "C" int mc_itemdrop_storage_load(const char* world_dir);
extern "C" int mc_itemdrop_storage_save(const char* world_dir);

namespace mc::drops {
inline constexpr std::size_t kMaxDropKeyBytes = 1024;
inline constexpr int kMaxVanillaItemId = 1504;
// Runtime IDs depend on the loaded mod set. Only canonical keys go to disk.
std::string extension_name(int id);
int extension_id(const std::string& key) noexcept; // -1 missing, 0 bridge failure

// The Java codec owns the 774 component schema. Validate before publishing
// restored items so untrusted save bytes never go straight onto the wire.
bool valid_patch(const std::uint8_t* patch, std::size_t size, int count) noexcept;
}
