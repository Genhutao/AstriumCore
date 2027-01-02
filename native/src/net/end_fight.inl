// Simulation and the host-thread bridge for the three End fight lifetimes:
// active actor, visual death, and the four-crystal respawn ceremony.
namespace end_world {

void before_mobs() {
    auto& a = arena();
    if (!a.persistent() && !a.legacy) return;
    if (!a.ready && (a.seeded || a.legacy || a.death.remaining || a.phase != None)) {
        bool needed = false;
        for (const auto& p : play_slots_snapshot_all()) {
            if (p && p->player_ready && !p->closed && p->dimension == 2) { needed = true; break; }
        }
        if (!needed || !prepare(mc_store_dimension_store(2))) return;
    }
    const auto b = state();
    if (!b.wire) return;
    if (!a.seeded && !b.defeated) {
        if (!seed_towers(mc_store_dimension_store(2)) || !podium(false)) return;
        ++revisions[2];
    }
    const auto next = path((b.age % cycle)+1).phase;
    if (next == b.phase || next == b.override_until) return;
    HostActionCall call;
    if (call.env && call.jni.dragon_phase) {
        const auto phase = call.env->CallStaticIntMethod(call.jni.bootstrap_cls,call.jni.dragon_phase,
                                                        b.wire,b.phase,next);
        if (!call.failed("networkDragonPhase") && phase != next)
            (void)change_phase(b.wire,phase < 0 ? b.phase : phase);
    }
}

int nearest_crystal(const mc_mob_view& dragon) {
    double best = 32.*32.;
    int found = 0;
    auto* store = mc_store_dimension_store(2);
    for (const auto& c : arena().crystals) {
        const double dx = c.x+.5-dragon.x, dy = c.y+1.-dragon.y, dz = c.z+.5-dragon.z;
        const double d = dx*dx + dy*dy + dz*dz;
        if (d <= best && mc_store_has_chunk(store,c.x>>4,c.z>>4)) {
            found = c.wire;
            best = d;
        }
    }
    return found;
}

void heal(const Battle& b) {
    if (b.age % 10 || !b.wire || arena().crystals.empty()) return;
    mc_mob_view dragon{};
    int dim = -1;
    if (!mc::mobs::lookup(b.wire,dim,dragon) || dim != 2 || dragon.health >= 200) return;
    const int id = nearest_crystal(dragon);
    if (!id) return;
    double amount = 1.;
    HostActionCall call;
    if (call.env && call.jni.dragon_heal) {
        amount = call.env->CallStaticDoubleMethod(call.jni.bootstrap_cls,call.jni.dragon_heal,b.wire,id,amount);
        if (call.failed("networkDragonHeal") || !arena().find(id)) return;
    }
    (void)mend(b.wire,dragon.health,amount);
}

bool hurt(const PlaySlotPtr& victim, int type, int source, double amount, const char* reason,
          const CombatMotion* blast = nullptr) {
    if (!(amount > 0.) || !available_for_combat(victim) || !victim->player_ready || victim->gamemode == 1 ||
        combat_has_pending_teleport(victim->entity_id)) return false;
    const int slot = host_player_slot(victim->entity_id);
    if (slot < 0 || mc_entity_health(slot) <= 0) return false;
    const auto now = mcchajian::bridge::hot::host_tick(mc_bridge_current());
    const auto effects = survival_collect_effects(mcchajian::bridge::hot::ext_state(),now,victim->entity_id);
    return survival_apply_damage(victim,slot,amount,type,reason,1.-.2*(effects.resistance+1),nullptr,source,blast);
}

void write_number(WriteBuffer& payload, double value) {
    payload.append_i64(std::bit_cast<std::int64_t>(value));
}
void write_float(WriteBuffer& payload, float value) {
    payload.append_i32(std::bit_cast<std::int32_t>(value));
}

void particles(int dim,double x,double y,double z,int id,int count,float spread) {
    WriteBuffer payload,frame;
    payload.append_u8(0); payload.append_u8(0);
    write_number(payload,x); write_number(payload,y); write_number(payload,z);
    write_float(payload,spread); write_float(payload,spread); write_float(payload,spread);
    write_float(payload,.12f); payload.append_i32(count);
    payload.append_varint(id);
    packet_append(frame,0x2e,payload.data(),payload.size());
    send_near(frame,dim,static_cast<int>(std::floor(x)),static_cast<int>(std::floor(z)));
}

void egg_uses() {
    static thread_local std::vector<EggUse> uses;
    {
        std::lock_guard lock(egg_input_mutex);
        if (egg_input.empty()) return;
        uses.clear();
        uses.swap(egg_input);
    }
    static thread_local std::mt19937_64 random(static_cast<std::uint64_t>(
        std::chrono::steady_clock::now().time_since_epoch().count()));
    for (const auto& e : uses) {
        const auto p = play_slot_by_entity(e.actor);
        auto* store = mc_store_dimension_store(e.dim);
        const auto from = e.from;
        const auto valid = [&] {
            if (!store || !available_for_combat(p) || p->dimension!=e.dim || p->dimension_epoch!=e.epoch ||
                (e.attack && p->gamemode!=0) || combat_has_pending_teleport(e.actor) ||
                !mc::dragon_egg::is_egg(mc_store_get(store,from.x,from.y,from.z))) return false;
            const auto at=play_slot_position(p);
            const double dx=from.x+.5-at.x,dy=from.y+.5-at.y-at.eye_height,dz=from.z+.5-at.z;
            return dx*dx+dy*dy+dz*dz<=36.;
        };
        if (!valid()) continue;
        const auto to = mc::dragon_egg::destination(e.dim,from,random());
        if (!to) continue;
        HostActionCall call;
        if (call.env && call.jni.dragon_egg) {
            const bool allow = call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.dragon_egg,
                e.actor,e.dim,from.x,from.y,from.z,to->x,to->y,to->z,e.hand,e.face,e.attack?JNI_TRUE:JNI_FALSE);
            if (call.failed("networkDragonEgg") || !allow || !valid()) continue;
        }
        if (mc::dragon_egg::move(e.dim,from,*to)) {
            // 128 portal particles distributed along the jump, with no
            // implicit fanout to players in other dimensions.
            for (int i=0; i<8; ++i) {
                const double t=i/7.;
                particles(e.dim,from.x+.5+(to->x-from.x)*t,from.y+.5+(to->y-from.y)*t,
                              from.z+.5+(to->z-from.z)*t,58,16,.35f);
            }
        }
    }
}

#include "end_breath.inl"

void explosion_frame(WriteBuffer& frame,double x,double y,double z,double radius,int blocks,
                     double dx=0.,double dy=0.,double dz=0.) {
    // 1.21.11 uses a fixed-width center and optional impulse, then
    // ParticleOptions, a registry sound holder and a weighted particle list.
    WriteBuffer payload;
    write_number(payload,x); write_number(payload,y); write_number(payload,z);
    write_float(payload,static_cast<float>(radius));
    payload.append_i32(blocks);
    const bool push = dx!=0. || dy!=0. || dz!=0.;
    payload.append_u8(push ? 1 : 0);
    if (push) {
        write_number(payload,dx); write_number(payload,dy); write_number(payload,dz);
    }
    payload.append_varint(radius>=2. ? 22 : 23);
    payload.append_varint(669);
    payload.append_varint(0);
    packet_append(frame,0x24,payload.data(),payload.size());
}

void blast(int dim, const Crystal& c, double radius, bool fire, int actor) {
    fireball_tick::explode(dim,c.wire,0,actor,actor>0,{c.x+.5,c.y+1.,c.z+.5},radius,fire);
}

#include "ship_frame.inl"

int projectile_contact(const projectiles::Arrow& arrow, const PlaySlotPtr& shooter, double& nearest) {
    int hit = 0;
    if (arrow.dimension < 0 || arrow.dimension > 2) return hit;
    if (arrow.dimension==2 && !arrow.throwable()) {
        const int wire=arena().ship_frame.wire;
        if (wire && !arrow.struck(wire)) {
            const auto t=ship_contact(arrow);
            if (t<nearest && known(shooter,2,wire)) {
                nearest=t;
                hit=wire;
            }
        }
    }
    for (const auto& c : arena(arrow.dimension).crystals) {
        const auto t = projectiles::contact(arrow,c.x+.5,c.y+1.,c.z+.5,2.,2.);
        if (t < nearest && !arrow.struck(c.wire) && known(shooter,arrow.dimension,c.wire)) {
            nearest = t;
            hit = c.wire;
        }
    }
    return hit;
}

bool attack_crystal(const PlaySlotPtr& attacker,int target,const projectiles::Arrow* projectile) {
    const int dim = attacker->dimension;
    if (dim < 0 || dim > 2) return false;
    auto& a = arena(dim);
    if (dim==2 && target>0 && a.ship_frame.wire==target) {
        const auto action=a.ship_frame.stage==ShipFrame::Mounted ? ShipFrame::Pop : ShipFrame::Break;
        (void)change_ship_frame(target,action,attacker,-1,projectile);
        return true;
    }
    const auto* found = a.find(target);
    if (!found) return false;
    const auto c = *found;
    auto* store = mc_store_dimension_store(dim);
    const auto allowed = [&] {
        if (!store || !available_for_combat(attacker) || attacker->dimension != dim ||
            !known(attacker,dim,target) || combat_has_pending_teleport(attacker->entity_id)) return false;
        const auto* live = a.find(target);
        if (!live || (live->flags & Invulnerable)) return false;
        const auto p = play_slot_position(attacker);
        return projectile ? arrow_hits(*projectile,store,c.x+.5,c.y+1.,c.z+.5,2.,2.) :
            mc::combat::player_melee_in_reach(store,p.x,p.y,p.z,p.eye_height,c.x+.5,c.y+1.,c.z+.5,
                                              2.,2.,kPlayerAttackMaxDistanceSq);
    };
    if (!allowed()) return true;
    HostActionCall call;
    float radius = 6.f;
    bool fire = false;
    const auto actor = attacker->entity_id;
    if (call.env && call.jni.crystal_hit) {
        const auto data = call.env->CallStaticLongMethod(call.jni.bootstrap_cls,call.jni.crystal_hit,
            dim,target,actor,projectile ? projectile->id : 0,
            projectile ? 1. : static_cast<double>(player_attack_damage_for(actor)));
        if (call.failed("networkCrystalHit") || data < 0 || !allowed()) return true;
        radius = std::bit_cast<float>(static_cast<std::uint32_t>(data));
        if (!std::isfinite(radius) || radius < 0) return true;
        radius = std::min(radius,32.f);
        fire = (data >> 32) & 1;
    }
    if (dim == 2 && state().wire) {
        mc_mob_view dragon{};
        int dimension = -1;
        const int wire = state().wire;
        if (mc::mobs::lookup(wire,dimension,dragon) && nearest_crystal(dragon)==target) {
            double damage = 10.;
            if (call.env && call.jni.dragon_crystal) {
                damage = call.env->CallStaticDoubleMethod(call.jni.bootstrap_cls,call.jni.dragon_crystal,
                                                          wire,target,actor,damage);
                if (call.failed("networkDragonCrystalDamage")) damage = 0;
            }
            if (a.find(target)) (void)backlash(wire,dragon.health,damage);
        }
    }
    if (a.find(target)) {
        blast(dim,c,radius,fire,actor);
        (void)erase(dim,target);
    }
    return true;
}

void finish_death() {
    auto& a = arena();
    auto& d = a.death;
    if (d.remaining == kDeathTime) {
        WriteBuffer payload,frame;
        payload.append_i32(1028);
        payload.append_i64(packed(static_cast<int>(std::floor(d.x)),static_cast<int>(d.y),
                                  static_cast<int>(std::floor(d.z))));
        payload.append_i32(0); payload.append_u8(1);
        packet_append(frame,0x2D,payload.data(),payload.size());
        (void)broadcast_play_world_frame(frame,2);
    }
    if (d.remaining<=20 && d.remaining>1) particles(2,d.x,d.visual_y(),d.z,22,1,2.f);
    if (d.remaining > 1) { --d.remaining; return; }
    // Do not duplicate the egg or consume another gateway slot while an orb
    // reservation or a required chunk is unavailable.
    if (!a.open && !podium(true,!a.previous)) return;
    if (d.xp > 0) {
        mc::experience::RewardTicket ticket;
        // The original hit position may now be *inside* the rebuilt fountain.
        // Follow the rising visual entity, including after a saved death resumes.
        if (!ticket.reserve(2,d.attacker.data(),d.x,d.visual_y()+.3,d.z) ||
            !ticket.commit_dragon(d.xp,d.source.data())) return;
        d.xp = 0;
    }
    if (a.gateways < kMaxGateways && !next_gateway()) return;
    a.previous = true;
    d = {};
}

void ritual_tick() {
    auto& a = arena();
    auto* store = mc_store_dimension_store(2);
    const auto t = a.elapsed;
    const auto aim = [&](int x, int y, int z) {
        for (auto& c : a.crystals) if (c.flags & Ritual) c.aim(x,y,z);
        ++revisions[2];
    };
    switch (a.phase) {
        case Start: aim(0,128,0); break;
        case Preparing:
            if (!t || (t >= 50 && t <= 52) || t>=95) effect({0,128,0},3001);
            break;
        case Pillars: {
            const auto spike = map::spikes(mc_store_worldgen_seed(store))[t/40];
            if (!(t%40)) aim(spike.x,spike.height+1,spike.z);
            if (t%40 == 39) {
                if (!tower(store,spike,true)) return;
                ++revisions[2];
                blast(2,{spike.x,spike.height-1,spike.z},5.,false,0);
            }
            break;
        }
        case Summoning:
            if (!t) aim(0,128,0);
            if ((t>0 && t<5) || t>=80) effect({0,128,0},3001);
            break;
        case Finished: {
            // Spawn vetoes leave the four player-owned crystals in place,
            // with no retry loop calling a denying plugin every tick.
            in_transition = true;
            const bool ok = enter(approve_creature_spawn,true);
            if (ok) {
                a.reset_towers();
                // Explosion listeners can remove other crystals synchronously.
                const auto current = a.crystals;
                for (const auto& c : current) if ((c.flags & Ritual) && a.find(c.wire))
                    blast(2,c,6.,false,0);
                std::erase_if(a.crystals,[](const Crystal& c){ return (c.flags & Ritual) != 0; });
                a.phase = None; a.elapsed = 0;
            } else {
                a.abort();
                (void)podium(true);
            }
            in_transition = false;
            ++revisions[2];
            return;
        }
        default: return;
    }
    if (++a.elapsed >= duration(a.phase)) {
        a.phase = static_cast<Phase>(a.phase+1);
        a.elapsed = 0;
    }
}

void tick() {
    tick_ship_frame();
    const auto& end = arena();
    if (!end.ship_frame.wire && !state().wire && !breath_sent && end.crystals.empty() && !end.death.remaining && !end.check_ritual && end.phase == None &&
        !sent[2] && arena(0).crystals.empty() && !sent[0] &&
        arena(1).crystals.empty() && !sent[1]) return;
    const auto slots = play_slots_snapshot_all();
    const auto online = [](const auto& p) {
        return p && !p->closed && p->dimension==2 && p->player_ready &&
               !p->respawning && !p->portal_travel_pending;
    };
    const bool running = end.ready && std::any_of(slots.begin(),slots.end(),online);
    tick_breath(state(),slots,running);
    if (running) {
        auto& a = arena();
        if (a.death.remaining) finish_death();
        else if (state().wire) {
            blast_blocks::dragon(state().wire);
            heal(state());
        }
        else {
            if (a.check_ritual) {
                a.check_ritual = false;
                (void)begin_ritual(nullptr,-1);
            }
            if (a.phase != None) ritual_tick();
        }
    }
    for (int dim=0;dim<3;++dim) {
        const bool active = !arena(dim).crystals.empty() || (dim==2 && end.ship_frame.wire);
        if (!active && !sent[dim]) continue;
        for (const auto& p : slots) if (p && p->dimension == dim && !p->closed) publish(p,dim);
        sent[dim] = active;
    }
}

} // namespace end_world
