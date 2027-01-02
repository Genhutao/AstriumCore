// Included in namespace mc::mobs. The world loop owns all spawn decisions.
// No pointers to dense rows may survive authorize_spawn: listeners can kill,
// summon or veto and compact the array.
int trial_offspring(int dimension, int limit, double x, double y, double z, double width, double height,
                    float yaw, float pitch, SpawnGate gate) {
    if (!valid_dimension(dimension) || !(std::fabs(x) <= 30000000 && std::fabs(z) <= 30000000 &&
            std::fabs(y) <= 4096 && width > 0 && width <= 128 && height > 0 && height <= 128) ||
            !std::isfinite(yaw) || !std::isfinite(pitch) || limit < -1) return 0;
    auto& world = worlds[dimension];
    if (!world.store && dimension) world.store = mc_store_dimension_store(dimension);
    if (!world.writable || !loaded(world,x,z)) return 0;
    const bool silverfish = limit == -1;
    int count = 0;
    if (silverfish) {
        const auto roll = rng_unit(world);
        count = trials::infested_count(roll,rng_next(world));
        y += .5 * height;
    } else {
        int nearby = 0;
        if (limit > 0) {
            const double r = width * .5 + 2.;
            const collision::Box region{x-r,y-2.,z-r,x+r,y+height+2.,z+r};
            for (int i=0; i<world.count && nearby<limit; ++i) {
                const Mob& other = world.mobs[i];
                if (!other.active || !other.def || other.def->id != trials::slime || !(other.health > 0)) continue;
                const auto body = motion::Size(*other.def).body(other.x,other.y,other.z);
                if (motion::intersects(region,body)) ++nearby;
            }
        }
        count = trials::slime_count(limit,nearby);
        y += .5;
    }
    int published = 0;
    for (int i=0; i<count && loaded(world,x,z); ++i) {
        int wire = summon_impl(world,silverfish ? "silverfish" : "slime",x,y,z,true,false,!silverfish);
        if (wire <= 0) break;
        {
            auto& child = world.mobs[world.count - 1];
            child.yaw = static_cast<float>(360. * rng_unit(world));
            if (silverfish) {
                auto velocity = trials::silverfish_velocity(yaw,pitch,rng_unit(world));
                child.vx = velocity.x;
                child.vy = velocity.y;
                child.vz = velocity.z;
            }
        }
        if (authorize_spawn(world,wire,Origin::potion,gate) > 0) ++published;
    }
    return published;
}

void trial_infest(int dimension, const mc_mob_view& victim, SpawnGate gate) {
    const auto* def = mc_mobs_type_by_id(victim.net_type);
    if (!def || victim.net_type == trials::silverfish) return;
    const double scale = size_scale(victim);
    (void)trial_offspring(dimension,-1,victim.x,victim.y,victim.z,def->width*scale,def->height*scale,
                          victim.yaw,victim.pitch,gate);
}
