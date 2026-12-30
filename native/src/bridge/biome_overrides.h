// Per-store biome overlays. A fill is validated and persisted before publication.
// MCBIOME1 stays compatible with existing overworld biomes.dat files. Dimension
// stores use <world>/DIM-1/biomes.dat and <world>/DIM1/biomes.dat respectively.
#pragma once
#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>

struct mc_chunk_store;

namespace mc::biomeoverrides {

constexpr int kSections = 24;
constexpr int kCellsPerSection = 64;
constexpr int kCellsPerChunk = kSections * kCellsPerSection;
constexpr int kMinY = -64;
constexpr int kMaxY = 319;
constexpr int kBiomeCount = 65;

enum FillStatus : int {
    kOk = 0,
    kNotLoaded = -1,
    kInvalid = -2,
    kPersistFailed = -3,  // old memory and disk data retained
    kMissingSource = -4, // filter needs a real source biome
};

struct State;
std::shared_ptr<State> load(const std::string& region_dir);
State* state(const mc_chunk_store* store) noexcept;

// Unmodified wire data. A bit for each section with reliable biome data.
// Uses the same saved-region decoder as the packet encoder.
std::uint32_t read_base(const mc_chunk_store* store, int cx, int cz, std::uint8_t* cells);

// Copy only modified sections into scratch, then patch their changed cells.
// The source may omit sections. Initialize those with the dimension fallback.
std::uint32_t apply_chunk(const mc_chunk_store* store, int cx, int cz, std::uint8_t* out,
                          const std::uint8_t* base, std::uint32_t sections, std::uint8_t fallback);
// Reads one 4x4 layer. Only indices marked in the result have valid values.
std::uint16_t read_layer(const mc_chunk_store* store, int cx, int cz, int y, std::uint8_t* cells);
std::size_t chunk_count(const mc_chunk_store* store);

// min/max are inclusive, quantized block coordinates. An empty filter selects all
// cells. A nonempty filter sees previous overrides first, then saved/generated data.
FillStatus fill(mc_chunk_store* store, int min_x, int min_y, int min_z,
                int max_x, int max_y, int max_z, const int* wire_ids, int id_count,
                const int* filter, int filter_count, int* out_cells, int* out_chunks,
                std::string* err);

// Existing native callers use the current thread's store.
FillStatus fill_region(int min_x, int min_y, int min_z, int max_x, int max_y, int max_z,
                       int wire_id, int* out_cells, int* out_chunks, std::string* err);
FillStatus fill_region_multi(int min_x, int min_y, int min_z, int max_x, int max_y, int max_z,
                             const int* wire_ids, int id_count, int* out_cells,
                             int* out_chunks, std::string* err);

}  // namespace mc::biomeoverrides
