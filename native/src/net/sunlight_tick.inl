// Overworld daylight uses the same weather strengths as block-light queries.
// Dispatch outside the mob simulation so listener edits never invalidate an
// iterator into a live mob row. Reacquire the identity after any callback.
namespace sunlight {

bool in_rain(mc_chunk_store* store, int x, int y, int z) {
    return published_weather.raining() && store && mc_store_dimension(store)==0 &&
           mc::sky::raining_at(store,x,y,z,mc_chunk_height_flags(),biome_zoom_salt());
}

bool exposed(mc_chunk_store* store, const mc_mob_view& mob) {
    const auto* def=mc_mobs_type_by_id(mob.net_type);
    if (!def || !(mob.flags & MC_MOB_FLAG_SUN_SENSITIVE) || !(mob.health>0.) ||
        mob.pool_slot<0 || mob.pool_slot>=MC_COMBAT_CAPACITY ||
        fireball_tick::fire_immune(mob.net_type)) return false;
    const int x=static_cast<int>(std::floor(mob.x)),z=static_cast<int>(std::floor(mob.z));
    const int feet=static_cast<int>(std::floor(mob.y));
    const int eye=static_cast<int>(std::floor(mob.y+mc::combat::mob_eye_height(*def)*
                                             mc::mobs::size_scale(mob)));
    if (!mc_light_exposed(store,x,eye,z,nullptr) || in_rain(store,x,eye,z)) return false;
    for (int y=feet;y<=eye;++y) {
        const auto name=survival_block_name(mc_store_get(store,x,y,z));
        if (survival_is_water(name) || name=="powder_snow" || name=="kelp" ||
            name=="kelp_plant" || name=="seagrass" || name=="tall_seagrass") return false;
    }
    return true;
}

bool apply(const mc_worldtime& clock, mc_chunk_store* store,
           std::span<const mc_mob_view> mobs, std::uint64_t now) {
    if (mobs.empty() || !mc::sky::monsters_burn(clock.day_time)) return false;
    static thread_local std::mt19937 engine(std::random_device{}());
    const int darken=world_sky_darken(clock);
    bool dispatched=false;
    for (const auto& mob:mobs) {
        if (!(mob.flags & MC_MOB_FLAG_SUN_SENSITIVE) ||
            !mc::sky::exposed_roll(darken,std::generate_canonical<float,24>(engine)) ||
            !exposed(store,mob)) continue;
        const auto current=[&] {
            int dim=-1;
            mc_mob_view live{};
            return mc::mobs::lookup(mob.wire_id,dim,live) && dim==0 &&
                   live.pool_slot==mob.pool_slot && live.net_type==mob.net_type &&
                   live.x==mob.x && live.y==mob.y && live.z==mob.z &&
                   mc::sky::monsters_burn(clock.day_time) && exposed(store,live);
        };
        if (dispatched && !current()) continue;
        auto& until=mcchajian::bridge::hot::combat_state()->slots[mob.pool_slot].fire_until_tick;
        const auto before=until;
        int duration=160;
        HostActionCall call;
        if (call.env && call.jni.mob_sunlight) {
            dispatched=true;
            duration=call.env->CallStaticIntMethod(call.jni.bootstrap_cls,call.jni.mob_sunlight,
                0,static_cast<int>(mob.wire_id),static_cast<int>(engine()&1u));
            if (call.failed("networkMobSunlight") || duration<=0 || duration>1000000 ||
                !current() || until!=before) continue;
        }
        if (mc::mobs::head_item(mob.wire_id)) continue;
        until=(std::max)(until,now+static_cast<std::uint64_t>(duration));
    }
    return dispatched;
}

} // namespace sunlight
