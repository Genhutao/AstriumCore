#pragma once

#include "attrs.h"
#include "blockentity.h"

#include <memory>
#include <shared_mutex>
#include <vector>

struct mc_nbt_tag;

namespace mc::metadata {
struct Attributes;

// Owned by each store. Build off to the side and publish only a complete scan.
// No disk I/O or NBT decoding while holding this lock.
struct State {
    mutable std::shared_mutex mutex;
    std::shared_ptr<const Attributes> attrs;
    std::vector<mc_be_info> entities;
};

State& state(mc_chunk_store* store) noexcept;
const State& state(const mc_chunk_store* store) noexcept;
bool has_saved_record(const mc_chunk_store* store, int cx, int cz) noexcept;

std::shared_ptr<Attributes> make_attributes(const mc_chunk_store* store);
void append_attributes(Attributes& attrs, mc_nbt_tag* root, int cx, int cz, mc_attrs_stats& stats);
void append_entities(std::vector<mc_be_info>& entities, mc_nbt_tag* root,
                     const mc_chunk_store* store, mc_be_stats& stats);
} // namespace mc::metadata

// Host fast path for --attrs --blockentities. The two independent v1 load
// functions also use it, requesting only their own output.
extern "C" int mc_load_chunk_metadata(mc_chunk_store* store, const char* region_dir,
                                      mc_attrs_stats* attrs, mc_be_stats* entities);
