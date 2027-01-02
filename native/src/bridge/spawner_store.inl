// Included in store.cpp after the chunk and store definitions. Only scans
// sections whose palette contains a cage. It never opens neighbouring chunks.
// A blank cage is available to plugins and clients but costs no AI work.
void index_spawners(mc_chunk_store& store, store_chunk& chunk) noexcept {
    const auto& extra = chunk.extras;
    unsigned char next = 0;
    if (!extra.invalid_spawners && extra.spawners) {
        for (const auto& row : *extra.spawners) {
            if (!row.data || row.delay < -1) continue;
            next = 1;
            if (row.entity_type >= 0) {
                next = 2;
                break;
            }
        }
    }
    // The chunk is either unpublished or protected by the metadata mutex.
    const auto old = chunk.spawner_status.exchange(next, std::memory_order_release);
    if (old != 2 && next == 2) store.active_spawner_chunks.fetch_add(1, std::memory_order_release);
    if (old == 2 && next != 2) store.active_spawner_chunks.fetch_sub(1, std::memory_order_release);
}

void load_spawners(store_chunk& chunk, int cx, int cz, std::uint32_t sections) {
    using namespace mc::spawners;
    auto& extra = chunk.extras;
    if (extra.invalid_spawners) return;
    if (extra.spawners) {
        for (const auto& row : *extra.spawners) {
            if ((row.x >> 4) != cx || (row.z >> 4) != cz) {
                extra.invalid_spawners = true;
                return;
            }
        }
    }
    std::shared_ptr<Spawners> rows;
    while (sections) {
        const int sy = std::countr_zero(sections);
        sections &= sections - 1;
        const auto* blocks = chunk.sections[sy].load(std::memory_order_relaxed);
        if (!blocks) continue;
        for (int i=0; i<static_cast<int>(kBlocksPerSec); ++i) {
            if (blocks[i] != state()) continue;
            const Pos pos{cx*16+(i&15),sy*16-64+(i>>8),cz*16+((i>>4)&15)};
            // An unrecognised row is the sole owner of that position. Never
            // replace its custom spawn data with an empty or blaze template.
            if (extra.spawners && locate(*extra.spawners,pos) != extra.spawners->end()) continue;
            if (!rows) {
                rows = std::make_shared<Spawners>();
                if (extra.spawners) *rows = *extra.spawners;
            }
            if (!initial(pos,*rows,kEmptyType)) {
                extra.invalid_spawners = true;
                return;
            }
            rows->back().changed = false;
        }
    }
    if (rows) extra.spawners = std::move(rows);
}

void note_spawner_change(mc_chunk_store& store, store_chunk& chunk, mc::spawners::Pos pos,
                         std::uint32_t after) {
    using namespace mc::spawners;
    std::unique_lock guard(store.metadata.mutex);
    auto& extra = chunk.extras;
    if (extra.invalid_spawners || mc_store_get(&store,pos.x,pos.y,pos.z) != after) return;
    auto rows = std::make_shared<Spawners>();
    if (extra.spawners) *rows = *extra.spawners;
    auto it = locate(*rows,pos);
    if (after == state()) {
        // A block placement always starts empty. Only fortress generation
        // and an explicit configuration are allowed to arm it.
        if (it != rows->end()) it->data.reset();
        if (!initial(pos,*rows,kEmptyType)) return;
    } else {
        if (it == rows->end() || !it->data) return;
        it->data.reset();
        it->delay = -2;
        it->entity_type = kEmptyType;
        it->changed = true;
    }
    extra.replace_spawners = true;
    extra.spawners = std::move(rows);
    index_spawners(store,chunk);
}

bool publish_spawner_timers(mc_chunk_store* store, int cx, int cz, mc::chunkdata::Snapshot& extra,
                            std::shared_ptr<mc::chunkdata::Spawners> rows) {
    if (mc_world_dirty_mark_chunk_dim(mc_store_dimension(store),cx,cz) != MC_WS_OK) return false;
    extra.spawners = std::move(rows);
    extra.replace_spawners = true;
    return true;
}
