// Included inside projectile_tick. A captured point is visible to both hit
// and splash callbacks. Cancelling just the entity hit preserves flight and
// any listener velocity edit; a veto of the splash consumes the bottle.
bool potion_impact(Arrow& a, int target, double t, const projectiles::Impact& wall) {
    const double x = a.x, y = a.y, z = a.z;
    a.x += t * a.vx;
    a.y += t * a.vy;
    a.z += t * a.vz;
    HostActionCall call;
    int result = 1;
    if (call.env && call.jni.potion_impact) {
        result = call.env->CallStaticIntMethod(call.jni.bootstrap_cls, call.jni.potion_impact,
                a.id,target,wall.x,wall.y,wall.z,target ? -1 : wall.face);
        if (call.failed("networkPotionImpact")) result = 1;
    }
    if (a.removed) return true;
    if (target && result == 0) {
        a.x = x; a.y = y; a.z = z;
        return false;
    }
    a.bottle_effect = result == 2;
    a.removed = true;
    return true;
}

void advance_cloud(Arrow& a) {
    auto& cloud = a.cloud;
    const int age = ++a.age;
    const bool waiting = age < cloud.wait_time;
    if (age >= projectiles::kMaxAge || age >= cloud.wait_time + cloud.duration) a.removed = true;
    if (waiting && !a.removed) return;
    if (!a.removed && cloud.radius_step != 0) {
        cloud.radius = std::clamp(cloud.radius + cloud.radius_step, 0.f, 32.f);
        if (cloud.radius < .5f) a.removed = true;
    }
    if (age == cloud.wait_time || cloud.radius_step != 0) a.changed = a.metadata_dirty = true;
    // Only the sparse five-tick application cycle calls the plugin layer.
    // A negative ID releases the reapplication map after natural expiry.
    if (a.removed || age % 5 == 0) {
        HostActionCall call;
        if (call.env && call.jni.potion_cloud) {
            call.env->CallStaticVoidMethod(call.jni.bootstrap_cls, call.jni.potion_cloud,
                                           a.removed ? -a.id : a.id);
            (void)call.failed("networkPotionCloud");
        }
    }
}

// Revalidate both handles after plugin callbacks. A thrown bottle and its
// cloud can outlive the player, but neither can damage another dimension.
bool potion_on_mob(int wire,int target,int effect,int duration,int amplifier,double amount) {
    const auto* shot = projectiles::by_id(wire);
    if (!shot || shot->removed || !shot->potion() || target<=0) return false;
    int dim=-1;
    mc_mob_view mob{};
    if (!mc::mobs::lookup(static_cast<std::uint32_t>(target),dim,mob) || dim!=shot->dimension ||
        mob.net_type==mc::mobs::kDragonType || mob.pool_slot<0) return false;
    if (effect>=0) return mc::mobs::potion_effect(mob,effect,duration,amplifier);
    if (!std::isfinite(amount) || !(amount>0)) return false;
    if (effect==-1) return mc::mobs::potion_heal(mob,amount);
    if (effect!=-2) return false;
    int shooter = 0;
    for (const auto& peer:play_slots_snapshot_all()) {
        if (peer && !peer->closed && peer->dimension==dim &&
            std::memcmp(peer->uuid,shot->shooter.data(),shot->shooter.size())==0) {
            shooter=peer->entity_id;
            break;
        }
    }
    return fireball_tick::damage_mob({dim,wire,9,shooter,true},mob,23,amount,0.,{})>0;
}
