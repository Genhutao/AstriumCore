#pragma once

#include "chunk_extras.h"

#include <array>
#include <cstdint>
#include <memory>
#include <span>

namespace mc::structures {
inline constexpr char kRoot[] = "structures";
inline constexpr char kValues[] = "StructureBukkitValues";
inline constexpr char kStarts[] = "AstriumStarts";
inline constexpr char kReferences[] = "AstriumReferences";

struct Piece {
    int kind;
    int start_x, start_z; // owner chunk
    std::array<std::int32_t, 6> bounds; // inclusive block coordinates
};

struct SearchIndex;
std::shared_ptr<SearchIndex>& search_index(mc_chunk_store* store);
int kind(const char* name) noexcept;
bool locate(mc_chunk_store* store, int x, int z, int radius, bool unexplored,
            std::span<const int> kinds, int (&result)[3]);

using Document = std::shared_ptr<const chunkdata::Bytes>;
Document generate(int cx, int cz, std::span<const Piece> pieces);

// Edit one field on the authoritative start. Unknown starts, other plugins,
// references and child payloads must survive the round trip.
Document update(const Document& current, const char* key, bool generated,
                bool add_reference, std::span<const std::uint8_t> values);
}
