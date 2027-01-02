// The actual payment is local to this session. Changes to a beacon made
// by another viewer update only its three data slots, never this input.
namespace beacon_menu {
bool in_range(const PlaySlotPtr& slot, mc::containers::Position p) {
    const auto player = play_slot_position(slot);
    const auto dx = player.x-(p.x+0.5), dy = player.y-(p.y+0.5), dz = player.z-(p.z+0.5);
    return dx*dx+dy*dy+dz*dz <= 64.0;
}
bool sync(PlayRuntime& r, const mc::net::PlayWindowClick* click, bool force = false) {
    const int entity = r.slot->entity_id;
    const InventoryEntityScope scope(entity);
    const int dim = r.slot->dimension.load(std::memory_order_acquire);
    auto* store = mc_store_dimension_store(dim);
    if (!store && !dim) store = mc_store_current();
    const mc::containers::Position pos{r.open_window_x,r.open_window_y,r.open_window_z};
    if (!store || !in_range(r.slot,pos)) return close_stored_window(r);
    if (!click && !force) {
        mc::beacons::Beacon row;
        if (!mc::beacons::read(store,{pos.x,pos.y,pos.z},row) || row.instance != r.beacon.instance)
            return close_stored_window(r);
        const auto data = properties(row);
        if (data == r.beacon.properties) return true;
        WriteBuffer frame;
        append(frame,r.open_window_id,data);
        if (!play_slot_send_frame(r.slot,frame)) return false;
        r.beacon.properties = data;
        return true;
    }
    StoredWindow view;
    std::array<int,3> data;
    if (!snapshot(store,pos,r.beacon,view,&data)) return close_stored_window(r);
    if (click) {
        container_tx::PreparedClick prepared;
        if (click->state_id != r.window_state_id || !supported_click(*click) ||
            refresh_runtime_gamemode(r,r.slot->conn_index) == 3 ||
            !apply_menu_click(entity,*click,prepared,&view,store,pos,false,nullptr,
                &r.menu_cursor,&r.cursor_drop,nullptr,nullptr,nullptr,nullptr,nullptr,nullptr,&r.beacon)) {
            ++r.window_click_rejected;
        } else {
            if (prepared.transaction.change_count) ++r.window_click_set_slots;
            view = {};
            if (!snapshot(store,pos,r.beacon,view,&data)) return close_stored_window(r);
        }
    }
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(r);
    WriteBuffer frame;
    const int state = (r.window_state_id+1)&0x7fff;
    if (!append_stored_window(frame,entity,r.open_window_id,state,view,inventory,&r.menu_cursor))
        return close_stored_window(r);
    append(frame,r.open_window_id,data);
    if (!play_slot_send_frame(r.slot,frame)) return false;
    r.window_state_id = state;
    r.beacon.properties = data;
    return true;
}

bool select(const mc::net::PacketView& packet, PlayRuntime& r, std::string& why) {
    mc::net::Reader reader(packet.payload,packet.length);
    auto effect = [&](std::int32_t& id) {
        std::uint8_t present;
        if (reader.read_u8(present) != mc::net::CodecError::none || present > 1) return false;
        return !present || (reader.read_varint(id) == mc::net::CodecError::none && id >= 0);
    };
    std::int32_t primary = -1, secondary = -1;
    if (!effect(primary) || !effect(secondary) || !reader.empty()) {
        why = "play: invalid Set Beacon Effect payload";
        return false;
    }
    std::uint64_t generation;
    int entity;
    {
        std::lock_guard guard(r.menu_mutex);
        if (!r.slot || r.open_window_kind != kOpenWindowBeacon) return true;
        generation = r.menu_generation;
        entity = r.slot->entity_id;
    }
    // Never hold a player, inventory or store lock during an event. A
    // listener can close this exact window or open another on the same tile.
    auto& jni = inventory_jni();
    if (jni.select_beacon && primary >= 0) {
        bool attached = false;
        if (auto* env = inventory_attach(jni,attached)) {
            env->CallStaticBooleanMethod(jni.cls,jni.select_beacon,entity,
                                         static_cast<jlong>(generation),primary,secondary);
            inventory_jni_note_exception(env,"selectBeacon");
            inventory_detach(jni,attached);
        }
    }
    std::lock_guard guard(r.menu_mutex);
    if (r.menu_generation != generation || r.open_window_kind != kOpenWindowBeacon) return true;
    std::lock_guard lock(r.slot->inventory_sync_mutex);
    return sync(r,nullptr,true);
}
} // namespace beacon_menu
