// Included in mobs.cpp. Keep candidate sampling on the host tick and never
// load an absent chunk, issue tickets or turn a missing light sample into zero.
namespace land_spawn {
namespace rules=mc::spawning;
using mc::spawning::index::Biome;
using mc::spawning::index::Entry;

const Biome* biome(const MobWorld& world,int x,int y,int z) {
    const int id=mc::sky::biome_at(world.store,x,y,z,world.weather.biome_salt);
    const char* key=mc_worldgen_biome_key(id);
    return key ? rules::resolve(id,key) : nullptr;
}

// Search close to the player in both directions. A high roof above a dark
// room must not hide the cave floor from the ordinary surface pass.
bool floor_near(mc_chunk_store* store,int x,int z,int center,int& feet) {
    for (int i=0;i<=64;++i) {
        const int y=center+(i%2 ? -(i+1)/2 : i/2);
        if (y< -63 || y>318) continue;
        const auto support=rules::profile(mc_store_get(store,x,y-1,z)).support;
        if (!support || !(support & rules::profile(mc_store_get(store,x,y,z)).clear &
                          rules::profile(mc_store_get(store,x,y+1,z)).clear)) continue;
        feet=y;
        return true;
    }
    return false;
}

struct Site {
    int x,y,z;
    const Biome* region{};
    std::uint64_t support{},pasture{};
    int light{-1};
};

struct Attempt {
    MobWorld& world;
    const mc_mob_player* players;
    int count;
    int& light_budget;

    bool inspect(Site& at) const {
        const int x=at.x,y=at.y,z=at.z;
        if (y< -63 || y>318 || !rules::outside_players(players,count,x,y,z)) return false;
        const auto& home=world.weather.spawn;
        const double dx=double(x)-home[0],dy=y-home[1]-.5,dz=double(z)-home[2];
        if (dx*dx+dy*dy+dz*dz<24.*24.) return false;
        auto* store=world.store;
        const auto ground=rules::profile(mc_store_get(store,x,y-1,z));
        at.support=ground.support & rules::profile(mc_store_get(store,x,y,z)).clear &
                                   rules::profile(mc_store_get(store,x,y+1,z)).clear;
        if (!at.support) return false;
        at.pasture=ground.pasture;
        at.region=biome(world,x,y,z);
        const auto& sky=world.weather;
        if (!at.region || (!at.region->monsters.total && !at.region->creatures.total) || !sky.light) return false;
        // Avoid building or probing a chunk light volume for exposed daytime
        // sites. Use this lower bound only for the spawn predicates below.
        at.light=rules::daylight_decides(sky.darkening,sky.storm) && sky.open && sky.open(store,x,y,z)
            ? 15 : sky.light(store,x,y,z,light_budget);
        return at.light>=0;
    }

    bool accepts(const Site& at,const Entry& entry,bool hostile) const {
        const auto mask=1ULL<<entry.species;
        if (!(at.support&mask)) return false;
        const std::string_view type=rules::index::names[entry.species];
        const auto& sky=world.weather;
        const int light=rules::brightness(at.light,sky.darkening);
        auto* store=world.store;
        const int x=at.x,y=at.y,z=at.z;
        if (!hostile) {
            // Aquatic, lava and structure-controlled spawns have their own sites.
            if (!(at.pasture&mask) || light<=8 || type=="strider") return false;
            if (type=="turtle" && y>=67) return false;
            if (type=="polar_bear" && at.region->key.find("ocean")==std::string_view::npos) {
                const auto state=mc_store_get(store,x,y-1,z);
                const auto* key=mc_reg_block_name(mc_reg_block_of_state(state));
                if (!key || std::string_view(key)!="grass_block") return false;
            }
            return true;
        }
        if (!mc::rules::enabled(mc::rules::Id::SpawnMonsters) ||
            type=="drowned" || type=="ocelot" || type=="zombie_horse") return false;
        if (type=="slime") {
            if (y<40) return rng_next(world)%10u==0 &&
                rules::slime_chunk(mc_store_worldgen_seed(store),x>>4,z>>4);
            return y>50 && y<70 && (at.region->key=="minecraft:swamp" ||
                   at.region->key=="minecraft:mangrove_swamp") && rng_unit(world)<.5 &&
                   rng_unit(world)<rules::moon(sky.world_day) && light<=static_cast<int>(rng_next(world)%8u);
        }
        if ((type=="husk" || type=="stray") && !(sky.open && sky.open(store,x,y,z))) return false;
        const auto roll=rng_next(world);
        return rules::dark(at.light,sky.darkening,sky.storm,
                           static_cast<unsigned>(roll&31u),static_cast<unsigned>((roll>>5)&7u));
    }

    // Do not hold mob pointers across a plugin callback. Per-player caps and
    // global capacity are checked again before every subsequent member.
    int pack(Site at,const Entry& entry,bool hostile,int cap,mc::mobs::SpawnGate gate) const {
        const auto* type=rules::index::names[entry.species];
        const auto* def=mc_mob_type_find(type);
        if (!def || !accepts(at,entry,hostile) || !natural_space(world,world.store,*def,at.x,at.y,at.z)) return -1;
        const int length=(std::min)(cap,entry.low+static_cast<int>(rng_next(world)%(entry.high-entry.low+1u)));
        const auto* region=at.region;
        int accepted=0;
        for (int i=0;i<length && world.count<kTotalCap && g_natural_spawning;++i) {
            if (i) {
                const auto offset=[&] {
                    const int a=static_cast<int>(rng_next(world)%6u);
                    return a-static_cast<int>(rng_next(world)%6u);
                };
                at.x+=offset();
                at.z+=offset();
                if (!mc_store_chunk_is_loaded(world.store,at.x>>4,at.z>>4) ||
                    !inspect(at) || at.region!=region || !accepts(at,entry,hostile) ||
                    !natural_space(world,world.store,*def,at.x,at.y,at.z)) continue;
            }
            const int wire=summon_impl(world,type,at.x+.5,at.y,at.z+.5,true);
            if (wire<=0 || authorize_spawn(world,wire,mc::mobs::Origin::natural,gate)<=0) break;
            ++accepted;
        }
        return accepted;
    }
};

int spawn(MobWorld& world,const mc_mob_player& player,const mc_mob_player* players,int count,
          int hostile_left,int passive_left,int& light_budget,mc::mobs::SpawnGate gate) {
    if (!mc::rules::enabled(mc::rules::Id::SpawnMonsters)) hostile_left=0;
    if ((hostile_left<=0 && passive_left<=0) || !world.writable ||
        !(std::abs(player.x)<30000000 && std::abs(player.z)<30000000 && std::abs(player.y)<30000000)) return 0;
    const Attempt attempt{world,players,count,light_budget};
    const int center=std::clamp(static_cast<int>(std::floor(player.y)),-63,318);
    for (int n=0;n<8;++n) {
        const auto angle=rng_unit(world)*6.283185307179586;
        const auto range=24.+rng_unit(world)*16.;
        Site at{static_cast<int>(std::floor(player.x+std::cos(angle)*range)),0,
                static_cast<int>(std::floor(player.z+std::sin(angle)*range))};
        if (!mc_store_chunk_is_loaded(world.store,at.x>>4,at.z>>4)) continue;
        if ((n&1) ? !find_surface(world.store,at.x,at.z,&at.y) :
                    !floor_near(world.store,at.x,at.z,center,at.y)) continue;
        if (std::abs(at.y-player.y)>120. || !attempt.inspect(at)) continue;
        const bool bright=rules::brightness(at.light,world.weather.darkening)>8;
        const bool hostile=!bright || passive_left<=0 || !at.pasture || !at.region->creatures.total;
        const auto pool=hostile ? at.region->monsters : at.region->creatures;
        const int room=hostile ? hostile_left : passive_left;
        if (!pool.total || room<=0) continue;
        const auto* kind=rules::choose(pool,static_cast<unsigned>(rng_next(world)%pool.total));
        if (!kind) continue;
        const int result=attempt.pack(at,*kind,hostile,room,gate);
        if (result>=0) return result; // a veto consumes this cycle
    }
    return 0;
}

} // namespace land_spawn
