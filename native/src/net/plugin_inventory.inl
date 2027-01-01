// Plugin-defined storage uses the same click planner, cursor and revision
// validation as physical chests. No block at a fabricated position is read.
bool plugin_layout(int menu, int size, std::string_view type) {
    if (menu >= 0 && menu <= 5 && size == (menu + 1) * 9)
        return type == "CHEST" || (menu == 2 && (type == "ENDER_CHEST" || type == "BARREL"));
    if (menu == 6) return size == 9 && (type == "DROPPER" || type == "DISPENSER");
    if (menu == kPlayMenuTypeHopper) return size == 5 && type == "HOPPER";
    return menu == 20 && size == 27 && type == "SHULKER_BOX";
}

EnderRead read_plugin_inventory(int entity, StoredWindow& view, int menu,
                                mc::containers::Revision previous = 0) {
    auto& jni = inventory_jni();
    if (!jni.read_custom || !jni.click_custom || !jni.edit_custom || !jni.close_custom)
        return EnderRead::failed;
    bool attached = false;
    auto* env = inventory_attach(jni, attached);
    if (!env) return EnderRead::failed;
    struct Detach {
        InventoryJni& jni;
        bool attached;
        ~Detach() { inventory_detach(jni, attached); }
    } detach{jni, attached};
    auto data = static_cast<jbyteArray>(env->CallStaticObjectMethod(
        jni.cls, jni.read_custom, entity, static_cast<jlong>(previous)));
    if (env->ExceptionCheck() || !data) {
        inventory_jni_note_exception(env, "readCustom");
        return EnderRead::failed;
    }
    const auto n = env->GetArrayLength(data);
    if (!n || static_cast<std::size_t>(n) > mc::net::ender::kMaxBytes) {
        env->DeleteLocalRef(data);
        return !n && previous ? EnderRead::unchanged : EnderRead::failed;
    }
    std::vector<std::uint8_t> bytes(n);
    env->GetByteArrayRegion(data, 0, n, reinterpret_cast<jbyte*>(bytes.data()));
    env->DeleteLocalRef(data);
    if (env->ExceptionCheck()) {
        inventory_jni_note_exception(env, "readCustom(bytes)");
        return EnderRead::failed;
    }
    using mc::net::CodecError;
    mc::net::Reader reader(bytes.data(), bytes.size());
    std::int64_t revision;
    std::int32_t limit;
    std::uint8_t size;
    std::uint16_t length;
    const std::uint8_t* name;
    if (reader.read_i64(revision) != CodecError::none || revision < 1 ||
        reader.read_i32(limit) != CodecError::none || limit < 1 ||
        reader.read_u8(size) != CodecError::none || size > container_slots::kMaxTopSlots ||
        reader.read_u16(length) != CodecError::none || length > 32 ||
        reader.read_bytes(length, name) != CodecError::none) return EnderRead::failed;
    view.custom_type.assign(reinterpret_cast<const char*>(name), length);
    if (!plugin_layout(menu, size, view.custom_type)) return EnderRead::failed;
    view.ender_limit = limit;
    view.storage.revision = static_cast<mc::containers::Revision>(revision);
    view.storage.slot_count = (std::min)(static_cast<int>(size), mc::containers::kMaxSlots);
    view.forced_menu = size == 5 ? container_slots::MenuKind::hopper : container_slots::MenuKind::chest;
    if (size > view.storage.slot_count) {
        view.second.emplace();
        view.second->slot_count = size - view.storage.slot_count;
    }
    std::uint64_t seen = 0;
    while (!reader.empty()) {
        mc::containers::SlotEdit entry;
        if (!mc::net::ender::read_entry(reader, size, false, seen, entry)) return EnderRead::failed;
        auto& stack = entry.slot < view.storage.slot_count ? view.storage.slots[entry.slot]
            : view.second->slots[entry.slot - view.storage.slot_count];
        stack = std::move(entry.after);
    }
    return EnderRead::changed;
}

bool sync_plugin_inventory(PlayRuntime& r, const mc::net::PlayWindowClick* click) {
    const int entity = r.slot->entity_id;
    const InventoryEntityScope scope(entity);
    StoredWindow view;
    auto read = read_plugin_inventory(entity, view, r.protocol_menu, click ? 0 : r.stored_window_revision);
    if (read == EnderRead::unchanged) return true;
    if (read == EnderRead::failed || !encode_stored_window(view)) return close_stored_window(r);
    if (click) {
        container_tx::PreparedClick prepared;
        const auto player = play_slot_position(r.slot);
        const mc::containers::Position pos{static_cast<int>(std::floor(player.x)),
                                          static_cast<int>(std::floor(player.y)),
                                          static_cast<int>(std::floor(player.z))};
        const bool moved = click->state_id == r.window_state_id &&
            r.stored_window_revision == view.storage.revision && supported_click(*click) &&
            refresh_runtime_gamemode(r, r.slot->conn_index) != 3 &&
            apply_menu_click(entity, *click, prepared, &view, mc_store_current(), pos,
                             true, nullptr, &r.menu_cursor, &r.cursor_drop);
        if (!moved) ++r.window_click_rejected;
        else if (prepared.transaction.change_count) ++r.window_click_set_slots;
        StoredWindow after;
        read = read_plugin_inventory(entity, after, r.protocol_menu, view.storage.revision);
        if (read == EnderRead::failed) return close_stored_window(r);
        if (read == EnderRead::changed) {
            if (!encode_stored_window(after)) return close_stored_window(r);
            view = std::move(after);
        }
    }
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(r);
    WriteBuffer frame;
    int state = (r.window_state_id + 1) & 0x7fff;
    if (!append_stored_window(frame, entity, r.open_window_id, state, view, inventory, &r.menu_cursor))
        return close_stored_window(r);
    if (!play_slot_send_frame(r.slot, frame)) return false;
    r.window_state_id = state;
    r.stored_window_revision = view.storage.revision;
    return true;
}
