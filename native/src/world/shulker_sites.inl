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

void discover(MobWorld& world, const mc_mob_player* players, int count, std::uint64_t tick, mc::mobs::SpawnGate gate) {
    auto& mask=world.arena.city_sites;
    auto& scan=world.city;
    if (!world.writable || mask==all_sites || count<=0 || !players || tick<scan.retry ||
        world.count>=kTotalCap) return;
    if (!scan.identified) {
        if (!loaded(world,104.,104.)) return;
        if (!identify(world,scan)) {
            scan.retry=tick+200;
            return;
        }
        scan.identified=true;
    }
    if (!(scan.eligible & ~mask)) return;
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

void tick_shell(MobWorld& world, Mob& mob, const mc_mob_player* players, int count,
                const mc::mobs::TargetState* targets, bool peaceful) {
    mob.vx=mob.vy=mob.vz=0;
    mob.on_ground=true;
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
