// Compare both the complete menu image (including cursor, payment and
// generation) and tile bytes. A listener can replace either independently.
jboolean JNICALL settle_beacon(JNIEnv* env, jclass, jint entity, jbyteArray menu,
                               jlong instance, jbyteArray expected, jbyteArray proposal, jboolean consume) {
    int dimension;
    mc::containers::Position pos{};
    try {
        std::vector<std::uint8_t> before, old_data, new_data;
        if (!menu_bridge::get_bytes(env,menu,before) ||
            !menu_bridge::get_bytes(env,expected,old_data) ||
            !menu_bridge::get_bytes(env,proposal,new_data)) return JNI_FALSE;
        menu_bridge::Access access;
        if (!access.begin(entity) || !access.store) return JNI_FALSE;
        const InventoryEntityScope scope(entity);
        auto& r = *access.owner;
        auto& session = r.beacon;
        pos = access.pos;
        if (r.open_window_kind != kOpenWindowBeacon || !beacon_menu::in_range(access.slot,pos) ||
            session.instance != static_cast<std::uint64_t>(instance) ||
            session.payment.count != 1 || !session.drop ||
            !furnace_item_in_tag("beacon_payment_items",session.payment.id.c_str()) ||
            refresh_runtime_gamemode(r,access.slot->conn_index) == 3) return JNI_FALSE;
        StoredWindow view;
        WriteBuffer bytes;
        if (!access.image(view,bytes) || bytes.size() != before.size() ||
            !std::equal(before.begin(),before.end(),bytes.data())) return JNI_FALSE;
        dimension = mc_store_dimension(access.store);
        const mc::beacons::Pos p{pos.x,pos.y,pos.z};
        mc::beacons::Beacon row;
        if (!mc::beacons::read(access.store,p,row) || row.levels <= 0 ||
            mc::beacons::measure(access.store,p) != row.levels ||
            !mc::beacons::write(access.store,p,session.instance,old_data,new_data)) return JNI_FALSE;
        // No allocation, plugin or fallible step between publication and payment.
        if (consume == JNI_TRUE) {
            session.payment = {};
            session.drop.reset();
        }
    } catch (...) { return JNI_FALSE; }
    try { mc::net::publish_beacon(dimension,pos.x,pos.y,pos.z); } catch (...) {}
    return JNI_TRUE;
}
