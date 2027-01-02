// Included inside end_world. All transitions happen on the host tick. Never
// materialize a frame in an unverified structure or force-load a ship chunk.
bool ship_loaded(mc_chunk_store* store) {
    return store && mc_store_chunk_is_loaded(store,ShipFrame::x>>4,ShipFrame::z>>4);
}

bool ship_supported(const mc_chunk_store* store) {
    using F=ShipFrame;
    if (mc_store_get(store,F::x,F::y,F::z)) return false;
    const auto state_id=mc_store_get(store,F::x,F::y,F::z+1);
    return mc::collision::bounds(state_id,F::x,F::y,F::z+1).each([](const auto& b) {
        return b.z0==F::z+1 && b.x0<=F::cx-F::width/2 && b.x1>=F::cx+F::width/2 &&
               b.y0<=F::cy-F::width/2 && b.y1>=F::cy+F::width/2;
    });
}

double ship_contact(const projectiles::Arrow& arrow) {
    using F=ShipFrame;
    return projectiles::contact(arrow,F::cx,F::cy-F::width/2,F::cz,F::width,F::width,F::depth);
}

bool ship_reachable(const PlaySlotPtr& player,const mc_chunk_store* store,
                    const projectiles::Arrow* projectile,int mode) {
    if (projectile) {
        if (projectile->removed || projectile->grounded() || projectile->dimension!=2) return false;
        const double t=ship_contact(*projectile);
        projectiles::Impact wall;
        return t<1 && projectiles::sweep(*projectile,store,wall) && t<wall.t;
    }
    const auto p=play_slot_position(player);
    using F=ShipFrame;
    const auto eye=p.y+p.eye_height;
    return mc::combat::melee_in_reach(store,p.x,eye,p.z,
        std::clamp(p.x,F::cx-F::width/2,F::cx+F::width/2),
        std::clamp(eye,F::cy-F::width/2,F::cy+F::width/2),
        std::clamp(p.z,F::cz-F::depth/2,F::cz+F::depth/2),mode==1 ? 25. : 9.,0.,0.);
}

bool change_ship_frame(int target,ShipFrame::Action action,const PlaySlotPtr& actor,
                       int hand,const projectiles::Arrow* projectile) {
    using F=ShipFrame;
    auto* store=mc_store_dimension_store(2);
    const auto before=arena().ship_frame;
    const int mode=actor ? actor->gamemode.load() : -1;
    const int id=actor ? actor->entity_id : 0;
    const int slot=actor ? host_player_slot(id) : -1;
    const auto allowed=[&] {
        const auto& live=arena().ship_frame;
        if (target<=0 || target!=live.wire || live.pack()!=before.pack() || !live.visible() ||
            !writable(2) || !ship_loaded(store)) return false;
        if (action==F::Physics) return !actor && !ship_supported(store);
        return available_for_combat(actor) && actor->dimension==2 && actor->gamemode==mode &&
               !combat_has_pending_teleport(id) && known(actor,2,target) && slot>=0 &&
               host_player_slot(id)==slot && mc_entity_health(slot)>0 && ship_supported(store) &&
               ship_reachable(actor,store,projectile,mode);
    };
    if (!allowed()) return false;
    HostActionCall call;
    if (call.env && call.jni.ship_frame) {
        const auto ok=call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.ship_frame,
                    target,id,projectile ? projectile->id : 0,static_cast<int>(action),hand);
        if (call.failed("networkShipFrame") || !ok || !allowed()) return false;
    }
    // Check the rule after callbacks. Both physics drops are reserved before
    // either one is visible, with the frame still intact on pool exhaustion.
    F::Plan plan;
    if (!before.plan(action,mode!=1 && mc::rules::enabled(mc::rules::Id::EntityDrops),plan)) return false;
    mc_itemdrop_batch drops;
    if (plan.count) {
        mc_itemdrop_batch_entry entries[2]{};
        for (int i=0;i<plan.count;++i) entries[i]={plan.drops[i],1,nullptr,0};
        // Face north into the free part of the cell. If the frame itself
        // was obstructed, prefer the doorway at foot level.
        const bool blocked=mc_store_get(store,F::x,F::y,F::z)!=0;
        const double y=blocked ? F::y-.5 : F::cy;
        const double z=blocked && mc_store_get(store,F::x,F::y-1,F::z) ? F::z-.5 : F::z+.5;
        if (drops.reserve(F::cx,y,z,entries,static_cast<std::uint32_t>(plan.count),nullptr,2)!=MC_ITEMDROP_OK)
            return false;
    }
    arena().ship_frame.commit(plan);
    ++revisions[2];
    if (plan.count) drops.publish(2);
    WriteBuffer sound;
    append_play_sound_effect(sound,action==F::Rotate ? 868 : action==F::Pop ? 867 : 865,
                             F::cx,F::cy,F::cz,1.f,1.f,kPlaySoundSourceBlocks);
    send_near(sound,2,F::x,F::z);
    return true;
}

bool rotate_ship_frame(const PlaySlotPtr& attacker,int target,int hand) {
    if (!attacker || attacker->dimension!=2 || target<=0 || target!=arena().ship_frame.wire) return false;
    if ((hand==0 || hand==1) && arena().ship_frame.stage==ShipFrame::Mounted)
        (void)change_ship_frame(target,ShipFrame::Rotate,attacker,hand,nullptr);
    return true;
}

void tick_ship_frame() {
    auto& item=arena().ship_frame;
    if (!item.visible() || !writable(2)) return;
    auto* store=mc_store_dimension_store(2);
    if (!ship_loaded(store)) {
        if (item.wire) {
            item.wire=0;
            item.support_delay=0;
            ++revisions[2];
        }
        return;
    }
    if (!item.wire) {
        const int wire=static_cast<int>(mc_entity_alloc_id());
        if (wire<=0) return;
        item.wire=wire;
        ++revisions[2];
    }
    if (item.support_delay) { --item.support_delay; return; }
    item.support_delay=19;
    if (!ship_supported(store))
        (void)change_ship_frame(item.wire,ShipFrame::Physics,{},-1,nullptr);
}
