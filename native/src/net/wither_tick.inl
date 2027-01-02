// Publish only after every dimension has released its viewer locks. Bukkit
// reads the same tracking sets used by Add Entity and Remove Entities.
void publish_wither_bars() {
    HostActionCall call;
    wither_bars_dirty=!wither_bars.empty();
    if (call.env && call.jni.wither_bars) {
        auto n=static_cast<jsize>(wither_bars.size());
        auto rows=call.env->NewIntArray(n);
        if (rows) {
            if (n) call.env->SetIntArrayRegion(rows,0,n,wither_bars.data());
            if (!call.env->ExceptionCheck())
                call.env->CallStaticVoidMethod(call.jni.bootstrap_cls,call.jni.wither_bars,rows);
            call.env->DeleteLocalRef(rows);
        }
        if (call.failed("networkWitherBars")) wither_bars_dirty=true;
    }
    wither_bars.clear();
}

void wither_regain(int dim,int wire,int reason,double amount) {
    int actual=-1;
    mc_mob_view actor{};
    if (!mc::mobs::lookup(wire,actual,actor) || actual!=dim ||
        actor.net_type!=mc::mobs::wither::type || actor.health>=mc::mobs::wither::max_health) return;
    HostActionCall call;
    if (call.jni.wither_heal) {
        if (!call.env) return;
        amount=call.env->CallStaticDoubleMethod(call.jni.bootstrap_cls,call.jni.wither_heal,dim,wire,reason,amount);
        if (call.failed("networkWitherHeal")) return;
    }
    mc::mobs::wither::heal(dim,wire,actor.health,amount);
}

namespace wither_tick {
using mc::mobs::wither::Event;
using mc::fireballs::Vec;

bool target(int dimension,int wire,Vec& aim) {
    if (wire<=0) return false;
    int actual=-1;
    mc_mob_view actor{};
    if (mc::mobs::lookup(wire,actual,actor)) {
        const auto* def=mc_mobs_type_by_id(actor.net_type);
        if (actual!=dimension || !def || actor.health<=0 || mc::mobs::wither::allied(actor.net_type))
            return false;
        aim={actor.x,actor.y+def->height*.45*mc::mobs::size_scale(actor),actor.z};
        return true;
    }
    const auto player=play_slot_by_entity(wire);
    if (!available_for_combat(player) || !player->player_ready || player->gamemode==1 ||
        player->dimension!=dimension || combat_has_pending_teleport(wire)) return false;
    const auto pos=play_slot_position(player);
    aim={pos.x,pos.y+.5*pos.eye_height,pos.z};
    return true;
}

void acquire(int dimension,const Event& e) {
    HostActionCall call;
    int resolved=e.target;
    if (call.jni.wither_target) {
        if (!call.env) return;
        resolved=call.env->CallStaticIntMethod(call.jni.bootstrap_cls,call.jni.wither_target,
                                               dimension,e.wire,e.target,static_cast<jboolean>(e.retaliation));
        if (call.failed("networkWitherTarget") || resolved<=0) return;
    }
    Vec aim{};
    if (target(dimension,resolved,aim)) (void)mc::mobs::wither::commit_target(dimension,e,resolved);
}

void shoot(int dimension,const Event& e,const mc_mob_view& actor) {
    auto& balls=fireball_tick::balls;
    if (balls.size()>=mc::fireballs::kLimit || e.head<0 || e.head>2) return;
    auto ready=[&] {
        mc::mobs::wither::Meta meta{};
        return mc::mobs::wither::read(dimension,e.wire,meta) && meta.ticks==0 &&
               meta.targets[e.head]==e.target;
    };
    if (!ready()) return;
    Vec at={actor.x,actor.y+3.,actor.z}, aim={e.x,e.y,e.z};
    if (e.head) {
        const auto angle=(actor.yaw+(e.head==2 ? 180. : 0.))*std::numbers::pi/180.;
        at={actor.x+1.3*std::cos(angle),actor.y+2.2,actor.z+1.3*std::sin(angle)};
    }
    if (e.target && (!target(dimension,e.target,aim) || (aim-at).length2()>32.*32.)) return;
    const auto wire=static_cast<int>(mc_entity_alloc_id());
    const auto row=mc::fireballs::launch_skull(wire,dimension,e.wire,at,aim,e.charged);
    if (!row.valid() || row.velocity.length2()==0) return;
    if (!balls.capacity()) balls.reserve(mc::fireballs::kLimit);
    auto& b=balls.emplace_back(row);
    HostActionCall call;
    if (call.jni.fireball_launch) {
        const bool accepted=call.env && call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,
            call.jni.fireball_launch,dimension,wire)!=JNI_FALSE;
        if (!call.env || call.failed("networkFireballLaunch") || !accepted || !b.valid() || !ready()) {
            b.removed=true;
            return;
        }
    }
    end_world::effect({static_cast<int>(std::floor(actor.x)),static_cast<int>(std::floor(actor.y)),
                       static_cast<int>(std::floor(actor.z))},1024,0,dimension);
}

void displace(int dimension,const Event& e,const mc_mob_view& actor) {
    const blast_blocks::Source src{dimension,e.wire,13,{actor.x,actor.y,actor.z}};
    auto* store=mc_store_dimension_store(dimension);
    if (!store || !src.current()) return;
    const int cx=static_cast<int>(std::floor(actor.x)),cy=static_cast<int>(std::floor(actor.y));
    const int cz=static_cast<int>(std::floor(actor.z));
    blast_blocks::Cells candidates;
    for (int x=cx-1;x<=cx+1;++x) for (int z=cz-1;z<=cz+1;++z) {
        if (!mc_store_chunk_is_loaded(store,x>>4,z>>4)) continue;
        for (int y=cy;y<=cy+3;++y) {
            if (y<(dimension ? 0 : -64) || y>=(dimension ? 256 : 320)) continue;
            const auto state=mc_store_get(store,x,y,z);
            if (state && blast_blocks::allowed(state,false) && blast_blocks::vulnerable_to_wither(state) &&
                !blast_blocks::trophy(dimension,{x,y,z,state})) candidates.push_back({x,y,z,state});
        }
    }
    if (candidates.empty()) return;
    // This is block displacement, not an explosion. Offer each block to the
    // plugin before taking the store lock, then compare and exchange at commit.
    HostActionCall call;
    if (call.jni.wither_break) {
        if (!call.env) return;
        std::size_t count=0;
        for (const auto cell : candidates) {
            const bool ok=call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.wither_break,
                dimension,e.wire,cell.x,cell.y,cell.z)!=JNI_FALSE;
            if (call.failed("networkWitherBreak") || !src.current() ||
                mc::mobs::wither::invulnerable(dimension,e.wire)) return;
            if (ok) candidates[count++]=cell;
        }
        candidates.resize(count);
    }
    if (!candidates.empty() && blast_blocks::commit(src,store,candidates,1.f)>0)
        end_world::effect({cx,cy,cz},1022,0,dimension);
}
} // namespace wither_tick

void settle_withers(int dimension) {
    using mc::mobs::wither::Phase;
    static std::vector<mc::mobs::wither::Event> pending;
    mc::mobs::wither::consume(dimension,pending);
    for (const auto& e:pending) {
        if (e.phase==Phase::starting || e.phase==Phase::regenerate) {
            const bool start=e.phase==Phase::starting;
            wither_regain(dimension,e.wire,start ? 0 : 1,start ? 10. : 1.);
            continue;
        }
        int actual=-1;
        mc_mob_view actor{};
        if (!mc::mobs::lookup(e.wire,actual,actor) || actual!=dimension ||
            !mc::mobs::wither::active(dimension,e.wire)) continue;
        if (mc::mobs::wither::invulnerable(dimension,e.wire)) continue;
        if (e.phase==Phase::acquire) { wither_tick::acquire(dimension,e); continue; }
        if (e.phase==Phase::fire) { wither_tick::shoot(dimension,e,actor); continue; }
        if (e.phase==Phase::break_blocks) { wither_tick::displace(dimension,e,actor); continue; }
        if (e.phase!=Phase::detonate) continue;
        float radius=7.f;
        bool fire=false;
        HostActionCall call;
        if (call.jni.wither_prime) {
            if (!call.env) continue;
            const auto result=call.env->CallStaticLongMethod(call.jni.bootstrap_cls,call.jni.wither_prime,
                                                              dimension,e.wire);
            if (call.failed("networkWitherPrime") || result<0) continue;
            radius=std::bit_cast<float>(static_cast<std::uint32_t>(result));
            fire=((result>>32)&1)!=0;
        }
        if (!mc::mobs::wither::active(dimension,e.wire) ||
            mc::mobs::wither::invulnerable(dimension,e.wire)) continue;
        fireball_tick::explode(dimension,e.wire,11,e.wire,false,{actor.x,actor.y+2.975,actor.z},radius,fire);
        end_world::effect({static_cast<int>(std::floor(actor.x)),static_cast<int>(std::floor(actor.y)),
                           static_cast<int>(std::floor(actor.z))},1023,0,dimension);
    }
}
