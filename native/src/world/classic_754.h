#pragma once

#include <memory>
#include <string>

struct mc_chunk_store;

namespace mc::classic754 {

// A separate AstriumCore save format. Never infer it from an old DataVersion
// or from the absence of non-air blocks above / below the build range.
inline constexpr char kMarker[] = ".astrium-flat-754";
inline constexpr char kProfile[] = "astrium:flat_754_v1";
inline constexpr char kProfileTag[] = "AstriumWorldProfile";
inline constexpr int kSectionBase = 4; // y=0 within the shared -64-based storage
inline constexpr int kSections = 16;
inline constexpr int kHeight = 16 * kSections;

// The returned handle holds an exclusive lease on the marker for the host's
// entire lifetime. Creation requires a nonexistent directory and never adopts
// a save. Reopen validates the root and every populated region slot.
std::shared_ptr<void> open_world(const std::string& directory, bool create, std::string& error);
void use_store(mc_chunk_store* store) noexcept;
bool enabled(const mc_chunk_store* store) noexcept;

}  // namespace mc::classic754
