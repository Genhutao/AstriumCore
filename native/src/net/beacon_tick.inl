// Called after the per-dimension simulation snapshot has released its lock.
// No terrain, view or metadata lock may be held across a plugin callback.
void publish_beacon(int dim, int x, int y, int z) {
    auto* store = dim==0 ? mc_store_current() : mc_store_dimension_store(dim);
    mc::chunkdata::Beacon row;
    if (!mc::beacons::read(store,{x,y,z},row) || !row.display) return;
    WriteBuffer payload, frame;
    payload.append_i64(end_world::packed(x,y,z));
    payload.append_varint(mc::beacons::kType);
    payload.append(row.display->data(),row.display->size());
    packet_append(frame,0x06,payload.data(),payload.size());
    end_world::send_near(frame,dim,x,z);
}

namespace beacon_tick {
void update(mc_chunk_store* store, int dim, const mc::chunkdata::Beacons& beacons, bool pulse) {
    for (const auto& row : beacons) {
        const auto pos=mc::beacons::at(row);
        const int now=row.data ? mc::beacons::measure(store,pos) : 0;
        if (now<0) continue;
        if (row.data && row.levels!=now) {
            if (!mc::beacons::refresh(store,row,now)) continue;
            publish_beacon(dim,row.x,row.y,row.z);
        }
        if ((now>0)==(row.levels>0) && !(now && pulse)) continue;
        HostActionCall call;
        if (!call.env || !call.jni.beacon_tick) continue;
        call.env->CallStaticVoidMethod(call.jni.bootstrap_cls,call.jni.beacon_tick,
            dim,row.x,row.y,row.z,row.levels,now,static_cast<jlong>(row.instance),
            static_cast<jboolean>(pulse));
        call.failed("networkBeaconTick");
    }
}
} // namespace beacon_tick
