// Included in the host tick namespace. The pool is the authoritative owner
// during callbacks, even before a launch is approved. Slot addresses stay
// stable until the final publication pass, including on plugin removal.
namespace fireball_tick {
using mc::fireballs::Ball;
using mc::fireballs::Vec;
using Slots = std::vector<PlaySlotPtr>;
std::vector<Ball> balls;

Ball* find(int wire) {
    for (auto& b : balls) if (b.wire==wire && !b.removed) return &b;
    return nullptr;
}
bool active(int wire) { return find(wire)!=nullptr; }

bool known(const PlaySlotPtr& player, int dim, int wire) {
    if (!player || !player->player_ready || player->closed || player->respawning ||
        player->dimension!=dim || player->portal_travel_pending) return false;
    std::lock_guard guard(player->mob_publish_mutex);
    const auto& ids=player->published_fireballs;
    return std::find(ids.begin(),ids.end(),wire)!=ids.end();
}

#include "shulker_bullet.inl"

void launch(const mc_mob_attack_event& ev, int dim, const PlaySlotPtr& target) {
    if (balls.size()>=mc::fireballs::kLimit || !available_for_combat(target) ||
        !target->player_ready || combat_has_pending_teleport(target->entity_id) ||
        !sees_mob(target,dim,static_cast<int>(ev.wire_id))) return;
    mc_mob_view actor{};
    int world=-1;
    if (!mc::mobs::lookup(ev.wire_id,world,actor) || world!=dim ||
        (actor.net_type!=mc::mobs::kGhastType && actor.net_type!=mc::mobs::blaze::type &&
         actor.net_type!=mc::mobs::shulker::type) ||
        actor.pool_slot!=ev.pool_slot ||
        actor.health<=0 || actor.pool_slot<0) return;
    const auto p=play_slot_position(target);
    const Vec origin{actor.x,actor.y,actor.z}, feet{p.x,p.y,p.z};
    const bool small=actor.net_type==mc::mobs::blaze::type;
    const bool homing=actor.net_type==mc::mobs::shulker::type;
    const auto distance_sq=(feet-origin).length2();
    if (small ? distance_sq<mc::mobs::blaze::melee_sq || distance_sq>=mc::mobs::blaze::range_sq
              : distance_sq>=(homing ? mc::mobs::shulker::range_sq : 4096.)) return;
    auto* store=mc_store_dimension_store(dim);
    const mc::collision::Ray sight(actor.x,actor.y+(homing ? .5 : small ? mc::mobs::blaze::eye : 2.6),actor.z,
                                   p.x,p.y+p.eye_height,p.z);
    if (!store || !sight.clear(128,[&](int x,int y,int z) {
        return mc_store_chunk_is_loaded(store,x>>4,z>>4) &&
               sight.clip(mc_store_get(store,x,y,z),x,y,z)>=1.;
    })) return;
    const int wire=static_cast<int>(mc_entity_alloc_id()), owner=static_cast<int>(ev.wire_id);
    const Vec aim{p.x,p.y+p.eye_height*(.9/1.62),p.z};
    auto row=homing ? mc::fireballs::launch_bullet(wire,dim,owner,target->entity_id,origin)
                 : small ? mc::fireballs::launch_small(wire,dim,owner,origin,aim,blast_blocks::random_unit,aim.y-p.y)
                   : mc::fireballs::launch(wire,dim,owner,origin,aim);
    if (!row.valid()) return;
    if (!balls.capacity()) balls.reserve(mc::fireballs::kLimit);
    auto& b=balls.emplace_back(row);
    HostActionCall call;
    if (call.env && call.jni.fireball_launch) {
        const bool ok=call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.fireball_launch,
                                                        dim,b.wire)!=JNI_FALSE;
        if (call.failed("networkFireballLaunch") || !ok || !b.valid() ||
            mc_mobs_pool_slot_of_wire(ev.wire_id)!=ev.pool_slot) {
            b.removed=true;
            return;
        }
    }
    if (homing) {
        WriteBuffer frame;
        append_play_sound_effect(frame,1412,actor.x,actor.y,actor.z,2.f,1.f,kPlaySoundSourceHostile);
        (void)broadcast_visible_mob(frame,dim,owner);
        return;
    }
    end_world::effect({static_cast<int>(std::floor(actor.x)),static_cast<int>(std::floor(actor.y)),
                       static_cast<int>(std::floor(actor.z))},small ? 1018 : 1016,0,dim);
}

bool deflect(const PlaySlotPtr& player, int wire) {
    auto* b=find(wire);
    if (!b) return false;
    if (b->small || b->skull) return true; // Only large fireballs can be returned.
    const auto tick=mcchajian::bridge::hot::host_tick(mc_bridge_current());
    const int actor=player->entity_id;
    const auto generation=b->generation;
    auto valid=[&] {
        if (b->removed || b->generation!=generation || b->last_deflection==tick ||
            !known(player,b->dimension,b->wire) || !available_for_combat(player) ||
            combat_has_pending_teleport(actor)) return false;
        const auto p=play_slot_position(player);
        const auto size=b->homing.enabled ? .3125 : 1.;
        return mc::combat::player_melee_in_reach(mc_store_dimension_store(b->dimension),
            p.x,p.y,p.z,p.eye_height,b->position.x,b->position.y,b->position.z,size,size,kPlayerAttackMaxDistanceSq);
    };
    if (!valid()) return true;
    HostActionCall call;
    if (call.env && call.jni.fireball_deflect) {
        const bool ok=call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.fireball_deflect,
                                                        b->dimension,wire,actor)!=JNI_FALSE;
        if (call.failed("networkFireballDeflect") || !ok || !valid()) return true;
    }
    const auto p=play_slot_position(player);
    if (b->homing.enabled) {
        bullet_sound(*b,1406);
        b->removed=true;
    } else b->reflect(actor,p.yaw,p.pitch,tick);
    return true;
}

// Even after the last impact, a changing view can owe one final removal.
bool publish(const PlaySlotPtr& player) {
    if (!player || player->closed) return false;
    std::lock_guard guard(player->mob_publish_mutex);
    auto& before=player->published_fireballs;
    if (!player->player_ready || player->portal_travel_pending || player->respawning || player->mob_scope.radius<=0)
        return !before.empty();
    static thread_local WriteBuffer frame;
    static thread_local std::vector<std::int32_t> next,removed;
    frame.clear(); next.clear(); removed.clear();
    for (const auto& b : balls) {
        const auto p=b.position, v=b.velocity;
        if (b.removed || b.dimension!=player->dimension ||
            !player->mob_scope.contains(static_cast<int>(std::floor(p.x))>>4,
                                        static_cast<int>(std::floor(p.z))>>4)) continue;
        const bool added=std::find(before.begin(),before.end(),b.wire)==before.end();
        if (added) {
            std::uint8_t uuid[16]{};
            mob_views::mob_entity_uuid(static_cast<std::uint32_t>(b.wire),uuid);
            uuid[2]='F'; uuid[3]='I'; uuid[4]='R'; uuid[5]='E';
            WriteBuffer data;
            data.append_varint(b.wire);
            data.append(uuid,sizeof(uuid));
            data.append_varint(b.type());
            end_world::write_number(data,p.x); end_world::write_number(data,p.y); end_world::write_number(data,p.z);
            append_play_lp_vec3(data,v.x,v.y,v.z);
            data.append_u8(0); data.append_u8(0); data.append_u8(0);
            data.append_varint(b.owner);
            packet_append(frame,kPlayClientboundAddEntity,data.raw());
        }
        if (b.skull && (added || b.charge_dirty)) {
            WriteBuffer data;
            data.append_varint(b.wire);
            data.append_u8(8); data.append_varint(8); data.append_u8(b.charged ? 1 : 0);
            data.append_u8(0xff);
            packet_append(frame,kPlayClientboundSetEntityData,data.raw());
        }
        append_play_sync_entity_position(frame,b.wire,p.x,p.y,p.z,v.x,v.y,v.z,0,0,false);
        next.push_back(b.wire);
    }
    for (const auto wire : before)
        if (std::find(next.begin(),next.end(),wire)==next.end()) removed.push_back(wire);
    append_play_remove_entities(frame,removed.data(),removed.size());
    if (!frame.empty() && !play_slot_send_frame(player,frame)) return !before.empty();
    before.swap(next);
    return false;
}

int owner(int wire) {
    const auto* ball=find(wire);
    return ball ? ball->owner : 0;
}

struct Cause {
    int dimension;
    int wire;
    int kind; // 0 crystal, 1 large fireball, 3 small fireball, 4 creeper, 5 burning, 6 hostile arrow, 7 poison, 8 water, 9 potion
    int owner;
    bool player;
    bool valid() const {
        if (kind==1 || kind==3 || kind==12 || kind==13) return active(wire);
        if (kind==4) return mc::mobs::creeper::active(dimension,wire);
        if (kind==11) return mc::mobs::wither::active(dimension,wire);
        if (kind==5 || kind==7 || kind==8 || kind==10) return wire==0;
        if (kind==9) {
            const auto* a=projectiles::by_id(wire);
            return a && !a->removed && a->potion() && a->dimension==dimension;
        }
        if (kind==6) {
            const auto* a=projectiles::by_id(wire);
            return a && a->mob_shot() && a->dimension==dimension && a->mob_owner==owner;
        }
        return !wire || mc::mobs::end::arena(dimension).find(wire)!=nullptr;
    }
    PlaySlotPtr credit() const {
        const auto p=player && owner ? play_slot_by_entity(owner) : PlaySlotPtr{};
        return p && !p->closed && p->dimension==dimension && !p->respawning ? p : PlaySlotPtr{};
    }
    int pool() const {
        if (!owner) return -1;
        if (player) return credit() ? host_player_slot(owner) : -1;
        int dim=-1;
        mc_mob_view mob{};
        return mc::mobs::lookup(static_cast<std::uint32_t>(owner),dim,mob) && dim==dimension ?
            mob.pool_slot : -1;
    }
};

int damage_mob(const Cause& cause, const mc_mob_view& m, int type, double amount,
                double impulse, Vec direction) {
    // Bound dragons have separate crystal-link damage and a durable death
    // record. A general explosion must not commit their reward twice.
    if (m.net_type==mc::mobs::wither::type &&
        (mc::mobs::wither::invulnerable(cause.dimension,m.wire_id,type==0) ||
         (!cause.player && (cause.kind==11 || cause.kind==12) &&
          mc::mobs::wither::active(cause.dimension,cause.owner)))) return 0;
    if (m.net_type==mc::mobs::kDragonType || !cause.valid() || m.health<=0 || m.pool_slot<0 ||
        mc_combat_hurt_time(m.pool_slot)>0 || !(amount>0) ||
        mc_mobs_pool_slot_of_wire(m.wire_id)!=m.pool_slot) return 0;
    const int target=static_cast<int>(m.wire_id), dim=cause.dimension;
    const auto contact=[&] {
        if (!cause.valid()) return false;
        if (cause.kind==8) return mc::mobs::enderman::wet(m);
        if (cause.kind!=6) return true;
        const auto* a=projectiles::by_id(cause.wire);
        const auto* def=mc_mobs_type_by_id(m.net_type);
        const auto scale=mc::mobs::size_scale(m);
        const auto* store=mc_store_dimension_store(dim);
        return store && a && def && arrow_hits(*a,store,m.x,m.y,m.z,def->width*scale,
                mc::mobs::shulker::hit_height(m.net_type,m.flags,def->height*scale));
    };
    if (!contact()) return 0;
    HostActionCall call;
    const bool events=call.env && call.jni.fireball_damage && (cause.wire || type==31 || cause.kind==7 || cause.kind==8 || cause.kind==10);
    if (events) {
        amount=call.env->CallStaticDoubleMethod(call.jni.bootstrap_cls,call.jni.fireball_damage,
                                                dim,cause.wire,target,type,amount);
        if (call.failed("networkFireballDamage") || !std::isfinite(amount) || !(amount>0) ||
            !contact() || mc_mobs_pool_slot_of_wire(m.wire_id)!=m.pool_slot) return 0;
    }
    if (cause.kind==7) {
        amount=(std::min)(amount,m.health-1.);
        if (!(amount>0.)) return 0;
    }
    MobDeathOutput death;
    mc::experience::RewardTicket reward;
    const auto player=cause.credit();
    const bool lethal=events && amount>=m.health && call.jni.fireball_death && call.jni.fireball_death_applied;
    const auto applied=[&](bool committed) {
        call.env->CallStaticVoidMethod(call.jni.bootstrap_cls,call.jni.fireball_death_applied,
                                       dim,cause.wire,target,committed?JNI_TRUE:JNI_FALSE);
        call.failed("networkFireballDeathApplied");
    };
    if (lethal) {
        const bool capacity=player && reward.reserve(dim,player->uuid,m.x,m.y+.3,m.z);
        if (!prepare_mob_death(call,nullptr,m,dim,0,capacity,death,cause.wire,type) || !contact()) {
            applied(false);
            return 0;
        }
    }
    const auto resident = death.xp > 0 && m.net_type == mc::mobs::villager::type
            ? mc::mobs::villager::appearance(m.wire_id) : mc::mobs::villager::Appearance{};
    bool infested=false;
    const int rc=mc::mobs::impact_hit(mc_bridge_current(),dim,m,cause.pool(),amount,impulse,
                                      direction.x,direction.z,death.handled,death.revive,&infested);
    if (lethal) applied(rc==2);
    if (rc<=0) return 0;
    if (rc==2 && death.xp>0) {
        std::uint8_t uuid[16]{};
        if (resident.id) resident.uuid(uuid);
        else mob_views::mob_entity_uuid(m.wire_id,uuid);
        if (!reward.commit_mob(death.xp,uuid)) log_net("projectile XP delivery failed target=%d",target);
    }
    WriteBuffer frame;
    append_play_entity_status(frame,target,rc==2 ? 3 : 2);
    if (rc==2 && death.handled) {
        if (death.sound>=0) append_play_sound_effect(frame,death.sound,m.x,m.y,m.z,
                                                      death.volume,death.pitch,death.category);
    } else append_play_sound_effect(frame,rc==2 ? kPlaySoundRegistryGenericDeath : kPlaySoundRegistryGenericHurt,
                                    m.x,m.y,m.z,1.f,1.f,kPlaySoundSourceHostile);
    (void)broadcast_visible_mob(frame,dim,target);
    if (infested && !(death.revive>0)) mc::mobs::trial_infest(dim,m,approve_creature_spawn);
    return rc;
}

using MobList=std::vector<mc_mob_view>;
void collect(int dim, MobList& rows) {
    rows.resize(mc::mobs::kCapacity);
    const int count=mc::mobs::snapshot(dim,rows.data(),mc::mobs::kCapacity);
    rows.resize(static_cast<std::size_t>((std::max)(0,count)));
}

double exposure(const mc_chunk_store* store,Vec from,Vec pos,double w,double h) {
    return mc::blast::exposure(store,from.x,from.y,from.z,pos.x,pos.y,pos.z,w,h);
}

void explode(int dim, int wire, int kind, int actor, bool player, Vec center,
             double radius, bool fire) {
    const Cause cause{dim,wire,kind,actor,player};
    auto* store=mc_store_dimension_store(dim);
    if (!store || !(radius>0 && radius<=mc::fireballs::kMaxPower) || !cause.valid()) return;
    const int type=player ? 35 : 9;
    const double range=2.*radius;
    const auto damage=[&](double impact) { return std::floor((impact*impact+impact)*3.5*range+1.); };
    for (const auto& p : play_slots_snapshot_all()) {
        if (!available_for_combat(p) || !p->player_ready || p->dimension!=dim ||
            p->gamemode==1 || !cause.valid()) continue;
        const auto at=play_slot_position(p);
        const Vec feet{at.x,at.y,at.z};
        const auto dist=std::sqrt((feet-center).length2());
        if (dist>=range) continue;
        const double impact=(1.-dist/range)*exposure(store,center,feet,.6,(std::max)(.2,at.eye_height+.18));
        if (!(impact>0)) continue;
        const auto push=(feet+Vec{0,at.eye_height,0}-center).unit()*impact;
        const CombatMotion motion{push.x,push.y,push.z};
        (void)end_world::hurt(p,type,wire,scale_hostile_damage(damage(impact)),
                              kind==4 ? "creeper" : kind==11 ? "wither" : kind ? "fireball_explosion" : "end_crystal",&motion);
    }
    if (wire && cause.valid()) {
        static thread_local MobList affected;
        collect(dim,affected);
        for (const auto& m : affected) {
            if (m.net_type==mc::mobs::kDragonType || m.health<=0 ||
                ((kind==4 || kind==11) && static_cast<int>(m.wire_id)==wire)) continue;
            const Vec feet{m.x,m.y,m.z};
            const auto delta=feet-center;
            const double dist=std::sqrt(delta.length2());
            if (dist>=range) continue;
            mc::mobs::HitBox box;
            if (!mc::mobs::hit_box(m,0,box)) continue;
            const double impact=(1.-dist/range)*exposure(store,center,feet,box.width,box.height);
            if (impact>0) damage_mob(cause,m,type,damage(impact),impact,delta);
        }
    }
    if (!cause.valid()) return;
    const auto x=static_cast<int>(std::floor(center.x)), z=static_cast<int>(std::floor(center.z));
    const auto* skull=kind==12 ? find(wire) : nullptr;
    const int broken=blast_blocks::explode({dim,wire,kind,center},store,static_cast<float>(radius),fire,
                                          skull && skull->charged);
    WriteBuffer frame;
    end_world::explosion_frame(frame,center.x,center.y,center.z,radius,broken);
    end_world::send_near(frame,dim,x,z);
}

// The combat sidecar is shared with Bukkit. Keep one absolute expiry for
// API reads, player fire damage, mob burning and the metadata flag.
bool fire_immune(int type) {
    const auto* attrs=mc::mobs::defaults(type);
    return attrs && attrs->fire_immune;
}

bool mark_fire(mc_mob_view& mob,mc_chunk_store* store,std::uint64_t now) {
    if (mob.pool_slot<0 || mob.pool_slot>=MC_COMBAT_CAPACITY) return false;
    auto& until=mcchajian::bridge::hot::combat_state()->slots[mob.pool_slot].fire_until_tick;
    if (until<=now) return false;
    const int x=static_cast<int>(std::floor(mob.x)),y=static_cast<int>(std::floor(mob.y)),
              z=static_cast<int>(std::floor(mob.z));
    const auto* type=mc_mobs_type_by_id(mob.net_type);
    const int eye=type ? static_cast<int>(std::floor(mob.y+mc::combat::mob_eye_height(*type)*
                                                    mc::mobs::size_scale(mob))) : y;
    if (fire_immune(mob.net_type) || survival_is_water(survival_block_name(mc_store_get(store,x,y,z))) ||
        sunlight::in_rain(store,x,eye,z)) {
        until=0;
        return false;
    }
    mob.flags|=MC_MOB_FLAG_BURNING;
    return (until-now)%20==0;
}

void detonate(int dim,const mc_mob_view& m) {
    namespace creeper=mc::mobs::creeper;
    const int wire=static_cast<int>(m.wire_id);
    creeper::Row state{};
    if (!creeper::read(dim,wire,state) || !creeper::begin(dim,wire,state[7])) return;
    // Hold the original wire through prime, damage, ignition and block
    // selection. Listeners can cancel priming without consuming this mob.
    float radius=static_cast<float>((std::min)(32,state[3]*(state[0] ? 2 : 1)));
    bool fire=false;
    HostActionCall call;
    if (call.env && call.jni.creeper_prime) {
        const auto result=call.env->CallStaticLongMethod(call.jni.bootstrap_cls,call.jni.creeper_prime,
                                                         dim,wire,radius);
        if (call.failed("networkCreeperPrime") || result<0) {
            creeper::finish(dim,wire,false);
            return;
        }
        radius=std::bit_cast<float>(static_cast<std::uint32_t>(result));
        fire=(result>>32)&1;
    }
    if (!(radius>=0.f && radius<=mc::fireballs::kMaxPower) || !creeper::active(dim,wire)) {
        creeper::finish(dim,wire,false);
        return;
    }
    explode(dim,wire,4,wire,false,{m.x,m.y,m.z},radius,fire);
    creeper::finish(dim,wire,true);
}

void tick_potions(int dim) {
    using Timers = mc::mobs::PotionTimers;
    const auto& queue = mc::mobs::potion_pulses(dim);
    if (queue.empty()) return;
    HostActionCall call;
    for (const auto& pulse : queue) {
        const auto& effect = pulse.effect;
        const auto target = static_cast<int>(pulse.wire);
        const auto unchanged = [&] {
            return mc::mobs::potion_state(dim,pulse.wire,effect.id) ==
                   static_cast<std::int64_t>(effect.after_tick());
        };
        if (!unchanged()) continue;
        const auto row = static_cast<jlong>(effect.pack());
        if (pulse.apply) {
            const bool poison = effect.id == Timers::poison;
            double amount = effect.id == Timers::regeneration ? 1. :
                            (poison || effect.id == Timers::wither) ? -1. : 0.;
            if (call.env && call.jni.mob_potion_tick) {
                amount = call.env->CallStaticDoubleMethod(call.jni.bootstrap_cls,call.jni.mob_potion_tick,
                                                         dim,target,row);
                if (call.failed("networkMobPotionTick")) amount = 0.;
            } else if (call.env && call.jni.potion_regain && effect.id == Timers::regeneration) {
                amount = call.env->CallStaticDoubleMethod(call.jni.bootstrap_cls,call.jni.potion_regain,
                                                         dim,target);
                if (call.failed("networkPotionRegain")) amount = 0.;
            }
            // Re-read the current mob. A plugin can modify its health, remove
            // the effect, or kill and replace the mob while handling the tick.
            mc_mob_view current{};
            int dimension = -1;
            if (amount != 0 && std::isfinite(amount) && unchanged() &&
                mc::mobs::lookup(pulse.wire,dimension,current) && dimension == dim && current.pool_slot == pulse.slot) {
                if (amount > 0) (void)mc::mobs::potion_heal(current,amount);
                else {
                    // 127 selects MAGIC separately from the POISON cause on
                    // the Java bridge. Neither receives projectile/XP credit.
                    const int type = poison ? 27 : effect.id == Timers::wither ? 48 : 127;
                    (void)damage_mob({dim,0,poison ? 7 : 10,0,false},current,type,-amount,0.,{});
                }
            }
        }
        if ((effect.ticks == 0 || effect.ticks == 1) && call.env && call.jni.mob_potion_expired && unchanged()) {
            call.env->CallStaticVoidMethod(call.jni.bootstrap_cls,call.jni.mob_potion_expired,dim,target,row);
            (void)call.failed("networkMobPotionExpired");
        }
    }
}

void burn(int dim,const mc_mob_view& mob,std::uint64_t now) {
    if (!(mob.flags & MC_MOB_FLAG_BURNING) || mob.pool_slot<0 ||
        mc_mobs_pool_slot_of_wire(mob.wire_id)!=mob.pool_slot) return;
    const auto until=mcchajian::bridge::hot::combat_state()->slots[mob.pool_slot].fire_until_tick;
    if (until>now && (until-now)%20==0)
        (void)damage_mob({dim,0,5,0,false},mob,31,1.,0.,{});
}

template<class Active>
void combust_source(int dim,int wire,const PlaySlotPtr& victim,const mc_mob_view* mob,Active active_now) {
    const int target=victim ? victim->entity_id : static_cast<int>(mob->wire_id);
    const int slot=victim ? host_player_slot(target) : mob->pool_slot;
    const auto current=[&] {
        if (!active_now() || slot<0 || slot>=MC_COMBAT_CAPACITY ||
            !(mc_entity_health(slot)>0)) return false;
        if (victim) return available_for_combat(victim) && victim->dimension==dim &&
            !combat_has_pending_teleport(target) && host_player_slot(target)==slot;
        return mc_mobs_pool_slot_of_wire(mob->wire_id)==slot && !fire_immune(mob->net_type);
    };
    if (!current()) return;
    int duration=100;
    HostActionCall call;
    if (call.env && call.jni.fireball_combust) {
        duration=call.env->CallStaticIntMethod(call.jni.bootstrap_cls,call.jni.fireball_combust,
                                               dim,wire,target,duration);
        if (call.failed("networkFireballCombust") || !current() || duration<=0 || duration>1000000) return;
    }
    auto& until=mcchajian::bridge::hot::combat_state()->slots[slot].fire_until_tick;
    const auto now=mcchajian::bridge::hot::host_tick(mc_bridge_current());
    until=(std::max)(until,now+static_cast<std::uint64_t>(duration));
}

void combust(Ball& b,const PlaySlotPtr& victim,const mc_mob_view* mob) {
    const auto generation=b.generation;
    combust_source(b.dimension,b.wire,victim,mob,[&] { return !b.removed && b.generation==generation && b.fire; });
}

void ignite_face(Ball& b,mc_chunk_store* store,const projectiles::Impact& wall) {
    if (!b.fire || wall.face<0 || wall.face>=6) return;
    constexpr int offsets[][3]={{0,-1,0},{0,1,0},{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}};
    const auto& delta=offsets[wall.face];
    const int x=wall.x+delta[0],y=wall.y+delta[1],z=wall.z+delta[2];
    const auto generation=b.generation;
    const auto current=[&] {
        return !b.removed && b.fire && generation==b.generation &&
            (b.player || !b.owner || mc::rules::enabled(mc::rules::Id::MobGriefing)) &&
            y>=(b.dimension ? 0 : -64) && y<(b.dimension ? 256 : 320) &&
            mc_store_chunk_is_loaded(store,x>>4,z>>4) &&
            mc_store_get(store,wall.x,wall.y,wall.z)==static_cast<std::uint32_t>(wall.state) &&
            mc::blast::air(mc_store_get(store,x,y,z));
    };
    if (!current()) return;
    HostActionCall call;
    if (call.env && call.jni.blast_ignite) {
        const bool ok=call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.blast_ignite,
                                                        b.dimension,b.wire,3,x,y,z)!=JNI_FALSE;
        if (call.failed("networkBlastIgnite") || !ok || !current()) return;
    }
    const auto fire=dim_block_state("fire");
    if (fire) (void)end_world::Builder{store}.put(x,y,z,fire);
}

void step(Ball& b,const Slots& players,const MobList& mobs) {
    if (!b.valid()) { b.removed=true; return; }
    if (b.fresh) { b.fresh=false; return; }
    auto* store=mc_store_dimension_store(b.dimension);
    if (b.homing.enabled) {
        if (!play_difficulty_state().difficulty) { b.removed=true; return; }
        guide_bullet(b,store);
    }
    projectiles::Arrow ray{};
    ray.id=b.wire;
    ray.dimension=b.dimension;
    ray.x=b.position.x; ray.y=b.position.y; ray.z=b.position.z;
    ray.vx=b.velocity.x; ray.vy=b.velocity.y; ray.vz=b.velocity.z;
    projectiles::Impact wall{};
    if (!store || !projectiles::sweep(ray,store,wall)) {
        // Do not load or damage an unseen chunk. Pause for a later observer.
        if (++b.age>=mc::fireballs::kMaxAge) b.removed=true;
        return;
    }
    double t=wall.t;
    PlaySlotPtr victim;
    const mc_mob_view* mob=nullptr;
    for (const auto& p : players) {
        if (!available_for_combat(p) || !p->player_ready || p->dimension!=b.dimension ||
            p->gamemode==1 || (b.player && p->entity_id==b.owner) ||
            combat_has_pending_teleport(p->entity_id)) continue;
        const double contact=arrow_player_contact(ray,p);
        if (contact<t) { victim=p; t=contact; }
    }
    for (const auto& m : mobs) {
        if ((!b.player && static_cast<int>(m.wire_id)==b.owner) || m.health<=0 ||
            std::abs(m.x-ray.x)>18 || std::abs(m.z-ray.z)>18 || std::abs(m.y-ray.y)>24) continue;
        mc::mobs::HitBox box;
        if (!mc::mobs::hit_box(m,0,box)) continue;
        const auto contact=projectiles::contact(ray,box.x,box.y,box.z,box.width,box.height);
        if (contact<t) { victim.reset(); mob=&m; t=contact; }
    }
    if (t>=1.) {
        const auto state=mc_store_get(store,static_cast<int>(std::floor(ray.x)),
            static_cast<int>(std::floor(ray.y)),static_cast<int>(std::floor(ray.z)));
        b.advance(survival_is_water(survival_block_name(state)));
        return;
    }
    const auto before=b.generation;
    const int target=victim ? victim->entity_id : mob ? static_cast<int>(mob->wire_id) : 0;
    // Keep the blast just outside a struck face, including its positive
    // coordinate boundary. Starting inside stone would shield the entire sky.
    b.position=b.position+b.velocity*(target ? t : (std::max)(0.,t-1.e-6));
    HostActionCall call;
    if (call.env && call.jni.fireball_hit) {
        const bool ok=call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.fireball_hit,
            b.dimension,b.wire,target,wall.x,wall.y,wall.z,target ? -1 : wall.face)!=JNI_FALSE;
        if (call.failed("networkFireballHit") || !ok || b.removed) { b.removed=true; return; }
        if (before!=b.generation) return; // The plugin redirected a live projectile.
    }
    const Cause cause{b.dimension,b.wire,b.homing.enabled ? 13 : b.skull ? 12 : b.small ? 3 : 1,b.owner,b.player};
    if (b.homing.enabled) {
        bool levitate=false;
        if (victim && available_for_combat(victim) && victim->dimension==b.dimension &&
            victim->gamemode!=1 && !combat_has_pending_teleport(target) && arrow_player_contact(ray,victim)<wall.t) {
            const int slot=host_player_slot(target);
            levitate=slot>=0 && end_world::hurt(victim,30,b.wire,b.player ? 4. : scale_hostile_damage(4.),
                "shulker_bullet") && host_player_slot(target)==slot && mc_entity_health(slot)>0;
        } else if (mob) {
            levitate=damage_mob(cause,*mob,30,4.,0.,b.velocity)==1;
        }
        if (b.removed || before!=b.generation) return;
        if (levitate && call.env && call.jni.shulker_effect) {
            call.env->CallStaticVoidMethod(call.jni.bootstrap_cls,call.jni.shulker_effect,b.dimension,b.wire,target);
            (void)call.failed("networkShulkerEffect");
        }
        if (!b.removed && before==b.generation) {
            bullet_sound(b,1405);
            b.removed=true;
        }
        return;
    }
    const bool attributed=cause.pool()>=0;
    const int type=b.skull ? 49 : attributed ? 14 : 46;
    int skull_hit=0;
    if (victim) {
        if (!available_for_combat(victim) || victim->dimension!=b.dimension ||
            combat_has_pending_teleport(victim->entity_id) || arrow_player_contact(ray,victim)>=wall.t) {
            b.removed=true;
            return;
        }
        if (b.skull) {
            const double base=attributed ? 8. : 5.;
            const auto slot=host_player_slot(target);
            if (slot>=0 && end_world::hurt(victim,type,b.wire,
                    b.player ? base : scale_hostile_damage(base),"wither_skull") &&
                host_player_slot(target)==slot) skull_hit=mc_entity_health(slot)>0 ? 1 : 2;
        } else {
            const auto effects=survival_collect_effects(mcchajian::bridge::hot::ext_state(),
                mcchajian::bridge::hot::host_tick(mc_bridge_current()),victim->entity_id);
            const double base=b.small ? 5. : 6.;
            const double amount=!b.player && b.owner ? scale_hostile_damage(base) : base;
            if (effects.fire_resistance<0 && mc::rules::enabled(mc::rules::Id::FireDamage) &&
                end_world::hurt(victim,type,b.wire,amount,"fireball") && b.small && b.generation==before)
                combust(b,victim,nullptr);
        }
    } else if (mob) {
        if (b.skull) skull_hit=damage_mob(cause,*mob,type,attributed ? 8. : 5.,0.,b.velocity);
        else {
            const bool returned=!b.small && b.player && mob->net_type==mc::mobs::kGhastType;
            if ((returned || !fire_immune(mob->net_type)) &&
                damage_mob(cause,*mob,type,returned ? 1000. : b.small ? 5. : 6.,0.,b.velocity)==1 &&
                b.small && b.generation==before) combust(b,{},mob);
        }
    } else if (mc_store_get(store,wall.x,wall.y,wall.z)!=static_cast<std::uint32_t>(wall.state)) {
        b.removed=true;
        return;
    }
    if (b.removed || before!=b.generation) return;
    if (skull_hit==2 && !cause.player && cause.owner>0)
        wither_regain(b.dimension,cause.owner,2,5.);
    if (skull_hit==1 && call.env && call.jni.wither_effect) {
        const int difficulty=play_difficulty_state().difficulty;
        if (difficulty>=2) {
            call.env->CallStaticVoidMethod(call.jni.bootstrap_cls,call.jni.wither_effect,
                                           b.dimension,b.wire,target,difficulty==3 ? 800 : 200);
            (void)call.failed("networkWitherEffect");
        }
    }
    if (b.removed || before!=b.generation) return;
    if (b.small) {
        if (!target) ignite_face(b,store,wall);
        if (b.generation==before) b.removed=true;
        return;
    }
    double radius=b.power;
    bool fire=b.fire;
    if (call.env && call.jni.fireball_prime) {
        const auto result=call.env->CallStaticLongMethod(call.jni.bootstrap_cls,call.jni.fireball_prime,
                                                         b.dimension,b.wire);
        if (call.failed("networkFireballPrime") || result<0 || b.removed) { b.removed=true; return; }
        radius=std::bit_cast<float>(static_cast<std::uint32_t>(result));
        fire=(result>>32)&1;
    }
    if (b.removed || b.generation!=before) return;
    explode(b.dimension,b.wire,b.skull ? 12 : 1,b.owner,b.player,b.position,radius,fire);
    b.removed=true;
}

void tick() {
    static thread_local bool pending=false;
    if (balls.empty() && !pending) return;
    const auto players=play_slots_snapshot_all();
    static thread_local std::array<MobList,3> targets;
    bool ready[3]{};
    for (auto& b : balls) {
        if (b.removed) continue;
        const int dim=b.dimension;
        if (!ready[dim]) { collect(dim,targets[dim]); ready[dim]=true; }
        step(b,players,targets[dim]);
    }
    pending=false;
    for (const auto& p : players) pending |= publish(p);
    if (!pending) for (auto& b : balls) b.charge_dirty=false;
    std::erase_if(balls,[](const Ball& b){ return b.removed; });
}
} // namespace fireball_tick
