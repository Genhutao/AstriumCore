// Included inside fireball_tick. Keep target lookup in the current dimension
// and reject stale player ids during teleports, disconnects or mode changes.
bool move_shulker(int dimension,int wire,mc::mobs::shulker::Site& target) {
    HostActionCall call;
    if (!call.env || !call.jni.shulker_move) return true;
    auto* env=call.env;
    const auto row=static_cast<jintArray>(env->CallStaticObjectMethod(
            call.jni.bootstrap_cls,call.jni.shulker_move,dimension,wire,target.x,target.y,target.z));
    if (call.failed("networkShulkerTeleport") || !row) return false;
    jint xyz[3]{};
    const bool valid=env->GetArrayLength(row)==3;
    if (valid) env->GetIntArrayRegion(row,0,3,xyz);
    env->DeleteLocalRef(row);
    if (call.failed("networkShulkerTeleport") || !valid) return false;
    target={xyz[0],xyz[1],xyz[2]};
    return true;
}

bool track_target(int id, int dim, Vec* aim) {
    if (id<=0) return false;
    int level=-1;
    mc_mob_view m{};
    if (mc::mobs::lookup(static_cast<std::uint32_t>(id),level,m)) {
        if (m.health<=0 || level!=dim) return false;
        if (aim) {
            mc::mobs::HitBox box;
            if (!mc::mobs::hit_box(m,0,box)) return false;
            *aim={m.x,m.y+box.height*.5,m.z};
        }
        return true;
    }
    const auto player=play_slot_by_entity(id);
    if (!available_for_combat(player) || !player->player_ready || player->dimension!=dim ||
        player->gamemode==1 || combat_has_pending_teleport(id)) return false;
    if (aim) {
        const auto p=play_slot_position(player);
        *aim={p.x,p.y+p.eye_height*(.9/1.62),p.z};
    }
    return true;
}

void guide_bullet(Ball& b,mc_chunk_store* store) {
    Vec aim{};
    if (b.homing.target && !track_target(b.homing.target,b.dimension,&aim)) b.homing.target=0;
    b.homing.guide(b.position,b.velocity,aim,[store](Vec p) {
        const auto x=static_cast<int>(std::floor(p.x)), y=static_cast<int>(std::floor(p.y)),
                   z=static_cast<int>(std::floor(p.z));
        return store && y>=-64 && y<320 && mc_store_chunk_is_loaded(store,x>>4,z>>4) &&
            mc::collision::bounds(mc_store_get(store,x,y,z),x,y,z).empty();
    },[] { return static_cast<std::uint32_t>(blast_blocks::random_unit()*4294967295.); });
}

void bullet_sound(const Ball& b,int sound) {
    WriteBuffer frame;
    append_play_sound_effect(frame,sound,b.position.x,b.position.y,b.position.z,1.f,1.f,kPlaySoundSourceHostile);
    for (const auto& viewer : play_slots_snapshot_all())
        if (known(viewer,b.dimension,b.wire)) (void)play_slot_send_frame(viewer,frame);
}
