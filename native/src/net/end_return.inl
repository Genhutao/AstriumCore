// Only read the return area. A furnace, player build or bed at the world
// spawn must survive the trip. Search the original column first, then close
// neighbours. No ticket is issued if every loaded landing is unsafe.
namespace end_return {

bool hazard(std::string_view name) {
    return survival_is_water(name) || survival_is_lava(name) || survival_is_fire(name) ||
        name=="powder_snow" || name=="cactus" || name=="magma_block" ||
        name=="campfire" || name=="soul_campfire" || name=="sweet_berry_bush" ||
        name=="wither_rose" || name=="pointed_dripstone" || name=="nether_portal" ||
        name=="end_gateway" || name=="end_portal";
}

bool entrance(mc_chunk_store* store,double x,double y,double z) {
    if (!portal_events::safe(store,{0,x,y,z})) return false;
    const int bx=static_cast<int>(std::floor(x)), by=static_cast<int>(std::floor(y)),
              bz=static_cast<int>(std::floor(z));
    const auto feet=dim_block_name(store,bx,by,bz);
    const auto head=dim_block_name(store,bx,static_cast<int>(std::floor(y+1.62)),bz);
    return (feet=="end_portal" && (head=="end_portal" || !hazard(head))) ||
           (head=="end_portal" && !hazard(feet));
}

bool fallback(mc_chunk_store* store,double& x,double& y,double& z) {
    const auto spawn=play_world_spawn();
    const int sy=std::clamp(static_cast<int>(spawn.y),-63,318);
    const auto column=[&](int bx,int bz,bool full) {
        if (std::abs(bx)>=29999999 || std::abs(bz)>=29999999 ||
            (!mc_store_chunk_is_loaded(store,bx>>4,bz>>4) &&
             (!dim_load_chunk(store,bx>>4,bz>>4) || !mc_store_chunk_is_loaded(store,bx>>4,bz>>4))))
            return false;
        const auto test=[&](int by) {
            if (by < -63 || by > 318) return false;
            const auto support=mc_store_get(store,bx,by-1,bz);
            if (!support) return false;
            const double cx=bx+.5, cz=bz+.5;
            const auto top=mc::collision::bounds(support,bx,by-1,bz).surface(
                    cx-.3,cz-.3,cx+.3,cz+.3,by+1.e-6);
            if (std::abs(top-by)>1.e-6 || hazard(dim_block_name(store,bx,by-1,bz))) return false;
            for (int i=by;i<=by+1;++i)
                if (mc_store_get(store,bx,i,bz) && hazard(dim_block_name(store,bx,i,bz))) return false;
            if (!portal_events::safe(store,{0,cx,static_cast<double>(by),cz})) return false;
            x=cx; y=by; z=cz;
            return true;
        };
        if (!full && test(sy)) return true;
        for (int d=full?5:1;d<=(full?381:4);++d) if (test(sy+d) || test(sy-d)) return true;
        return false;
    };
    for (bool full : {false,true}) for (int r=0;r<=(full?2:8);++r)
        for (int dx=-r;dx<=r;++dx) for (int dz=-r;dz<=r;++dz)
            if ((std::abs(dx)==r || std::abs(dz)==r) && column(spawn.x+dx,spawn.z+dz,full)) return true;
    return false;
}

// An unavailable fallback must not strand a player who has a usable bed
// or anchor. Legacy bridges can still use the validated local destination.
bool decide(const portal_events::Crossing& entry,bool available,PortalTravelTarget& target) {
    HostActionCall call;
    if (!call.jni.end_portal) return available;
    if (!call.env) return false;
    const auto result=call.env->CallStaticObjectMethod(call.jni.bootstrap_cls,call.jni.end_portal,
        entry.player->entity_id,entry.from,available ? JNI_TRUE : JNI_FALSE,target.x,target.y,target.z);
    double data[6]{};
    if (!portal_events::coordinates(call,result,"networkEndPortal",target,data) ||
        (entry.from==0 ? data[5]!=2 : (data[5]!=0 && data[5]!=1))) return false;
    target.dimension=static_cast<int>(data[5]);
    return true;
}

bool cross(const PlaySlotPtr& player,int from,portal_events::portals::Pos hit,std::int32_t now) {
    auto* source=mc_store_dimension_store(from);
    const int to=from==0?2:0;
    auto* store=mc_store_dimension_store(to);
    if (!source || !store || dim_block_name(source,hit.x,hit.y,hit.z)!="end_portal") return false;
    ServerMoveOrigin origin;
    const auto pos=play_slot_position(player,&origin);
    const portal_events::Crossing entry{player,from,to,hit,mc_store_get(source,hit.x,hit.y,hit.z),origin.revision};
    if (!entry.valid()) return false;

    constexpr auto spawn=mc::end_layout::kSpawn;
    PortalTravelTarget target{to,spawn.x+.5,spawn.y+1.,spawn.z+.5,true,pos.yaw,pos.pitch};
    bool available=from==0;
    if (from==2) {
        if (player->end_return_valid.load(std::memory_order_acquire)) {
            target.x=player->end_return_x;
            target.y=player->end_return_y;
            target.z=player->end_return_z;
            available=entrance(store,target.x,target.y,target.z);
        }
        if (!available) available=fallback(store,target.x,target.y,target.z);
    }
    if (!decide(entry,available,target) || !entry.valid()) return false;
    store=mc_store_dimension_store(target.dimension);
    if (!store) return false;
    // A cancelled proposal never resets the obsidian pad or starts a fight.
    if (from==0) {
        mc_store_set_thread_current(store);
        const bool prepared=end_world::arrival(store,player->gamemode==0);
        mc_store_set_thread_current(nullptr);
        if (!prepared) return false;
    }
    if (!portal_events::safe(store,target) || !entry.valid()) return false;

    if (from==0) {
        player->end_return_x=pos.x;
        player->end_return_y=pos.y;
        player->end_return_z=pos.z;
        player->end_return_valid.store(true,std::memory_order_release);
    } else {
        player->end_return_valid.store(false,std::memory_order_release);
        player->portal_cooldown.store(PlaySlot::portal_delay,std::memory_order_release);
    }
    player->queue_portal_target(target,static_cast<std::int32_t>(static_cast<unsigned>(now)+40u));
    log_net("play end portal travel requested: player=%d %s -> %s "
            "pos=(%.2f,%.2f,%.2f) -> (%.2f,%.2f,%.2f) [40 ticks]",
            player->entity_id,from==0?"overworld":"the_end",
            target.dimension==2?"the_end":target.dimension==1?"the_nether":"overworld",
            pos.x,pos.y,pos.z,target.x,target.y,target.z);
    return true;
}
} // namespace end_return
