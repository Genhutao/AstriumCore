// Included inside acceptor.cpp's host-tick namespace. This file owns no
// process-global pointers into PlaySlot, the entity pool or a JVM frame.
namespace projectile_tick {
using projectiles::Arrow;
using Slots = std::vector<PlaySlotPtr>;

using projectiles::PlayerIndex;

void launch(const mc_mob_attack_event& ev,int dim,const PlaySlotPtr& target) {
    using namespace mc::mobs::skeleton;
    const auto difficulty=play_difficulty_state().difficulty;
    if (!difficulty || !available_for_combat(target) || target->gamemode==1 || !target->player_ready ||
        target->dimension!=dim || combat_has_pending_teleport(target->entity_id) ||
        !sees_mob(target,dim,static_cast<int>(ev.wire_id))) return;
    mc_mob_view actor{};
    int world=-1;
    if (!mc::mobs::lookup(ev.wire_id,world,actor) || world!=dim || !archer(actor.net_type) ||
        actor.pool_slot!=ev.pool_slot || actor.pool_slot<0 || actor.health<=0.) return;
    const auto p=play_slot_position(target);
    const auto dx=p.x-actor.x,dy=p.y-actor.y,dz=p.z-actor.z;
    if (dx*dx+dy*dy+dz*dz>range_sq) return;
    auto* store=mc_store_dimension_store(dim);
    const mc::collision::Ray sight(actor.x,actor.y+eye,actor.z,p.x,p.y+p.eye_height,p.z);
    if (!store || !sight.clear(128,[&](int x,int y,int z) {
        return mc_store_chunk_is_loaded(store,x>>4,z>>4) &&
               sight.clip(mc_store_get(store,x,y,z),x,y,z)>=1.;
    })) return;
    const double y=actor.y+eye-.1;
    const auto shot=aim(dx,p.y+p.eye_height*(.6/1.62)-y,dz,difficulty,blast_blocks::random_unit);
    const auto shooter=static_cast<int>(ev.wire_id);
    HostActionCall call;
    if (call.env && call.jni.skeleton_shoot) {
        const auto wire=call.env->CallStaticIntMethod(call.jni.bootstrap_cls,call.jni.skeleton_shoot,
            dim,shooter,actor.x,y,actor.z,shot.vx,shot.vy,shot.vz,shot.damage);
        if (call.failed("networkSkeletonShoot") || wire<=0) return;
        auto* arrow=projectiles::by_id(wire);
        if (!arrow || arrow->mob_owner!=shooter || arrow->dimension!=dim) return;
        if (mc_mobs_pool_slot_of_wire(ev.wire_id)!=ev.pool_slot) { arrow->removed=true; return; }
    } else {
        Arrow a;
        a.id=projectiles::reserve();
        if (a.id<=0) return;
        a.dimension=dim;
        a.x=actor.x; a.y=y; a.z=actor.z;
        a.vx=shot.vx; a.vy=shot.vy; a.vz=shot.vz; a.damage=shot.damage;
        a.flags=projectiles::kMobShot;
        a.mob_effect=tipped(actor.net_type);
        mob_views::mob_entity_uuid(ev.wire_id,a.shooter.data());
        for (auto& byte:a.uuid) byte=static_cast<std::uint8_t>(blast_blocks::random_unit()*256.);
        a.uuid[6]=(a.uuid[6]&15u)|0x40u;
        a.uuid[8]=(a.uuid[8]&63u)|0x80u;
        const auto row=a.encode();
        if (!projectiles::finish(a.id,&row,shooter)) return;
    }
    (void)broadcast_play_sound_effect_at(1430,actor.x,actor.y,actor.z,1.f,
        1.f/(blast_blocks::random_unit()*.4f+.8f),kPlaySoundSourceHostile,dim);
}

std::size_t owner(const Arrow& a, const Slots& slots, const PlayerIndex& players) {
    if (a.mob_shot()) return PlayerIndex::none;
    return players.owner(a.shooter, [&](std::size_t index) {
        const auto& peer = slots[index];
        return peer && peer->dimension == a.dimension && !peer->closed &&
            std::memcmp(peer->uuid, a.shooter.data(), a.shooter.size()) == 0;
    });
}

bool known(const PlaySlot& peer, int id) {
    return std::binary_search(peer.published_arrows.begin(),peer.published_arrows.end(),id);
}

// Keep this JNI call outside the viewer lock. Only geometrically relevant,
// visible players reach it, and legacy runtimes still handle actual contact.
bool allows_arrow_target(int shooter, int target) {
    HostActionCall call;
    if (!call.env || !call.jni.arrow_target) return true;
    const bool allowed = call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls, call.jni.arrow_target,
                                                           shooter, target) == JNI_TRUE;
    return !call.failed("networkArrowTarget") && allowed;
}

bool hit_event(const Arrow& a, int target, const projectiles::Impact& wall) {
    HostActionCall call;
    if (!call.env || !call.jni.arrow_contact) return a.mob_shot();
    const bool accepted = call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.arrow_contact,
        a.id, target, wall.x, wall.y, wall.z, target ? -1 : wall.face) != JNI_FALSE;
    return !call.failed("networkArrowContact") && accepted && !a.removed;
}

void pickup(Arrow& a, const Slots& slots, PlayerIndex& players, std::size_t& collector) {
    if (!(a.flags & (projectiles::kPickup | projectiles::kCreativePickup))) return;
    const int cx = static_cast<int>(std::floor(a.x)) >> 4;
    const int cz = static_cast<int>(std::floor(a.z)) >> 4;
    players.pickup(a.dimension, a.x, a.z, [&](std::size_t index) -> PlayerIndex::Position {
        const auto& peer = slots[index];
        if (!peer || peer->closed) return {0, 0, -1};
        const auto pos = play_slot_position(peer);
        return {pos.x, pos.z, peer->dimension.load(std::memory_order_acquire)};
    }, [&](std::size_t index) {
        const auto& peer = slots[index];
        if (!available_for_combat(peer) || peer->dimension != a.dimension ||
            ((a.flags & projectiles::kCreativePickup) && peer->gamemode != 1)) return false;
        const auto pos = play_slot_position(peer);
        if (std::abs(a.x-pos.x) > 1.45 || std::abs(a.z-pos.z) > 1.45 ||
            a.y < pos.y - .5 || a.y > pos.y + pos.eye_height + .7 ||
            combat_has_pending_teleport(peer->entity_id)) return false;
        {
            std::lock_guard publish(peer->mob_publish_mutex);
            if (!known(*peer,a.id) || !peer->mob_scope.contains(cx,cz)) return false;
        }
        HostActionCall call;
        if (!call.env || !call.jni.arrow_pickup) return true;
        const bool accepted = call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,
            call.jni.arrow_pickup,a.id,peer->entity_id) != JNI_FALSE;
        if (call.failed("networkArrowPickup") || a.removed) return true;
        if (accepted) {
            a.collector = peer->entity_id;
            a.removed = true;
            collector = index;
            return true;
        }
        return false;
    });
}

bool hit_player(const Arrow& a, const PlaySlotPtr& shooter, int source, const PlaySlotPtr& victim,
                const Slots& slots) {
    const int target = victim->entity_id;
    const int slot = host_player_slot(target);
    if (slot < 0 || mc_entity_health(slot) <= 0 || mc_combat_hurt_time(slot) > 0 ||
        !g_pvp_enabled.load(std::memory_order_relaxed) ||
        !arrow_player_reachable(a,shooter,victim)) return false;
    float damage = 0;
    double before = 0;
    unsigned feedback = 0;
    bool synchronous = false;
    std::optional<CombatMotion> push;
    const int result = settle_player_attack(mc_bridge_current(),shooter,source,victim,slot,a.dimension,
        damage,before,synchronous,feedback,push,&a);
    if (result != MC_COMBAT_HIT && result != MC_COMBAT_KILL) return false;
    const auto pos = play_slot_position(victim);
    if (feedback & 1u) (void)inventory_send_container_sync(victim,victim->conn_index,"projectile armor");
    if (feedback & 0x10u) {
        play_shield_feedback(feedback,pos.x,pos.y,pos.z,a.dimension);
        return false;
    }
    const int arrow_damage_type = a.breaks_on_impact() ? 44 : 0; // thrown or arrow
    if (result == MC_COMBAT_KILL) victim->death = {shooter->entity_id,{},arrow_damage_type,damage};
    auto& sync = combat_pending_health_sync()[target];
    sync.settled_health = static_cast<float>(mc_entity_health(slot));
    entity_track_knockback(target,shooter->entity_id,push);
    WriteBuffer frame,anonymous;
    append_play_damage_event(frame,target,arrow_damage_type,shooter->entity_id,a.id);
    for (const auto& peer : slots) {
        if (!peer || peer->closed || peer->dimension != a.dimension) continue;
        std::lock_guard publish(peer->mob_publish_mutex);
        if (peer != victim && !player_pair_locked(*peer,*victim)) continue;
        if (known(*peer,a.id) && (peer == shooter || player_pair_locked(*peer,*shooter))) {
            (void)play_slot_send_frame(peer,frame);
        } else {
            if (anonymous.empty()) append_play_damage_event(anonymous,target,arrow_damage_type,-1,-1);
            (void)play_slot_send_frame(peer,anonymous);
        }
    }
    WriteBuffer hurt;
    append_play_hurt_animation(hurt,target,-pos.yaw);
    (void)play_slot_send_frame(victim,hurt);
    (void)broadcast_play_sound_effect_at(kPlaySoundRegistryPlayerHurt,pos.x,pos.y,pos.z,1.f,1.f,
                                          kPlaySoundSourcePlayers,a.dimension);
    return true;
}

bool hit_mob(const Arrow& a, const PlaySlotPtr& shooter, int source, const mc_mob_view& mob, int part) {
    int killed = 0, slot = -1;
    unsigned feedback = 0;
    MobDeathOutput death;
    float damage = 0;
    double health = 0;
    if (mc_mobs_pool_slot_of_wire(mob.wire_id) != mob.pool_slot ||
        settle_player_hit_mob(mc_bridge_current(),shooter,source,mob,a.dimension,damage,health,
                              killed,slot,feedback,death,&a,part) <= 0) return false;
    WriteBuffer frame;
    append_play_entity_status(frame,static_cast<int>(mob.wire_id),static_cast<std::uint8_t>(killed ? 3 : 2));
    if (killed && death.handled) {
        if (death.sound >= 0) append_play_sound_effect(frame,death.sound,mob.x,mob.y,mob.z,
                                                      death.volume,death.pitch,death.category);
    } else {
        append_play_sound_effect(frame,killed ? kPlaySoundRegistryGenericDeath : kPlaySoundRegistryGenericHurt,
                                 mob.x,mob.y,mob.z,1.f,1.f,kPlaySoundSourceHostile);
    }
    (void)broadcast_visible_mob(frame,a.dimension,static_cast<int>(mob.wire_id));
    return true;
}

struct MobTargets {
    int count = -1;
    // A plugin can request 127 hatches per egg and veto them all. Bound
    // even that unsuccessful work by one full mob pool per dimension/tick.
    int hatch_budget = mc::mobs::kCapacity;
    mc_mob_view values[mc::mobs::kCapacity];
};

struct BreakPoint {
    double x, y, z;
    explicit BreakPoint(const Arrow& a, double t)
        : x(a.x + a.vx*t), y(a.y + a.vy*t), z(a.z + a.vz*t) {}
    BreakPoint(const Arrow& a, const projectiles::Impact& wall) : BreakPoint(a,wall.t) {
        wall.align(x,y,z);
    }
    void apply(Arrow& a) const { a.x = x; a.y = y; a.z = z; }
};

// Run each callback without a pool or observer lock. Admission creates a
// private candidate only visible to CreatureSpawnEvent until it is accepted.
void hatch(Arrow& a, int face, MobTargets& mobs) {
    HostActionCall call;
    if (!call.env || !call.jni.egg_hatch || !call.jni.hatch_spawn) return;
    auto* env = call.env;
    auto plan = static_cast<jbyteArray>(env->CallStaticObjectMethod(
            call.jni.bootstrap_cls,call.jni.egg_hatch,a.id));
    if (call.failed("networkEggHatch") || !plan) return;
    const auto length = env->GetArrayLength(plan);
    std::array<jbyte,66> data{};
    if (length >= 3 && length < static_cast<jsize>(data.size())) {
        env->GetByteArrayRegion(plan,0,length,data.data());
    }
    env->DeleteLocalRef(plan);
    if (call.failed("networkEggHatch(plan)") || a.removed || data[0] <= 0) return;
    const auto* species = reinterpret_cast<const char*>(data.data()+2);
    const auto variant = static_cast<std::uint8_t>((a.flags & projectiles::kColdEgg) ? 2 :
            (a.flags & projectiles::kWarmEgg) ? 3 : 1);
    const float yaw = arrow_packets::yaw(a);
    for (int i = 0; i < data[0] && mobs.hatch_budget > 0; ++i) {
        const auto wire = mc::mobs::begin_hatch(a.dimension,species,a.x,a.y,a.z,yaw,face,
                                              data[1] == 1,variant);
        if (wire <= 0) break;
        --mobs.hatch_budget;
        const bool accepted = env->CallStaticBooleanMethod(call.jni.bootstrap_cls,
                call.jni.hatch_spawn,a.dimension,wire) == JNI_TRUE;
        const bool failed = call.failed("networkHatchSpawn");
        mc::mobs::finish_spawn(static_cast<std::uint32_t>(wire),accepted && !failed && !a.removed);
        if (failed || a.removed) break;
    }
}

void break_thrown(Arrow& a, const BreakPoint& point, int face, MobTargets& mobs) {
    if (a.removed) return;
    point.apply(a);
    if (a.egg()) hatch(a,face,mobs);
    if (!a.removed) a.throw_effect = true;
    a.removed = true;
}

// The caller reserves one orb row before advancing the bottle. Failure of
// admission pauses the tick, without re-firing plugin events on the same hit.
bool bottle_impact(Arrow& a, int target, double t, const projectiles::Impact& wall,
                   mc::experience::RewardTicket& reward) {
    const int face = target ? -1 : wall.face;
    static constexpr std::array<double,3> normals[] = {
        {0,-1,0}, {0,1,0}, {0,0,-1}, {0,0,1}, {-1,0,0}, {1,0,0}
    };
    const std::array<double,3> incoming{-a.vx,-a.vy,-a.vz};
    const auto& direction = face >= 0 && face < 6 ? normals[face] : incoming;
    const double x = a.x, y = a.y, z = a.z;
    (target ? BreakPoint(a,t) : BreakPoint(a,wall)).apply(a);
    HostActionCall call;
    if (!call.env || !call.jni.bottle_impact) {
        a.x = x; a.y = y; a.z = z;
        return false;
    }
    const auto result = call.env->CallStaticLongMethod(call.jni.bootstrap_cls, call.jni.bottle_impact,
            a.id, target, wall.x, wall.y, wall.z, face);
    const bool failed = call.failed("networkBottleImpact");
    if (a.removed) return true;
    if (failed || (result & (1LL << 33)) == 0) {
        // Entity contact was cancelled. Preserve any listener velocity edit
        // when re-clipping the segment against the blocks in its path.
        a.x = x; a.y = y; a.z = z;
        return false;
    }
    const auto amount = static_cast<int>(result & 0x7fffffff);
    if (amount && !reward.commit_bottle(amount,a.uuid.data(),a.x,a.y,a.z,direction)) {
        log_net("experience bottle outside world bounds id=%d",a.id);
    }
    a.bottle_effect = (result & (1LL << 32)) != 0;
    a.removed = true;
    return true;
}

#include "projectile_potions.inl"

bool hostile_hit(Arrow& a,const PlaySlotPtr& victim,const mc_mob_view* mob) {
    if (a.removed || a.grounded()) return false;
    const double length=std::sqrt(a.vx*a.vx+a.vy*a.vy+a.vz*a.vz);
    double damage=std::ceil(a.damage*length);
    if (a.flags & projectiles::kCritical)
        damage+=std::floor(blast_blocks::random_unit()*(std::floor(damage/2.)+2.));
    const auto horizontal=std::hypot(a.vx,a.vz);
    const double impulse=(std::min)(3.2,.4+.6*a.punch);
    const int target=victim ? victim->entity_id : static_cast<int>(mob->wire_id);
    const int slot=victim ? host_player_slot(target) : mob->pool_slot;
    if (slot<0 || slot>=MC_COMBAT_CAPACITY) return false;
    const auto before=mc_entity_health(slot);
    if (victim) {
        const CombatMotion push=horizontal>1.e-7 ? CombatMotion{a.vx*impulse/horizontal,.1,a.vz*impulse/horizontal}
                                                : CombatMotion{};
        if (!end_world::hurt(victim,0,a.id,scale_hostile_damage(damage),"skeleton_arrow",&push)) return false;
    } else {
        const fireball_tick::Cause cause{a.dimension,a.id,6,a.mob_owner,false};
        if (!fireball_tick::damage_mob(cause,*mob,0,damage,impulse,{a.vx,a.vy,a.vz})) return false;
    }
    const auto living=[&] {
        return !a.removed && mc_entity_health(slot)>0 && mc_entity_health(slot)<before &&
            (victim ? host_player_slot(target)==slot && available_for_combat(victim) &&
                victim->dimension==a.dimension && !combat_has_pending_teleport(target)
                    : mc_mobs_pool_slot_of_wire(mob->wire_id)==slot);
    };
    if (!living()) return true;
    if (a.flags & projectiles::kBurning)
        fireball_tick::combust_source(a.dimension,a.id,victim,mob,[&] { return living() && (a.flags & projectiles::kBurning); });
    if (a.mob_effect && living()) {
        HostActionCall call;
        if (call.env && call.jni.skeleton_effect) {
            const auto effect=call.env->CallStaticIntMethod(call.jni.bootstrap_cls,call.jni.skeleton_effect,a.id,target);
            if (!call.failed("networkSkeletonEffect") && mob && effect==a.mob_effect && living())
                (void)mc::mobs::apply_arrow_effect(*mob,effect);
        } else if (mob) (void)mc::mobs::apply_arrow_effect(*mob,a.mob_effect);
    }
    return true;
}

bool try_hit(Arrow& a, const Slots& slots, const PlaySlotPtr& shooter,
             MobTargets& mobs, projectiles::Impact& wall, mc::experience::RewardTicket* reward) {
    const bool hostile=a.mob_shot();
    // A potion keeps flying after the owner leaves or moves worlds.
    // With no active shooter, require the prospective player victim to
    // have received the projectile before accepting direct contact.
    const bool tracked = !hostile && available_for_combat(shooter);
    const int source = tracked ? host_player_slot(shooter->entity_id) : -1;
    const bool detached = hostile || (a.potion() && (source < 0 || mc_entity_health(source) <= 0));
    if (!detached && (source < 0 || mc_entity_health(source) <= 0)) return false;
    double nearest = wall.t;
    PlaySlotPtr victim;
    const mc_mob_view* target = nullptr;
    int hit_part = 0;
    if (hostile || a.throwable() || g_pvp_enabled.load(std::memory_order_relaxed)) {
        for (const auto& peer : slots) {
            if (peer == shooter || !available_for_combat(peer) || peer->dimension != a.dimension ||
                (!a.throwable() && peer->gamemode == 1)) continue;
            const double t = arrow_player_contact(a,peer);
            if (a.ignoring(peer->entity_id,t) || t >= nearest || a.struck(peer->entity_id)) continue;
            if (detached) {
                if (!peer->player_ready || combat_has_pending_teleport(peer->entity_id)) continue;
                std::lock_guard publish(peer->mob_publish_mutex);
                if (!known(*peer,a.id)) continue;
            } else {
                std::lock_guard publish(shooter->mob_publish_mutex);
                if (!player_pair_locked(*shooter,*peer)) continue;
            }
            if (!hostile && !a.throwable() && !allows_arrow_target(shooter->entity_id, peer->entity_id)) continue;
            nearest = t;
            victim = peer;
        }
    }
    if (mobs.count < 0) mobs.count = mc::mobs::snapshot(a.dimension,mobs.values,mc::mobs::kCapacity);
    for (int i = 0; i < mobs.count; ++i) {
        const auto& mob = mobs.values[i];
        const auto* type = mc_mobs_type_by_id(mob.net_type);
        if (!type) continue;
        const auto scale = mc::mobs::size_scale(mob);
        int part = 0;
        const double t = mob.net_type == mc::mobs::kDragonType
            ? mc::mobs::dragon_contact(a, mob, part)
            : projectiles::contact(a,mob.x,mob.y,mob.z,type->width * scale,
                  mc::mobs::shulker::hit_height(mob.net_type,mob.flags,type->height * scale));
        if (hostile && a.mob_owner==static_cast<int>(mob.wire_id) && !(a.flags & projectiles::kLeftShooter)) {
            if (t>=1.) a.flags |= projectiles::kLeftShooter;
            continue;
        }
        if (a.ignoring(static_cast<int>(mob.wire_id),t) || t >= nearest || a.struck(static_cast<int>(mob.wire_id)) ||
            (!detached && !sees_mob(shooter,a.dimension,static_cast<int>(mob.wire_id))) ||
            mc_mobs_pool_slot_of_wire(mob.wire_id) != mob.pool_slot) continue;
        nearest = t;
        victim.reset();
        target = &mob;
        hit_part = part;
    }
    const int crystal = detached ? 0 : end_world::projectile_contact(a,shooter,nearest);
    if (!victim && !target && !crystal) return false;
    const auto id = crystal ? crystal : victim ? victim->entity_id : static_cast<int>(target->wire_id);
    const BreakPoint point(a,nearest);
    const BreakPoint start(a,0);
    if (a.breaks_on_impact()) point.apply(a);
    const bool accepted = a.potion() ? potion_impact(a,id,nearest,wall) :
            reward ? bottle_impact(a,id,nearest,wall,*reward) : hit_event(a,id,wall);
    if (a.breaks_on_impact()) start.apply(a); // damage rechecks the complete segment
    if (!accepted) {
        if (a.removed) return true;
        if ((!a.throwable() || a.potion()) && !crystal) a.reject(id);
        // Re-check the complete new segment if a listener redirected the
        // arrow or built cover while cancelling the entity contact.
        wall = {};
        const auto* store = a.dimension == 0 ? mc_store_current() : mc_store_dimension_store(a.dimension);
        return !projectiles::sweep(a,store,wall);
    }
    if (!crystal && target && target->net_type==mc::mobs::shulker::type && !a.throwable()) {
        // An arrow that hit the shell still fires ProjectileHitEvent. Respect
        // removal and any movement or new cover from the event before bouncing.
        if (a.removed) return true;
        mc_mob_view current{};
        int dim=-1;
        if (mc::mobs::lookup(static_cast<std::uint32_t>(id),dim,current) &&
            dim==a.dimension && current.pool_slot==target->pool_slot &&
            current.net_type==mc::mobs::shulker::type && !(current.flags & MC_MOB_SHULKER_OPEN)) {
            const auto* store=mc_store_dimension_store(dim);
            if (store && arrow_hits(a,store,current.x,current.y,current.z,1.,
                    mc::mobs::shulker::hit_height(current.net_type,current.flags,1.))) {
                a.vx*=-.1; a.vy*=-.1; a.vz*=-.1;
                a.flags&=~projectiles::kCritical;
                a.changed=a.metadata_dirty=true;
                a.reject(id);
                return true;
            }
            a.reject(id);
            wall={};
            return !store || !projectiles::sweep(a,store,wall);
        }
    }
    if (!crystal && target && target->net_type==mc::mobs::enderman::type && !a.throwable()) {
        // An indirect attack can trigger one escape decision. It must not
        // enter the damage or tipped-effect pipeline, even when no safe
        // landing exists. A successful dodge leaves the arrow in flight.
        const auto* store=mc_store_dimension_store(a.dimension);
        const auto* type=mc_mobs_type_by_id(target->net_type);
        mc_mob_view current{};
        int dim=-1;
        if (!a.removed && store && type && enderman_tick::actor(id,dim,current) && dim==a.dimension &&
            arrow_hits(a,store,current.x,current.y,current.z,type->width,type->height)) {
            const bool escaped=enderman_tick::teleport(dim,current,mc::mobs::enderman::Reason::projectile);
            mobs.count=-1;
            if (a.removed) return true;
            if (!escaped) {
                a.vx*=-.1; a.vy*=-.1; a.vz*=-.1;
                a.flags&=~projectiles::kCritical;
                a.changed=a.metadata_dirty=true;
                a.reject(id);
                return true;
            }
        }
        if (a.removed) return true;
        a.reject(id);
        wall={};
        return !store || !projectiles::sweep(a,store,wall);
    }
    if (a.pearl() || a.bottle() || a.potion()) {
        a.removed = true;
        return true;
    }
    if (crystal) {
        if (!a.removed && available_for_combat(shooter) && shooter->dimension == a.dimension &&
            host_player_slot(shooter->entity_id) == source)
            (void)end_world::attack_crystal(shooter,crystal,&a);
        if (a.breaks_on_impact()) break_thrown(a,point,-1,mobs);
        else a.removed = true;
        return true;
    }
    if (a.breaks_on_impact()) {
        if (!a.removed && available_for_combat(shooter) && shooter->dimension == a.dimension &&
                host_player_slot(shooter->entity_id) == source) {
            if (victim) (void)hit_player(a,shooter,source,victim,slots);
            else (void)hit_mob(a,shooter,source,*target,hit_part);
        }
        // A zero-damage hit or a cancelled damage event still shatters an
        // egg or snowball. Cancelling the contact itself took the branch above.
        break_thrown(a,point,-1,mobs);
        return true;
    }
    if (a.removed || (!hostile && (!available_for_combat(shooter) || shooter->dimension != a.dimension ||
        host_player_slot(shooter->entity_id) != source))) return a.removed;
    const bool hit = hostile ? hostile_hit(a,victim,target) :
                     victim ? hit_player(a,shooter,source,victim,slots) : hit_mob(a,shooter,source,*target,hit_part);
    if (hit) {
        if (!a.removed && a.penetrate(id)) return false;
        a.removed = true;
    } else if (!a.removed) {
        // A shield or rejected damage reflects the arrow, without damaging the bow twice.
        a.vx *= -.1;
        a.vy *= -.1;
        a.vz *= -.1;
        a.flags &= ~projectiles::kCritical;
        a.metadata_dirty = true;
        a.changed = true;
    }
    return true;
}

void step(Arrow& a, const Slots& slots, MobTargets& mobs, PlayerIndex& players, std::size_t& collector) {
    if (a.removed) return;
    if (a.fresh) {
        // Entity creation precedes the first physics step, even for point-blank shots.
        a.fresh = false;
        return;
    }
    const auto* store = a.dimension == 0 ? mc_store_current() : mc_store_dimension_store(a.dimension);
    const int x = static_cast<int>(std::floor(a.x)), y = static_cast<int>(std::floor(a.y));
    const int z = static_cast<int>(std::floor(a.z));
    if (!store || !mc_store_chunk_is_loaded(store,x >> 4,z >> 4)) return;
    if (a.area_cloud()) {
        advance_cloud(a);
        return;
    }
    if (a.grounded()) {
        if (!mc_store_chunk_is_loaded(store,a.block_x >> 4,a.block_z >> 4)) return;
        const auto state = mc_store_get(store,a.block_x,a.block_y,a.block_z);
        if (state == static_cast<std::uint32_t>(a.state)) {
            if (++a.age >= projectiles::kMaxAge || ++a.life >= projectiles::kGroundLifetime) a.removed = true;
            else if (a.shake) --a.shake;
            else pickup(a,slots,players,collector);
            return;
        }
        projectiles::unstick(a);
    }
    projectiles::Impact wall;
    std::optional<mc::experience::RewardTicket> bottle;
    bool water = false;
    if (a.bottle()) {
        // A saturated orb pool cannot silently consume a bottle or invoke a
        // listener twice. Preserve the pre-impact projectile, including age.
        bottle.emplace();
        if (!bottle->reserve(a.dimension,a.shooter.data(),a.x,a.y,a.z)) return;
    }
    if (bottle || a.potion() || a.breaks_on_impact()) {
        water = survival_is_water(survival_block_name(mc_store_get(store,x,y,z)));
        if (!projectiles::throwable_sweep(a,store,wall,water)) return;
    } else if (!projectiles::sweep(a,store,wall)) return;
    const auto index = owner(a,slots,players);
    const PlaySlotPtr missing;
    const auto& source = index == PlayerIndex::none ? missing : slots[index];
    // A suspended pearl cannot pull the wrong session across dimensions or
    // disappear before a returning player has finished the world handshake.
    if (a.pearl() && (!available_for_combat(source) || !source->player_ready ||
            combat_has_pending_teleport(source->entity_id))) return;
    // Gateways have no solid collider. Test a full portal cell against the
    // same segment, before resolving any earlier entity or wall impact.
    if (a.pearl()) {
        const mc::collision::Ray ray(a.x,a.y,a.z,a.x+a.vx,a.y+a.vy,a.z+a.vz);
        (void)ray.clear(64,[&](int bx,int by,int bz) {
            const auto state=mc_store_get(store,bx,by,bz);
            if (state != mc::gateways::state()) return true;
            const double t=ray.clip(1,bx,by,bz);
            if (t < wall.t) wall={t,bx,by,bz,1,static_cast<int>(state)};
            return t >= 1;
        });
    }
    if (++a.age >= projectiles::kMaxAge) { a.removed = true; return; }
    if (!a.mob_shot() && !(a.flags & projectiles::kLeftShooter) && (!source || arrow_player_contact(a,source) == 1))
        a.flags |= projectiles::kLeftShooter;
    // Resolve all contacts on the same segment in distance order. Repeat only
    // after a successful penetration (bounded by the protocol's signed byte).
    for (;;) {
        const auto previous = a.penetrated();
        if (try_hit(a,slots,source,mobs,wall,bottle ? &*bottle : nullptr)) return;
        if (a.removed || a.penetrated() == previous) break;
        wall = {};
        if (!projectiles::sweep(a,store,wall)) return;
    }
    if (a.removed) return;
    if (wall.t < 1) {
        if (a.pearl() && static_cast<std::uint32_t>(wall.state) == mc::gateways::state()) {
            a.removed = true;
            const auto tick=mcchajian::bridge::hot::host_tick(mc_bridge_current());
            (void)end_world::gateway(source,{wall.x,wall.y,wall.z},static_cast<int>(tick));
            return;
        }
        // Cancelling a block contact suppresses its interaction. It must not
        // turn a solid block into an opening for a later entity hit.
        if (a.potion()) {
            (void)potion_impact(a,0,wall.t,wall);
            a.removed = true;
            return;
        }
        if (bottle) {
            // Blocks always stop a bottle even when the listener removes it.
            (void)bottle_impact(a,0,wall.t,wall,*bottle);
            a.removed = true;
            return;
        }
        if (a.breaks_on_impact()) {
            const BreakPoint point(a,wall);
            point.apply(a);
            (void)hit_event(a,0,wall);
            break_thrown(a,point,wall.face,mobs);
            return;
        }
        (void)hit_event(a,0,wall);
        if (a.pearl()) a.removed = true; // cancelling teleport does not refund the pearl
        if (a.removed) return;
        wall = {};
        if (!projectiles::sweep(a,store,wall)) return;
        if (wall.t < 1) {
            projectiles::stick(a,wall);
            (void)broadcast_play_sound_effect_at((a.flags & projectiles::kCrossbow) ? 453 : 85,
                                                  a.x,a.y,a.z,1.f,1.f,kPlaySoundSourcePlayers,a.dimension);
            return;
        }
    }
    projectiles::fly(a,(bottle || a.potion() || a.breaks_on_impact()) ? water :
                     survival_is_water(survival_block_name(mc_store_get(store,x,y,z))));
}

struct Publication {
    int id;
    std::size_t arrow, actor;
};

// Reuse the merge buffers across viewers and ticks. All cached entries are
// values, not owning slots or references to compacted projectile rows.
struct Scratch {
    PlayerIndex players;
    std::vector<Publication> updates;
    std::vector<std::uint8_t> inventory;
    std::vector<std::int32_t> next, removed;
    WriteBuffer frame;
};

bool publish(const PlaySlotPtr& viewer, const Slots& slots, std::span<const Arrow> active, Scratch& scratch) {
    if (!viewer || viewer->closed) return false;
    const auto pos = play_slot_position(viewer);
    std::lock_guard lock(viewer->mob_publish_mutex);
    auto& prior = viewer->published_arrows;
    if (!viewer->player_ready || viewer->respawning || viewer->portal_travel_pending ||
        viewer->mob_scope.radius <= 0) {
        viewer->arrow_repair = !prior.empty();
        return !prior.empty();
    }
    auto& frame = scratch.frame;
    auto& next = scratch.next;
    auto& removed = scratch.removed;
    frame.clear();
    next.clear();
    removed.clear();
    std::size_t cursor = 0;
    for (const auto& publication : scratch.updates) {
        const auto& a = active[publication.arrow];
        while (cursor < prior.size() && prior[cursor] < a.id) removed.push_back(prior[cursor++]);
        const bool existing = cursor < prior.size() && prior[cursor] == a.id;
        if (existing) ++cursor;
        const auto* actor = publication.actor == PlayerIndex::none ? nullptr : slots[publication.actor].get();
        const bool visible = a.dimension == viewer->dimension &&
            std::abs(a.x-pos.x) <= 96 && std::abs(a.z-pos.z) <= 96 &&
            viewer->mob_scope.contains(static_cast<int>(std::floor(a.x)) >> 4,
                                       static_cast<int>(std::floor(a.z)) >> 4) &&
            (!actor || actor == viewer.get() || player_pair_locked(*viewer,*actor));
        if (a.removed || !visible) {
            if (existing) {
                if (visible && a.bottle_effect) arrow_packets::bottle_splash(frame,a);
                if (visible && a.throw_effect) append_play_entity_status(frame,a.id,3);
                if (visible && a.collector > 0 && actor && actor->entity_id == a.collector)
                    append_play_take_item_entity(frame,a.id,a.collector,1);
                removed.push_back(a.id);
            }
            continue;
        }
        next.push_back(a.id);
        if (!existing) {
            const int mob=a.mob_owner && mob_views::contains(viewer->visible_mobs,a.mob_owner) ? a.mob_owner : 0;
            arrow_packets::spawn(frame,a,actor ? actor->entity_id : mob);
        } else if (viewer->arrow_repair || a.changed) {
            if (!a.area_cloud() && (viewer->arrow_repair || a.metadata_dirty || a.age % 2 == 0))
                arrow_packets::sync(frame,a);
            if (viewer->arrow_repair || a.metadata_dirty) arrow_packets::metadata(frame,a);
        }
    }
    while (cursor < prior.size()) removed.push_back(prior[cursor++]);
    append_play_remove_entities(frame,removed.data(),removed.size());
    if (!frame.empty() && !play_slot_send_frame(viewer,frame)) {
        viewer->arrow_repair = true;
        return true;
    }
    viewer->arrow_repair = false;
    prior.swap(next);
    return !prior.empty();
}
} // namespace projectile_tick

bool projectile_net_tick() {
    static bool pending = false;
    auto active = projectiles::active();
    if (active.empty() && !pending) return false;
    const auto slots = play_slots_snapshot_all();
    // The fixed-capacity vectors keep references stable across recursive plugin launches.
    // Do not process the newly appended arrows until next tick.
    static projectile_tick::MobTargets targets[3];
    for (auto& candidates : targets) {
        candidates.count = -1;
        candidates.hatch_budget = mc::mobs::kCapacity;
    }
    static projectile_tick::Scratch scratch;
    auto& players = scratch.players;
    players.begin_tick(slots.size(), active.size(), [&](std::size_t index) {
        return slots[index] ? slots[index]->uuid : nullptr;
    });
    auto& updates = scratch.updates;
    auto& inventory = scratch.inventory;
    updates.clear();
    inventory.clear();
    if (!slots.empty()) updates.reserve(active.size());
    for (std::size_t i = 0; i < active.size(); ++i) {
        auto& a = active[i];
        auto collector = projectiles::PlayerIndex::none;
        projectile_tick::step(a,slots,targets[a.dimension],players,collector);
        if (slots.empty()) continue;
        updates.push_back({a.id,i,collector});
        if (collector == projectiles::PlayerIndex::none) continue;
        if (inventory.empty()) inventory.resize(slots.size());
        inventory[collector] = 1;
    }
    pending = false;
    if (!slots.empty()) {
        // Every pickup has already run its event and committed independently.
        // Send the final image once per collector before the individual takes.
        // Reuse this tick's slot ordinal rather than searching by entity id or
        // keeping a session reference in the scratch buffers across ticks.
        for (std::size_t i = 0; i < inventory.size(); ++i) {
            if (!inventory[i]) continue;
            const auto& peer = slots[i];
            if (peer && !peer->closed)
                (void)inventory_send_container_sync(peer,peer->conn_index,"arrow pickup");
        }
        for (auto& update : updates) {
            if (update.actor == projectiles::PlayerIndex::none)
                update.actor = projectile_tick::owner(active[update.arrow],slots,players);
        }
        const auto order = [](const auto& first,const auto& second){return first.id < second.id;};
        if (!std::is_sorted(updates.begin(),updates.end(),order)) std::sort(updates.begin(),updates.end(),order);
        for (const auto& peer : slots) pending |= projectile_tick::publish(peer,slots,active,scratch);
    }
    for (auto& a : active) a.changed = a.metadata_dirty = a.clear_pierce = false;
    const bool ran = !active.empty() && !slots.empty();
    projectiles::compact();
    return ran;
}
