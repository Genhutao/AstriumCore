#include "command_blocks.h"

#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "play_state.h"
#include "store.h"

#include <algorithm>
#include <limits>
#include <mutex>
#include <string_view>
#include <vector>

// The command NBT view and batch copy guard must agree about non-container entities.
bool mc::command::unmanaged_entity(const char* id) noexcept {
    if (!id || !*id) return false;
    const std::string_view name(id);
    for (const char* suffix : {"_sign", "_banner", "_head", "_skull", "_bed", "_command_block",
                               "_campfire", "_shelf", "_copper_golem_statue", "_copper_chest"}) {
        if (name.ends_with(suffix)) return true;
    }
    for (const char* value : {"light", "sign", "banner", "head", "skull", "mob_spawner", "beacon", "bell", "copper_chest", "beehive", "bee_nest", "conduit", "campfire",
             "chiseled_bookshelf", "command_block", "comparator", "copper_golem_statue", "crafter",
             "creaking_heart", "daylight_detector", "decorated_pot", "enchanting_table",
             "end_gateway", "end_portal", "ender_chest", "jigsaw", "jukebox", "lectern",
             "moving_piston", "sculk_catalyst", "sculk_sensor", "calibrated_sculk_sensor",
             "sculk_shrieker", "spawner", "structure_block", "suspicious_sand",
             "suspicious_gravel", "test_block", "test_instance_block", "trial_spawner", "vault"}) {
        if (name == value) return true;
    }
    return false;
}

namespace {
using namespace mc::command;
using mc::containers::Kind;
using mc::containers::Position;

bool bounded(int dim, Position p, int nx = 1, int ny = 1, int nz = 1) {
    return p.x >= -30000000 && p.x <= 30000000 - nx &&
           p.z >= -30000000 && p.z <= 30000000 - nz &&
           p.y >= (dim == 0 ? -64 : 0) && p.y <= (dim == 0 ? 320 : 256) - ny;
}

Position unpack(std::int64_t packed) {
    const auto bits = static_cast<std::uint64_t>(packed);
    const auto y = static_cast<int>(bits & 0xfff);
    const auto z = static_cast<int>((bits >> 12) & 0x3ffffff);
    return {static_cast<int>(packed >> 38), (y ^ 0x800) - 0x800, (z ^ 0x2000000) - 0x2000000};
}

bool valid_state(std::int64_t state) {
    return state >= 0 && state <= 0xffff &&
        (static_cast<std::uint32_t>(state) < mc_reg_state_count() ||
         mc_reg_runtime_block_of_state(static_cast<std::uint32_t>(state)) >= 0);
}

struct StateInfo {
    std::uint32_t state = UINT32_MAX;
    Kind kind = Kind::none;
    bool unsupported_data = false;
    void update(std::uint32_t next) {
        if (state == next) return;
        state = next;
        kind = next == 0 ? Kind::none : mc::containers::kind_of_state(next);
        unsupported_data = false;
        if (next != 0 && kind == Kind::none) {
            const auto block = mc_reg_block_of_state_exact(next);
            unsupported_data = block < mc_reg_block_count() && unmanaged_entity(mc_reg_block_name(block));
        }
    }
};

int validate(const mc_chunk_store* store, int dim, Position p, std::uint32_t expected) {
    if (!bounded(dim, p)) return invalid;
    if (!mc_store_chunk_is_loaded(store, p.x >> 4, p.z >> 4)) return unloaded;
    return mc_store_get(store, p.x, p.y, p.z) == expected ? 0 : stale;
}
}

extern "C" int mc_command_blocks_read(const mc_chunk_store* store, int x, int y, int z,
                                      int nx, int ny, int nz, std::int64_t* out, int capacity) {
    const int dim = mc_store_dimension(store);
    if (dim < 0 || !out || nx < 1 || ny < 1 || nz < 1 ||
        nx > kMaxCells || ny > kMaxCells || nz > kMaxCells ||
        static_cast<std::int64_t>(nx) * ny * nz > kMaxCells ||
        !bounded(dim, {x, y, z}, nx, ny, nz) || capacity < nx * ny * nz * kReadWords) {
        return invalid;
    }
    std::lock_guard lock(mc::net::play_store_write_mutex());
    for (int cz = z >> 4; cz <= (z + nz - 1) >> 4; ++cz) {
        for (int cx = x >> 4; cx <= (x + nx - 1) >> 4; ++cx) {
            if (!mc_store_chunk_is_loaded(store, cx, cz)) return unloaded;
        }
    }
    std::uint32_t last = UINT32_MAX;
    bool managed = false;
    for (int by = y; by < y + ny; ++by) {
        for (int bz = z; bz < z + nz; ++bz) {
            for (int bx = x; bx < x + nx; ++bx) {
                const auto state = mc_store_get(store, bx, by, bz);
                if (last != state) {
                    last = state;
                    managed = state != 0 && mc::containers::kind_of_state(state) != Kind::none;
                }
                *out++ = state;
                *out++ = managed ? static_cast<std::int64_t>(
                    mc::containers::block_generation(store, {bx, by, bz})) : 0;
            }
        }
    }
    return nx * ny * nz;
}

namespace {

std::uint32_t read_u32(const std::uint8_t* b) {
    return (std::uint32_t{b[0]} << 24) | (std::uint32_t{b[1]} << 16) |
           (std::uint32_t{b[2]} << 8) | b[3];
}

bool attach_templates(std::span<Edit> edits, std::span<const std::uint8_t> bytes) {
    std::uint32_t first = 0;
    int entities = 0;
    while (!bytes.empty()) {
        if (bytes.size() < 8 || ++entities > kTemplateEntities) return false;
        const auto index = read_u32(bytes.data());
        const auto length = read_u32(bytes.data() + 4);
        bytes = bytes.subspan(8);
        if (index < first || index >= edits.size() || length < 4 || length > kTemplateEntityBytes ||
            length > bytes.size()) return false;
        auto& edit = edits[index];
        if (edit.copy || edit.new_kind == Kind::none) return false;
        edit.template_payload = bytes.first(length);
        bytes = bytes.subspan(length);
        first = index + 1;
    }
    return true;
}

int apply_blocks(mc_chunk_store* store, const std::int64_t* rows, int count, int destroy,
                 std::span<const std::uint8_t> templates) {
    const int dim = mc_store_dimension(store);
    if (dim < 0 || !rows || count < 1 || count > kMaxEdits || (destroy != 0 && destroy != 1)) {
        return invalid;
    }
    try {
        std::vector<Edit> edits;
        std::vector<std::int64_t> positions;
        edits.reserve(static_cast<std::size_t>(count));
        positions.reserve(static_cast<std::size_t>(count));
        StateInfo before, after;
        int entities = 0;
        for (int i = 0; i < count; ++i) {
            const auto* row = rows + i * kEditWords;
            if (!valid_state(row[1]) || !valid_state(row[3]) || row[2] < 0 || row[5] < 0) return invalid;
            const bool copy = row[4] != std::numeric_limits<std::int64_t>::min();
            if ((copy && destroy) || (!copy && row[5] != 0)) return invalid;
            before.update(static_cast<std::uint32_t>(row[1]));
            after.update(static_cast<std::uint32_t>(row[3]));
            // Preserve blank-state placement through /setblock. A clone would silently
            // lose opaque fields. A destroy could discard a non-container inventory.
            if ((copy && after.unsupported_data) || (destroy && before.unsupported_data)) return unsupported;
            if ((before.kind != Kind::none || after.kind != Kind::none || before.unsupported_data) && ++entities > 8192) return capacity;
            positions.push_back(row[0]);
            edits.push_back({unpack(row[0]), before.state, after.state,
                             static_cast<std::uint64_t>(row[2]), copy, before.unsupported_data, unpack(row[4]),
                             static_cast<std::uint64_t>(row[5]), before.kind, after.kind});
        }
        if (!attach_templates(edits, templates)) return invalid_entity;
        std::sort(positions.begin(), positions.end());
        if (std::adjacent_find(positions.begin(), positions.end()) != positions.end()) return invalid;
        {
            std::lock_guard lock(mc::net::play_store_write_mutex());
            for (const auto& edit : edits) {
                const int rc = validate(store, dim, edit.position, edit.before);
                if (rc < 0) return rc;
                if (edit.copy) {
                    const int src = validate(store, dim, edit.source, edit.after);
                    if (src < 0) return src;
                }
            }
            const int rc = mc::containers::commit_command_blocks(store, edits, destroy != 0);
            if (rc < 0) return rc;
        }
        const bool primary = dim == 0 && store == mc_store_current();
        for (const auto& edit : edits) {
            if (edit.before == edit.after) continue;
            const auto [x, y, z] = edit.position;
            if (primary || dim != 0) mc::net::play_light_mark_change_dim(dim, x, y, z, edit.before, edit.after);
            mc::net::play_broadcast_block_update(x, y, z, edit.after, dim);
        }
        return count;
    } catch (...) {
        return capacity;
    }
}

}  // namespace

extern "C" int mc_command_blocks_apply(mc_chunk_store* store, const std::int64_t* rows,
                                        int count, int destroy) {
    return apply_blocks(store, rows, count, destroy, {});
}

extern "C" int mc_command_templates_apply(mc_chunk_store* store, const std::int64_t* rows,
                                           int count, const std::uint8_t* entities, int bytes) {
    if (!entities || bytes < 1 || bytes > kTemplateBytes) return invalid_entity;
    return apply_blocks(store, rows, count, 0, {entities, static_cast<std::size_t>(bytes)});
}
