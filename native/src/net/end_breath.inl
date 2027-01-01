// Included within end_world. A breath effect is owned by the live battle.
// Area clouds have no combat slot, and fireballs use the same swept block
// collision as arrows without ever becoming inventory ammunition.
thread_local bool breath_sent = false;

void append_pool(WriteBuffer& frame,const Breath& b) {
    WriteBuffer fields;
    fields.append_varint(b.wire);
    fields.append_u8(8); fields.append_varint(3); write_float(fields,b.radius);
    fields.append_u8(9); fields.append_varint(8); fields.append_u8(b.age<20 ? 1 : 0);
    fields.append_u8(10); fields.append_varint(16); fields.append_varint(8);
    write_float(fields,1.f);
    fields.append_u8(255);
    packet_append(frame,kPlayClientboundSetEntityData,fields.data(),fields.size());
}

void publish_breath(const PlaySlotPtr& p) {
    std::lock_guard guard(p->mob_publish_mutex);
    if (p->dimension!=2 || p->closed || p->respawning || p->portal_travel_pending ||
        !p->player_ready || p->mob_scope.radius<=0) return;
    auto& prior = p->published_breath;
    static thread_local WriteBuffer frame;
    static thread_local std::vector<std::int32_t> next,removed;
    next.clear(); removed.clear(); frame.clear();
    for (const auto& b : arena().breaths) {
        if (b.removed || !p->mob_scope.contains(static_cast<int>(std::floor(b.x))>>4,
                                               static_cast<int>(std::floor(b.z))>>4)) continue;
        const bool spawn = std::find(prior.begin(),prior.end(),b.wire)==prior.end();
        if (spawn) {
            std::uint8_t uuid[16]{};
            mob_views::mob_entity_uuid(static_cast<std::uint32_t>(b.wire),uuid);
            uuid[2]='B'; uuid[3]='R'; uuid[4]='T'; uuid[5]='H';
            PlayAddEntityTemplate tpl{};
            if (!play_add_entity_template_init(tpl,b.wire,uuid,b.kind==Fireball ? 37 : 3)) continue;
            append_play_add_entity(frame,tpl,b.x,b.y,b.z,0,0);
        }
        if (b.kind==Fireball)
            append_play_sync_entity_position(frame,b.wire,b.x,b.y,b.z,b.vx,b.vy,b.vz,0,0,false);
        else if (spawn || b.dirty) append_pool(frame,b);
        next.push_back(b.wire);
    }
    for (auto wire : prior)
        if (std::find(next.begin(),next.end(),wire)==next.end()) removed.push_back(wire);
    append_play_remove_entities(frame,removed.data(),removed.size());
    if (!frame.size() || play_slot_send_frame(p,frame)) prior.swap(next);
}

int bottle(int actor,int expected) {
    const auto p = play_slot_by_entity(actor);
    if (p && p->dimension!=2) return 0;
    if (!available_for_combat(p) || !p->player_ready ||
        combat_has_pending_teleport(actor) || expected<0) return -1;
    const auto at = play_slot_position(p);
    double best = 1e10;
    Breath* cloud = nullptr;
    for (auto& b : arena().breaths) {
        if (b.removed || b.kind==Fireball || b.radius<.5f) continue;
        const double dx=at.x-b.x, dz=at.z-b.z, dy=at.y-b.y;
        if (std::abs(dx)>b.radius+2.3 || std::abs(dz)>b.radius+2.3 ||
            dy>2.5 || dy<-(2.18+at.eye_height)) continue;
        const double dist=dx*dx+dy*dy+dz*dz;
        if (dist<best) { best=dist; cloud=&b; }
    }
    if (!cloud) return 0;
    if (expected) {
        if (expected!=cloud->wire) return 0;
        cloud->radius-=.5f;
        cloud->dirty=true;
        if (cloud->radius<.5f) cloud->removed=true;
    }
    return cloud->wire;
}

void launch_breath(const Battle& battle,const std::vector<PlaySlotPtr>& slots) {
    auto& clouds = arena().breaths;
    if (clouds.size()>=kMaxBreaths || (battle.phase!=5 && battle.phase!=1)) return;
    int dim=-1;
    mc_mob_view dragon{};
    if (!mc::mobs::lookup(battle.wire,dim,dragon) || dim!=2) return;
    auto* store=mc_store_dimension_store(2);
    const double angle=dragon.yaw*(3.141592653589793/180.);
    const double sn=std::sin(angle), cs=std::cos(angle);
    Breath b{};
    if (battle.phase==5) {
        b.x=dragon.x+sn*10.; b.z=dragon.z-cs*10.;
        const int x=static_cast<int>(std::floor(b.x)),z=static_cast<int>(std::floor(b.z));
        if (!mc_store_chunk_is_loaded(store,x>>4,z>>4)) return;
        int y=static_cast<int>(dragon.y)+3;
        while (y>0 && !mc_store_get(store,x,y,z)) --y;
        if (!y) return;
        b.y=y+1.; b.radius=5.f;
    } else {
        b.kind=Fireball;
        b.x=dragon.x+sn*5.; b.z=dragon.z-cs*5.; b.y=dragon.y+1.;
        double best=128.*128.;
        for (const auto& p : slots) {
            if (!available_for_combat(p) || p->dimension!=2 || p->gamemode==1 || !p->player_ready) continue;
            const auto at=play_slot_position(p);
            const double dx=at.x-b.x, dy=at.y+.5*at.eye_height-b.y, dz=at.z-b.z;
            const double d=dx*dx+dy*dy+dz*dz;
            if (d<=1. || d>=best) continue;
            best=d;
            const double v=.1/std::sqrt(d);
            b.vx=dx*v; b.vy=dy*v; b.vz=dz*v;
        }
        if (!(b.vx || b.vy || b.vz)) return;
        effect({static_cast<int>(std::floor(b.x)),static_cast<int>(b.y),static_cast<int>(std::floor(b.z))},1017);
    }
    b.wire=static_cast<int>(mc_entity_alloc_id());
    clouds.push_back(b);
}

void advance_fireball(Breath& b,const std::vector<PlaySlotPtr>& slots) {
    projectiles::Arrow ray{};
    ray.dimension=2;
    ray.x=b.x; ray.y=b.y; ray.z=b.z;
    const double speed=std::sqrt(b.vx*b.vx+b.vy*b.vy+b.vz*b.vz);
    const double mult=(speed+.1)*.95/speed;
    ray.vx=b.vx*mult; ray.vy=b.vy*mult; ray.vz=b.vz*mult;
    projectiles::Impact hit{};
    if (!projectiles::sweep(ray,mc_store_dimension_store(2),hit)) { b.removed=true; return; }
    double t=hit.t;
    PlaySlotPtr victim;
    for (const auto& p : slots) {
        if (!available_for_combat(p) || p->dimension!=2 || !p->player_ready || p->gamemode==1) continue;
        const double contact=arrow_player_contact(ray,p);
        if (contact<t) { t=contact; victim=p; }
    }
    b.vx=ray.vx; b.vy=ray.vy; b.vz=ray.vz;
    b.x+=t*b.vx; b.y+=t*b.vy; b.z+=t*b.vz;
    if (b.y<0 || b.y>=255) { b.removed=true; return; }
    if (t>=1.) return;
    effect({static_cast<int>(std::floor(b.x)),static_cast<int>(std::floor(b.y)),
            static_cast<int>(std::floor(b.z))},2006,1);
    if (victim) {
        const auto at=play_slot_position(victim);
        b.x=at.x; b.y=at.y; b.z=at.z;
    }
    b.kind=FireballPool;
    b.age=0; b.radius=3.f; b.vx=b.vy=b.vz=0.;
    b.wire=static_cast<int>(mc_entity_alloc_id());
    b.dirty=true;
}

void tick_breath(const Battle& battle,const std::vector<PlaySlotPtr>& slots,bool running) {
    auto& a=arena();
    auto& clouds=a.breaths;
    if (running && battle.wire) {
        for (auto& b : clouds) {
            if (b.removed) continue;
            if (++b.age>=b.lifetime()) { b.removed=true; continue; }
            if (b.kind==Fireball) { advance_fireball(b,slots); continue; }
            if (b.age<20) continue;
            if (b.age==20) b.dirty=true;
            if (b.kind==FireballPool) { b.radius+=4.f/600.f; b.dirty=true; }
            if (b.age%10) continue;
            for (const auto& p : slots) {
                if (!p || p->dimension!=2 || p->closed || p->gamemode==1 || p->gamemode==3) continue;
                const auto pos=play_slot_position(p);
                const double dx=pos.x-b.x, dz=pos.z-b.z;
                if (pos.y>b.y+.5 || pos.y+pos.eye_height+.18<b.y || dx*dx+dz*dz>b.radius*b.radius) continue;
                hurt(p,5,battle.wire,scale_hostile_damage(6.),"dragon_breath");
            }
        }
        if (battle.phase!=a.last_phase) {
            a.last_phase=battle.phase;
            launch_breath(battle,slots);
        }
    }
    std::erase_if(clouds,[](const auto& c){return c.removed;});
    if (clouds.empty() && !breath_sent) return;
    for (const auto& p : slots) if (p && p->dimension==2 && !p->closed) publish_breath(p);
    for (auto& b : clouds) b.dirty=false;
    breath_sent=!clouds.empty();
}
