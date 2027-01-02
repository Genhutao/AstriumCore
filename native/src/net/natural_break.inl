// Included in the play bridge after the container and two-cell commit helpers.
// Bukkit Block.breakNaturally has no player, does not fire a synthetic player
// break event and does not consume the tool supplied as loot context.
bool break_naturally(mc_chunk_store* store, int x, int y, int z, int before, int after,
                     std::uint64_t generation, int sibling, std::span<const NaturalDrop> items,
                     int xp, int effect) {
    static_assert(kMaxNaturalPatch == MC_ITEMDROP_NBT_STRIDE);
    const int dim = mc_store_dimension(store);
    if (!store || dim < 0 || dim > 2 || before <= 0 || before > 65535 || after < 0 || after > 65535 ||
        before == after || items.size() > kMaxNaturalDrops || xp < 0 ||
        (effect != 0 && effect != 1009 && effect != 2001) ||
        x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000 ||
        y < (dim == 0 ? -64 : 0) || y >= (dim == 0 ? 320 : 256) ||
        !mc_store_chunk_is_loaded(store, x >> 4, z >> 4)) return false;
    ManagedPlacement action{};
    action.store = store;
    action.position = {x, y, z};
    action.before = static_cast<std::uint32_t>(before);
    action.after = static_cast<std::uint32_t>(after);
    action.generation = generation;
    if (play_store_read_block(store, x, y, z) != action.before) return false;

    // Keep the backing storage for component patches alive up to reserve().
    std::array<mc_itemdrop_batch_entry, kMaxNaturalDrops + 2 * mc::containers::kMaxSlots> entries;
    std::uint32_t size = 0;
    const bool tile = g_do_tile_drops.load(std::memory_order_relaxed);
    if (tile) {
        for (const auto& item : items) {
            if (item.patch.size() > kMaxNaturalPatch) return false;
            entries[size++] = {item.item, item.count, item.patch.empty() ? nullptr : item.patch.data(),
                               static_cast<std::uint32_t>(item.patch.size())};
        }
    }

    const auto kind = mc::containers::kind_of_state(action.before);
    const bool managed = kind != mc::containers::Kind::none;
    const bool vertical_pair = vertical::index_of(action.before) != 0;
    std::unique_ptr<StoredWindow> encoded;
    if (vertical_pair || beds::is_bed(action.before)) {
        action.pair = vertical_pair ? vertical::removal(store, x, y, z, action.before)
                                    : beds::removal(store, x, y, z, action.before);
        if (!action.pair || after != 0 || sibling != static_cast<int>(action.pair->other_before)) return false;
    } else if (sibling >= 0 && !managed) {
        // Seagrass, small dripleaf and mature pitcher crops also have halves.
        // Their water/age properties do not use the ordinary door profiles.
        const auto half = beds::property(action.before, "half");
        if (half != "lower" && half != "upper") return false;
        const bool lower = half == "lower";
        PairedBlock pair{x, y, z, x, y + (lower ? 1 : -1), z, action.before, action.after,
                         static_cast<std::uint32_t>(sibling), static_cast<std::uint32_t>(sibling), dim};
        if (!pair.matches(store)) return false;
        if (mc_reg_block_of_state_exact(pair.other_before) == mc_reg_block_of_state_exact(action.before) &&
            beds::property(pair.other_before, "half") == (lower ? "upper" : "lower")) {
            const auto fluid = beds::property(pair.other_before, "waterlogged");
            // Tall seagrass is always water. For a waterloggable other half
            // preserve that half's own fluid even when the clicked half is dry.
            if (fluid == "true") {
                const int water = mc_reg_find_block("water");
                if (water < 0) return false;
                pair.other_after = mc_reg_block_default_state(static_cast<std::uint32_t>(water));
            } else pair.other_after = fluid == "false" ? 0 : action.after;
        }
        action.pair = pair;
    } else if (managed) {
        // Command reads supply revisions only for a live managed block.
        // A tombstone from a removed chest must not veto its replacement.
        if (mc::containers::block_generation(store, action.position) != generation) return false;
        mc::containers::Snapshot snapshot;
        if (mc::containers::kind_of_state(action.after) != mc::containers::Kind::none ||
            mc::containers::read(store, action.position, kind, snapshot) != mc::containers::Status::ok ||
            (generation && snapshot.revision != generation)) return false;
        action.generation = snapshot.revision;
        if (mc::containers::chest_kind(kind) && !mc::containers::preview_chest_action(store, action.position,
                action.before, action.after, action.chest.emplace())) return false;
        if (kind == mc::containers::Kind::shulker_box) {
            // getDrops already packed all slots into one item at this revision.
            if (tile && (items.size() != 1 || items[0].count != 1 ||
                         items[0].item != inventory_network_item_id_of_state(before))) return false;
        } else {
            // Even a wrong tool drops the contents of an ordinary container.
            encoded = std::make_unique<StoredWindow>();
            if (!append_container_drops(snapshot, *encoded, entries, size)) return false;
        }
    }

    mc_itemdrop_batch drops;
    if (size && drops.reserve(x + .5, y + .25, z + .5, entries.data(), size,
                              registered_drop_extension, dim) != MC_ITEMDROP_OK) return false;
    mc::experience::RewardTicket ticket;
    const std::uint8_t no_player[16]{};
    if (tile && xp > 0 && !ticket.reserve(dim, no_player, x + .5, y + .5, z + .5)) return false;

    WriteBuffer particles;
    if (effect) append_level_event(particles, action.position, effect, effect == 1009 ? 0 : before);
    if (action.pair) {
        if (!action.pair->commit(store)) return false;
    } else if (managed) {
        std::lock_guard writer(play_store_write_mutex());
        if (mc::containers::apply_block(store, action.position, action.before, action.after, action.generation,
                nullptr, action.chest ? &*action.chest : nullptr) != mc::containers::Status::ok) return false;
    } else {
        // Command edits already enforce the state and revision witnesses, dirty
        // marking, light invalidation, and dimension-scoped Block Update.
        const std::uint64_t pos = (static_cast<std::uint64_t>(x) << 38) |
                ((static_cast<std::uint64_t>(z) & 0x3ffffff) << 12) | (y & 0xfff);
        const std::int64_t row[mc::command::kEditWords] = {static_cast<std::int64_t>(pos), before,
                static_cast<std::int64_t>(generation), after, INT64_MIN, 0};
        if (mc_command_blocks_apply(store, row, 1, 0) != 1) return false;
    }
    // No socket operations while holding inventory, repository or store locks.
    if (size) drops.publish(dim);
    if (tile && xp > 0) ticket.commit(xp, mc::experience::SpawnReason::block_break);
    if (managed || action.pair) publish_managed_block(action);
    if (effect) {
        for (const auto& slot : play_slots_snapshot_all()) {
            if (!slot || slot->dimension != dim) continue;
            const auto p = play_slot_position(slot);
            const double dx = p.x - (x + .5), dy = p.y - (y + .5), dz = p.z - (z + .5);
            if (dx*dx + dy*dy + dz*dz < 64.*64.) (void)send_in_view(slot, particles, dim, x >> 4, z >> 4);
        }
    }
    return true;
}
