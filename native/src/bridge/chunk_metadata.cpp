#include "chunk_metadata.h"

#include "anvil.h"
#include "nbt.h"
#include "store.h"

#include <algorithm>
#include <cstdio>
#include <filesystem>
#include <memory>
#include <mutex>
#include <string>
#include <tuple>
#include <utility>

namespace {
struct Chunk {
    int x;
    int z;

    auto order() const noexcept {
        return std::tuple{x >> 5, z >> 5, (z & 31) * 32 + (x & 31)};
    }
};

struct Selection {
    const mc_chunk_store* store;
    std::vector<Chunk> chunks;
};

void collect(void* context, int cx, int cz) {
    auto& selected = *static_cast<Selection*>(context);
    if (mc::metadata::has_saved_record(selected.store, cx, cz)) selected.chunks.push_back({cx, cz});
}

// Visit only canonical files for real, already loaded records. One immutable
// lease per small region. For an oversized region read only selected slots.
class SavedRegion {
    std::string base_;
    std::string path_;
    int rx_ = 0;
    int rz_ = 0;
    mc::anvil::RegionFileLease region_;
    mc::anvil::RegionFileVersion version_{};
    bool has_version_ = false;

public:
    explicit SavedRegion(std::string dir) : base_(std::move(dir)) {
        if (!base_.empty() && base_.back() != '/' && base_.back() != '\\') base_ += '/';
    }

    mc_nbt_tag* read(Chunk chunk) {
        const int rx = chunk.x >> 5, rz = chunk.z >> 5;
        if (path_.empty() || rx_ != rx || rz_ != rz) {
            rx_ = rx;
            rz_ = rz;
            path_ = base_ + "r." + std::to_string(rx) + "." + std::to_string(rz) + ".mca";
            region_.reset();
            has_version_ = false;
        }
        if (!region_) {
            auto source = mc::anvil::read_chunk_record_source(path_.c_str(), chunk.x, chunk.z);
            if (source.error) return nullptr;
            if (source.oversized) {
                if (has_version_ && version_ != source.version) return nullptr;
                version_ = source.version;
                has_version_ = true;
                return mc::anvil::parse_chunk_record(source.record.data(), source.record.size());
            }
            if (has_version_ || !source.region) return nullptr;
            region_ = std::move(source.region);
        }
        return mc::anvil::parse_chunk_nbt(*region_, chunk.x, chunk.z);
    }
};
} // namespace

extern "C" int mc_load_chunk_metadata(mc_chunk_store* store, const char* dir,
                                      mc_attrs_stats* attrs, mc_be_stats* entities) {
    if (attrs) *attrs = {};
    if (entities) *entities = {};
    const auto fail = [&](const char* message) {
        if (attrs) std::snprintf(attrs->error, sizeof(attrs->error), "%s", message);
        if (entities) std::snprintf(entities->error, sizeof(entities->error), "%s", message);
        return 1;
    };
    if (!store) return fail("store is null");
    if (!dir) return fail("region_dir is null");
    if (!attrs && !entities) return 1;
    try {
        std::error_code ec;
        if (!std::filesystem::is_directory(dir, ec)) return fail("cannot open region_dir");

        Selection selected{store, {}};
        mc_store_visit_chunks(store, collect, &selected);
        std::sort(selected.chunks.begin(), selected.chunks.end(),
                  [](Chunk a, Chunk b) { return a.order() < b.order(); });
        auto index = attrs ? mc::metadata::make_attributes(store) : nullptr;
        std::vector<mc_be_info> items;
        mc_attrs_stats as{};
        mc_be_stats bs{};
        SavedRegion source(dir);
        for (Chunk chunk : selected.chunks) {
            std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)> root(source.read(chunk), mc_nbt_free);
            if (!root) {
                // The standalone block-entity v1 loader tolerates unreadable
                // chunks. The attributes loader has always been strict.
                if (!attrs) continue;
                char message[128];
                std::snprintf(message, sizeof(message), "chunk NBT parse failed (%d,%d)", chunk.x, chunk.z);
                return fail(message);
            }
            if (attrs) mc::metadata::append_attributes(*index, root.get(), chunk.x, chunk.z, as);
            if (entities) mc::metadata::append_entities(items, root.get(), store, bs);
        }
        std::shared_ptr<const mc::metadata::Attributes> publish = std::move(index);
        auto& state = mc::metadata::state(store);
        {
            std::unique_lock guard(state.mutex);
            if (attrs) {
                state.attrs.swap(publish);
                *attrs = as;
            }
            if (entities) {
                state.entities.swap(items);
                *entities = bs;
            }
        }
        return 0;
    } catch (...) {
        return fail("failed to load chunk metadata");
    }
}

extern "C" int mc_attrs_load(mc_chunk_store* store, const char* dir, mc_attrs_stats* out) {
    mc_attrs_stats ignored{};
    return mc_load_chunk_metadata(store, dir, out ? out : &ignored, nullptr);
}

extern "C" int mc_be_load(mc_chunk_store* store, const char* dir, mc_be_stats* out) {
    mc_be_stats ignored{};
    return mc_load_chunk_metadata(store, dir, nullptr, out ? out : &ignored);
}
