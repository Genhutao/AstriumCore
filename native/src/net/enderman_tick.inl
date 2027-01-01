// Included after fireball_tick.inl to share environmental damage and the
// event/death path. The world tick hands off values, never references.
namespace enderman_tick {
namespace en=mc::mobs::enderman;
using en::Point;
using en::Reason;

bool actor(int wire,int& dimension,mc_mob_view& result) {
    return wire>0 && mc::mobs::lookup(static_cast<std::uint32_t>(wire),dimension,result) &&
           result.net_type==en::type && result.health>0. && result.pool_slot>=0;
}

bool eligible(const PlaySlotPtr& p,int dim) {
    return available_for_combat(p) && p->dimension==dim && p->player_ready &&
        p->gamemode!=1 && !combat_has_pending_teleport(p->entity_id);
}

bool gaze(const PlaySlotPtr& viewer,const mc_mob_view& m,int dim) {
    if (!eligible(viewer,dim) || !sees_mob(viewer,dim,static_cast<int>(m.wire_id))) return false;
    const auto pos=play_slot_position(viewer);
    const double dx=m.x-pos.x,dy=m.y-pos.y,dz=m.z-pos.z;
    if (dx*dx+dy*dy+dz*dz>en::follow_sq ||
        !en::looking(en::look(pos.yaw,pos.pitch),dx,dy+en::eye-pos.eye_height,dz)) return false;
    const auto* store=mc_store_dimension_store(dim);
    const mc::collision::Ray ray(m.x,m.y+en::eye,m.z,pos.x,pos.y+pos.eye_height,pos.z);
    return store && ray.clear(128,[&](int x,int y,int z) {
        return mc_store_chunk_is_loaded(store,x>>4,z>>4) && ray.clip(mc_store_get(store,x,y,z),x,y,z)>=1.;
    });
}

bool approach(int wire,int dim,Point& target) {
    if (const auto p=play_slot_by_entity(wire)) {
        if (p->closed || p->dimension!=dim || !p->player_ready || p->respawning ||
            p->portal_travel_pending || combat_has_pending_teleport(wire)) return false;
        const auto pos=play_slot_position(p);
        target={pos.x,pos.y+pos.eye_height,pos.z};
        return true;
    }
    mc_mob_view m{};
    int world=-1;
    if (!mc::mobs::lookup(static_cast<std::uint32_t>(wire),world,m) || world!=dim || m.health<=0.) return false;
    const auto* type=mc_mobs_type_by_id(m.net_type);
    if (!type) return false;
    target={m.x,m.y+mc::combat::mob_eye_height(*type)*mc::mobs::size_scale(m),m.z};
    return true;
}

bool teleport(int dim,const mc_mob_view& m,Reason reason,int toward=0) {
    Point wanted{},to{};
    if (toward && (toward==static_cast<int>(m.wire_id) || !approach(toward,dim,wanted))) return false;
    if (!en::choose(m,reason,toward ? &wanted : nullptr,to)) return false;
    HostActionCall call;
    if (call.env && call.jni.enderman_teleport) {
        auto* env=call.env;
        auto proposal=static_cast<jdoubleArray>(env->CallStaticObjectMethod(call.jni.bootstrap_cls,
            call.jni.enderman_teleport,dim,static_cast<int>(m.wire_id),static_cast<int>(reason),to.x,to.y,to.z));
        if (call.failed("networkEndermanTeleport") || !proposal) return false;
        jdouble xyz[3]{};
        const bool valid=env->GetArrayLength(proposal)==3;
        if (valid) env->GetDoubleArrayRegion(proposal,0,3,xyz);
        env->DeleteLocalRef(proposal);
        if (call.failed("networkEndermanTeleport(result)") || !valid) return false;
        to={xyz[0],xyz[1],xyz[2]};
    }
    if (reason==Reason::daylight && !en::in_daylight(m)) return false;
    if (reason==Reason::water && !en::wet(m)) return false;
    if ((toward && !approach(toward,dim,wanted)) || !en::move(m,to)) return false;
    for (const auto p:{Point{m.x,m.y,m.z},to}) {
        (void)broadcast_play_sound_effect_at(568,p.x,p.y,p.z,1.f,1.f,kPlaySoundSourceHostile,dim);
        end_world::particles(dim,p.x,p.y+1.35,p.z,58,16,.65f);
    }
    return true;
}

void settle(int dim) {
    // Only one action is produced per enderman per tick. A callback may
    // remove or replace entities, so always acquire a fresh live snapshot.
    static thread_local std::array<en::Request,mc::mobs::kCapacity> requests;
    const int count=en::take_requests(dim,requests.data(),static_cast<int>(requests.size()));
    for (int i=0;i<count;++i) {
        const auto [id,player,reason]=requests[i];
        const auto wire=static_cast<int>(id);
        int dimension=-1;
        mc_mob_view m{};
        if (!actor(wire,dimension,m) || dimension!=dim) continue;
        if (reason==Reason::daylight) {
            if (en::in_daylight(m)) (void)teleport(dim,m,reason);
            continue;
        }
        if (reason==Reason::water) {
            if (!en::wet(m)) continue;
            if (fireball_tick::damage_mob({dim,0,8,0,false},m,6,1.,0.,{})==1 &&
                actor(wire,dimension,m) && dimension==dim && en::wet(m))
                (void)teleport(dim,m,reason);
            continue;
        }
        const auto viewer=play_slot_by_entity(player);
        if (!eligible(viewer,dim)) continue;
        if (reason==Reason::toward) {
            (void)teleport(dim,m,reason,player);
            continue;
        }
        if (!gaze(viewer,m,dim)) continue;
        if (reason==Reason::stare) {
            (void)teleport(dim,m,reason);
            continue;
        }
        int target=player;
        HostActionCall call;
        if (call.env && call.jni.enderman_stare) {
            target=call.env->CallStaticIntMethod(call.jni.bootstrap_cls,call.jni.enderman_stare,dim,wire,player);
            if (call.failed("networkEndermanStare") || target<=0 || !gaze(viewer,m,dim)) continue;
        }
        const auto next=target==player ? viewer : play_slot_by_entity(target);
        if (!eligible(next,dim)) continue;
        const auto position=play_slot_position(next);
        const auto dx=position.x-m.x,dy=position.y-m.y,dz=position.z-m.z;
        if (dx*dx+dy*dy+dz*dz>en::follow_sq || !en::accept(m,player,target,next->uuid)) continue;
        (void)broadcast_play_sound_effect_at(567,m.x,m.y,m.z,1.f,1.f,kPlaySoundSourceHostile,dim);
    }
}
} // namespace enderman_tick
