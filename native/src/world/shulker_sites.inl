// Included by mobs.cpp after authorize_spawn. Only an actual generated
// End-city start may acquire a ledger: a player-built purpur wall is not one.
namespace city_residents {
using namespace mc::mobs::shulker;

bool identify(MobWorld& world, Scan& scan) {
    mc::chunkdata::Snapshot snapshot{};
    if (!mc::chunkdata::read(world.store,6,6,snapshot) || snapshot.invalid_structures ||
        !snapshot.structures) return false;
    const auto& blob=*snapshot.structures;
    std::unique_ptr<mc_nbt_tag,decltype(&mc_nbt_free)> root(mc_nbt_parse(blob.data(),blob.size()),mc_nbt_free);
    auto* start=mc_nbt_find(mc_nbt_find(root.get(),mc::structures::kStarts),"minecraft:end_city");
    const char* id=mc_nbt_get_string(mc_nbt_find(start,"id"));
    if (!id || std::strcmp(id,"minecraft:end_city") || mc_nbt_get_int(mc_nbt_find(start,"ChunkX"),-1)!=6 ||
        mc_nbt_get_int(mc_nbt_find(start,"ChunkZ"),-1)!=6) return false;
    auto* children=mc_nbt_find(start,"Children");
    const auto count=mc_nbt_count(children);
    if (count<1 || count>2) return false;
    std::uint16_t eligible=0;
    for (std::size_t i=0;i<count;++i) {
        const auto* bounds=mc_nbt_find(mc_nbt_at(children,i),"BB");
        if (mc_nbt_type(bounds)!=MC_NBT_INT_ARRAY || mc_nbt_array_len(bounds)!=6) continue;
        auto matches=[&](const std::array<int,6>& expected) {
            for (int k=0;k<6;++k)
                if (mc_nbt_array_at(bounds,k,INT32_MIN)!=expected[static_cast<std::size_t>(k)]) return false;
            return true;
        };
        if (matches({102,63,102,106,85,106})) eligible |= tower;
        if (matches({116,58,97,124,72,111})) eligible |= ship;
    }
    if (!(eligible & tower)) return false;
    scan.eligible=eligible;
    return true;
}

bool room(const MobWorld& world, Site p) {
    const mc::mobs::motion::Box box{p.x+.001,p.y+.001,p.z+.001,p.x+.999,p.y+1.999,p.z+.999};
    return mc::mobs::motion::Obstacles(world.store,box).empty();
}

bool occupied(const MobWorld& world, Site p, const mc_mob_player* players, int count, int except=-1) {
    for (int j=0;players && j<count;++j)
        if (std::abs(players[j].x-(p.x+.5))<.8 && std::abs(players[j].z-(p.z+.5))<.8 &&
            players[j].y+1.8>p.y && players[j].y<p.y+1.) return true;
    for (int j=0;j<world.count;++j) {
        const auto& other=world.mobs[j];
        if (j==except || !other.active || !other.def) continue;
        const double radial=.5+other.def->width*.5;
        if (std::abs(other.x-(p.x+.5))<radial && std::abs(other.z-(p.z+.5))<radial &&
            other.y+other.def->height>p.y && other.y<p.y+1.) return true;
    }
    return false;
}

bool ready(MobWorld& world, std::uint64_t tick) {
    auto& scan=world.city;
    if (scan.identified) return true;
    if (tick<scan.retry || !loaded(world,104.,104.)) return false;
    if (!identify(world,scan)) {
        scan.retry=tick+200;
        return false;
    }
    scan.identified=true;
    return true;
}

// A hanging entity is part of the structure even when natural monsters are
// disabled. Never award an elytra for a player-built cabin or alter a changed
// room in an old save. A processed site is final, including a skipped one.
void discover_frame(MobWorld& world, std::uint64_t tick) {
    using Frame=mc::mobs::end::ShipFrame;
    auto& display=world.arena.ship_frame;
    if (display.stage!=Frame::Unknown || !world.writable || !loaded(world,Frame::x,Frame::z) ||
        !ready(world,tick) || !(world.city.eligible & ship)) return;
    const auto purpur=[&](int y,int z) {
        const auto* name=mc_reg_block_name(mc_reg_block_of_state_exact(mc_store_get(world.store,Frame::x,y,z)));
        return name && (std::string_view(name)=="purpur_block" || std::string_view(name)=="minecraft:purpur_block");
    };
    display.stage=purpur(Frame::y,Frame::z+1) && purpur(Frame::y-2,Frame::z) &&
        !mc_store_get(world.store,Frame::x,Frame::y,Frame::z) ? Frame::Mounted : Frame::Gone;
}

void discover(MobWorld& world, const mc_mob_player* players, int count, std::uint64_t tick, mc::mobs::SpawnGate gate) {
    auto& mask=world.arena.city_sites;
    auto& scan=world.city;
    if (!world.writable || mask==all_sites || count<=0 || !players || tick<scan.retry ||
        world.count>=kTotalCap) return;
    if (!ready(world,tick) || !(scan.eligible & ~mask)) return;
    scan.retry=tick+20;
    for (std::size_t i=0; i<sites.size() && world.count<kTotalCap; ++i) {
        const auto bit=static_cast<std::uint16_t>(1u<<i);
        if ((mask & bit) || !(scan.eligible & bit)) continue;
        const auto p=sites[i];
        if (!loaded(world,p.x,p.z)) continue;
        const auto floor=mc_reg_block_name(mc_reg_block_of_state_exact(mc_store_get(world.store,p.x,p.y-1,p.z)));
        if (!floor || !std::string_view(floor).ends_with("purpur_block") || !room(world,p)) {
            // Once modified, an old room cannot become a renewable spawner.
            mask |= bit;
            continue;
        }
        if (occupied(world,p,players,count)) continue;
        const int wire=summon_impl(world,"shulker",p.x+.5,p.y,p.z+.5,true);
        if (wire<=0) return; // pool pressure retries, plugin vetoes do not
        mask |= bit;
        (void)authorize_spawn(world,wire,mc::mobs::Origin::end_city,gate);
    }
}

// Resident shulkers occupy a block face. Restrict retries to the current
// loaded neighbourhood. In particular, seeking a new anchor must never
// generate terrain or leave a suspended entity firing into the old room.
Site cell(const Mob& mob) {
    return {static_cast<int>(std::floor(mob.x)),static_cast<int>(std::floor(mob.y)),
            static_cast<int>(std::floor(mob.z))};
}

bool supported(const MobWorld& world,Site p) {
    if (p.x<=-30000000 || p.x>=30000000 || p.z<=-30000000 || p.z>=30000000 ||
        p.y<=(world.dimension ? 0 : -64) || p.y>=(world.dimension ? 255 : 319) ||
        !loaded(world,p.x,p.z)) return false;
    const auto state=mc_store_get(world.store,p.x,p.y-1,p.z);
    return mc::collision::bounds(state,p.x,p.y-1,p.z).each([&](const auto& b) {
        return b.y1==p.y && b.x0<=p.x && b.z0<=p.z && b.x1>=p.x+1 && b.z1>=p.z+1;
    });
}

bool clear_anchor(const MobWorld& world,Site p) {
    return supported(world,p) && !mc_store_get(world.store,p.x,p.y,p.z) &&
        !mc_store_get(world.store,p.x,p.y+1,p.z) && room(world,p);
}

bool destination(const MobWorld& world, Site start, Site point, const mc_mob_player* players,
                 int count, int except) {
    const auto dx=static_cast<std::int64_t>(start.x)-point.x;
    const auto dy=static_cast<std::int64_t>(start.y)-point.y;
    const auto dz=static_cast<std::int64_t>(start.z)-point.z;
    return (dx || dy || dz) && std::abs(dx)<=8 && std::abs(dy)<=8 && std::abs(dz)<=8 &&
        clear_anchor(world,point) && !occupied(world,point,players,count,except);
}

bool choose(MobWorld& world, Site start, Site& point, const mc_mob_player* players,
            int count, int except) {
    // Prefer the adjacent floor when the support was dug out. A bounded
    // search also lets a resident escape a hole in a hollow tower.
    constexpr Site offsets[]{{0,0,-1},{1,0,0},{0,0,1},{-1,0,0}};
    const auto begin=static_cast<unsigned>(rng_next(world))&3;
    for (int i=0;i<4;++i) {
        const auto delta=offsets[(begin+i)&3];
        point={start.x+delta.x,start.y,start.z+delta.z};
        if (destination(world,start,point,players,count,except)) return true;
    }
    for (int i=0;i<5;++i) {
        const auto offset=[&](){return static_cast<int>(rng_next(world)%17u)-8;};
        point={start.x+offset(),start.y+offset(),start.z+offset()};
        if (destination(world,start,point,players,count,except)) return true;
    }
    return false;
}

void tick_shell(MobWorld& world, Mob& mob, const mc_mob_player* players, int count,
                const mc::mobs::TargetState* targets, bool peaceful) {
    mob.vx=mob.vy=mob.vz=0;
    if (mob.age_ticks==1 || mob.age_ticks%5==0) {
        mob.shell.detached=!clear_anchor(world,cell(mob));
        if (mob.shell.detached) world.unanchored.push_back(mob.wire_id);
    }
    mob.on_ground=!mob.shell.detached;
    if (mob.shell.detached) {
        mob.target_player=0;
        mob.shell.advance(0,mob.attack_cooldown);
        return;
    }
    int target=0;
    double nearest=range_sq;
    for (int i=0; !peaceful && players && i<count; ++i) {
        if (targets && !targets[i].attackable) continue;
        const auto& p=players[i];
        const double dx=p.x-mob.x, dy=p.y-mob.y, dz=p.z-mob.z;
        const double distance=dx*dx+dy*dy+dz*dz;
        if (distance>=nearest || !mc::mobs::ghast::sight(world.store,mob,p.x,p.y,p.z,
                      targets ? targets[i].eye_height : 1.62,.5)) continue;
        nearest=distance;
        target=p.entity_id;
        mob.yaw=static_cast<float>(std::atan2(-dx,dz)*57.29577951308232);
    }
    mob.target_player=target;
    if (mob.shell.advance(target,mob.attack_cooldown)) {
        mob.attack_cooldown=Attack::recovery(static_cast<std::uint32_t>(rng_next(world)));
        world.attacks.push_back({mob.wire_id,mob.pool_slot,target,0.,mob.x,mob.y,mob.z});
    }
}
} // namespace city_residents
