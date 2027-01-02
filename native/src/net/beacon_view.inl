// Used by both the network menu and Bukkit inventory snapshots. Unlike
// a chest only the properties are shared. The input lives on PlayRuntime.
namespace beacon_menu {
std::array<int,3> properties(const mc::beacons::Beacon& row) {
    return {row.levels,row.primary,row.secondary};
}
bool snapshot(const mc_chunk_store* store, mc::containers::Position p,
              const BeaconWindow& window, StoredWindow& view,
              std::array<int,3>* current = nullptr) {
    mc::beacons::Beacon row;
    if (!store || !mc::beacons::read(store,{p.x,p.y,p.z},row) ||
        (window.instance && row.instance != window.instance)) return false;
    view.forced_menu = container_slots::MenuKind::beacon;
    view.storage.slot_count = 1;
    view.storage.slots[0] = window.payment;
    view.storage.revision = row.instance;
    view.storage.incarnation = row.instance;
    view.storage.presentation = row.presentation;
    if (current) *current = properties(row);
    return encode_stored_window(view);
}
void append(WriteBuffer& frame, int id, const std::array<int,3>& data) {
    for (int i=0; i<3; ++i) mc::net::append_play_container_set_data(frame,id,i,data[i]);
}
} // namespace beacon_menu
