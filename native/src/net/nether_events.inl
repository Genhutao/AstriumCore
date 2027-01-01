// This module runs on the host tick. Keep plugin callbacks outside store
// locks, and discard results if a callback replaced the block or moved the
// traveller. Native code alone constructs the candidate coordinate set.
namespace portal_events {
namespace portals = mc::nether_portal;

struct Crossing {
    PlaySlotPtr player;
    int from;
    int to;
    portals::Pos hit;
    std::uint32_t state;
    std::uint64_t origin;

    bool valid() const {
        if (!player || !player->player_ready || player->closed || player->respawning ||
            player->death_event_reported || player->gamemode==3 || player->dimension!=from ||
            player->portal_travel_pending || combat_has_pending_teleport(player->entity_id) ||
            (from==0 && to==1 && !mc::rules::enabled(mc::rules::Id::EnterNether))) return false;
        ServerMoveOrigin now;
        const auto at=play_slot_position(player,&now);
        if (now.revision!=origin || std::floor(at.x)!=hit.x || std::floor(at.z)!=hit.z ||
            (std::floor(at.y)!=hit.y && std::floor(at.y+at.eye_height)!=hit.y)) return false;
        const auto* store=mc_store_dimension_store(from);
        return store && state && mc_store_get(store,hit.x,hit.y,hit.z)==state;
    }
};

template<std::size_t N>
bool coordinates(HostActionCall& call,jobject result,const char* method,
                 PortalTravelTarget& target,double (&data)[N]) {
    if (call.failed(method) || !result) return false;
    auto* env=call.env;
    auto array=static_cast<jdoubleArray>(result);
    const bool ok=env->GetArrayLength(array)==static_cast<jsize>(N);
    if (ok) env->GetDoubleArrayRegion(array,0,static_cast<jsize>(N),data);
    env->DeleteLocalRef(array);
    if (call.failed(method) || !ok) return false;
    for (const auto value : data) if (!std::isfinite(value)) return false;
    if (std::abs(data[0])>=30000000. || std::abs(data[2])>=30000000. ||
        std::abs(data[1])>30000000. || std::abs(data[3])>1e9 || std::abs(data[4])>90.) return false;
    target={target.dimension,data[0],data[1],data[2],true,static_cast<float>(data[3]),static_cast<float>(data[4])};
    return true;
}

bool search(const Crossing& entry,PortalTravelTarget& target,portals::Search& options) {
    HostActionCall call;
    if (!call.jni.player_portal) return true;
    if (!call.env) return false;
    const auto result=call.env->CallStaticObjectMethod(call.jni.bootstrap_cls,call.jni.player_portal,
        entry.player->entity_id,entry.from,entry.to,target.x,target.y,target.z);
    double data[8]{};
    if (!coordinates(call,result,"networkPlayerPortal",target,data) ||
        data[5]<0 || data[5]>128 || std::floor(data[5])!=data[5] ||
        data[6]<0 || data[6]>32 || std::floor(data[6])!=data[6] ||
        (data[7]!=0 && data[7]!=1)) return false;
    options={static_cast<int>(data[5]),static_cast<int>(data[6]),data[7]==1};
    return entry.valid();
}

bool approve(const Crossing& entry,const portals::Rows& edits) {
    HostActionCall call;
    if (!call.jni.portal_create) return true;
    auto* env=call.env;
    if (!env) return false;
    const auto size=static_cast<jsize>(edits.size());
    auto input=env->NewIntArray(size);
    if (call.failed("networkPortalCreate(allocation)") || !input) return false;
    const std::vector<jint> data(edits.begin(),edits.end());
    env->SetIntArrayRegion(input,0,size,data.data());
    if (call.failed("networkPortalCreate(rows)")) {
        env->DeleteLocalRef(input);
        return false;
    }
    const bool ok=env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.portal_create,
        entry.player->entity_id,entry.from,entry.to,input)==JNI_TRUE;
    env->DeleteLocalRef(input);
    return !call.failed("networkPortalCreate") && ok && entry.valid();
}

bool exit_event(const Crossing& entry,PortalTravelTarget& target) {
    HostActionCall call;
    if (!call.jni.portal_exit) return true;
    if (!call.env) return false;
    auto result=call.env->CallStaticObjectMethod(call.jni.bootstrap_cls,call.jni.portal_exit,
        entry.player->entity_id,entry.from,entry.to,target.x,target.y,target.z,target.yaw,target.pitch);
    double data[5]{};
    return coordinates(call,result,"networkPortalExit",target,data) && entry.valid();
}

bool safe(mc_chunk_store* store,const PortalTravelTarget& target) {
    const auto x=target.x,y=target.y,z=target.z;
    if (!store || std::abs(x)>=29999999. || std::abs(z)>=29999999. ||
        y<(target.dimension?0:-64) || y+1.8>(target.dimension?256:320)) return false;
    const int x0=static_cast<int>(std::floor(x-.3)),x1=static_cast<int>(std::floor(x+.3));
    const int z0=static_cast<int>(std::floor(z-.3)),z1=static_cast<int>(std::floor(z+.3));
    const int y0=static_cast<int>(std::floor(y)),y1=static_cast<int>(std::floor(y+1.8));
    for (int bx=x0;bx<=x1;++bx) for (int bz=z0;bz<=z1;++bz) {
        if (!dim_load_chunk(store,bx>>4,bz>>4) || !mc_store_chunk_is_loaded(store,bx>>4,bz>>4)) return false;
        for (int by=y0;by<=y1;++by) {
            const auto state=mc_store_get(store,bx,by,bz);
            if (mc::collision::bounds(state,bx,by,bz).overlaps(x-.3,y,z-.3,x+.3,y+1.8,z+.3)) return false;
            if (state) {
                const auto name=dim_block_name(store,bx,by,bz);
                if (name=="lava" || name=="fire" || name=="soul_fire") return false;
            }
        }
    }
    return true;
}

bool cross(const PlaySlotPtr& player,int from,portals::Pos hit) {
    auto* source=mc_store_dimension_store(from);
    const int to=1-from;
    auto* store=mc_store_dimension_store(to);
    if (!source || !store || dim_block_name(source,hit.x,hit.y,hit.z)!="nether_portal") return false;
    ServerMoveOrigin origin;
    const auto pos=play_slot_position(player,&origin);
    const Crossing entry{player,from,to,hit,mc_store_get(source,hit.x,hit.y,hit.z),origin.revision};
    if (!entry.valid()) return false;
    const double scale=from==0?.125:8.;
    const auto bounded=[scale](double v) { return std::clamp(v*scale,-29999000.,29999000.); };
    PortalTravelTarget target{to,bounded(pos.x),pos.y,bounded(pos.z),true,pos.yaw,pos.pitch};
    portals::Search options{to==1?16:128,16,true};
    if (!search(entry,target,options)) return false;
    const portals::Pos at{static_cast<int>(std::floor(target.x)),static_cast<int>(std::floor(target.y)),
                          static_cast<int>(std::floor(target.z))};
    portals::Rows edits;
    portals::Pos landing{};
    if (!portals::plan_destination(store,at,options,landing,edits) || !entry.valid()) return false;
    if (!edits.empty() && (!approve(entry,edits) ||
        !portals::install_destination(store,edits))) return false;
    target.x=landing.x+.5; target.y=landing.y; target.z=landing.z+.5;
    const auto block=mc_store_get(store,landing.x,landing.y,landing.z);
    if (!block || !exit_event(entry,target) ||
        mc_store_get(store,landing.x,landing.y,landing.z)!=block ||
        !safe(store,target) || !entry.valid()) return false;
    player->portal_cooldown.store(PlaySlot::portal_delay,std::memory_order_release);
    player->queue_portal_target(target,0);
    log_net_hot("play portal travel requested: player=%d %s -> %s pos=(%.2f,%.2f,%.2f) -> (%.2f,%.2f,%.2f)",
        player->entity_id,from==0?"overworld":"the_nether",to==1?"the_nether":"overworld",
        pos.x,pos.y,pos.z,target.x,target.y,target.z);
    return true;
}
} // namespace portal_events
