// Included in the PLAY host after HostActionCall. Bukkit can mutate the
// world in either event. Never retain a dense pool reference over a callback.
namespace {
namespace rose_tick {
bool touch(HostActionCall& call,int dimension,int wire,int x,int y,int z) {
    if (!call.env || !call.jni.rose_contact) return false;
    call.env->CallStaticVoidMethod(call.jni.bootstrap_cls,call.jni.rose_contact,
                                   dimension,wire,x,y,z);
    return !call.failed("networkWitherRose");
}

bool mobs(mc_chunk_store* store,int dimension,std::span<const mc_mob_view> rows) {
    bool dispatched=false;
    for (const auto& mob : rows) {
        if (mob.health<=0 || mob.pool_slot<0 || !mob.wire_id) continue;
        const auto* type=mc_mobs_type_by_id(mob.net_type);
        if (!type) continue;
        const double scale=mc::mobs::size_scale(mob);
        mc::roses::for_each(store,mob.x,mob.y,mob.z,type->width*scale,type->height*scale,
            [&](int x,int y,int z) {
                dispatched=true;
                HostActionCall call;
                return touch(call,dimension,static_cast<int>(mob.wire_id),x,y,z);
            });
    }
    return dispatched;
}

bool player(HostActionCall& call,mc_chunk_store* store,int dimension,int wire,const PlayPosition& pos) {
    if (!call.env || !call.jni.rose_size || !call.jni.rose_contact) return false;
    const auto size=static_cast<std::uint64_t>(call.env->CallStaticLongMethod(
        call.jni.bootstrap_cls,call.jni.rose_size,wire));
    if (call.failed("networkRosePlayerSize") || !size) return false;
    const float width=std::bit_cast<float>(static_cast<std::uint32_t>(size >> 32));
    const float height=std::bit_cast<float>(static_cast<std::uint32_t>(size));
    bool dispatched=false;
    mc::roses::for_each(store,pos.x,pos.y,pos.z,width,height,[&](int x,int y,int z) {
        dispatched=true;
        return touch(call,dimension,wire,x,y,z);
    });
    return dispatched;
}
} // namespace rose_tick
} // namespace
