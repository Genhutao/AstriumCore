// This parser accepts only the server's own single-house starts. A vanilla
// village already contains its own residents and must never be repopulated
// by a prediction made solely from a seed.
namespace residents {
using namespace mc::mobs::villager;

inline constexpr int bed_head = 16;
inline constexpr int bed_foot = 24;
inline constexpr int taken = 32;
inline constexpr int dx[] = {0,1,0,-1};
inline constexpr int dz[] = {-1,0,1,0};

std::uint8_t classify(std::uint16_t state) {
    if (state == 0) return 0;
    static const auto table = [] {
        std::array<std::uint8_t,65536> result{};
        std::vector<int> jobs(mc_reg_block_count());
        for (std::size_t i=0;i<jobs.size();++i) {
            const char* raw = mc_reg_block_name(static_cast<std::uint32_t>(i));
            if (!raw) continue;
            std::string_view key(raw);
            if (key.starts_with("minecraft:")) key.remove_prefix(10);
            if (key.ends_with("_bed")) jobs[i] = bed_head;
            else if (key == "water_cauldron" || key == "lava_cauldron" || key == "powder_snow_cauldron") jobs[i] = 8;
            else for (int job=1; job<professions; ++job) {
                if (stations[job] && key == stations[job]) { jobs[i]=job; break; }
            }
        }
        const auto count = (std::min<std::uint32_t>)(mc_reg_state_count(),65536);
        for (std::uint32_t st=1; st<count; ++st) {
            const auto block = mc_reg_block_of_state_exact(st);
            if (block>=jobs.size() || !jobs[block]) continue;
            if (jobs[block]!=bed_head) { result[st]=static_cast<std::uint8_t>(jobs[block]); continue; }
            const char* keys[4]{}, *values[4]{};
            int code=0, face=-1;
            const auto n=mc_reg_state_props(st,keys,values,4);
            for (std::uint32_t i=0; i<n && i<4; ++i) {
                if (!keys[i] || !values[i]) continue;
                std::string_view key(keys[i]), value(values[i]);
                if (key=="part") code |= value=="head" ? bed_head : bed_foot;
                if (key=="occupied" && value=="true") code |= taken;
                if (key=="facing")
                    face = value=="north" ? 0 : value=="east" ? 1 : value=="south" ? 2 : 3;
            }
            if (face>=0) result[st]=static_cast<std::uint8_t>(code|face);
        }
        return result;
    }();
    return table[state];
}

int at(const MobWorld& world,Site pos) {
    if (!pos.assigned() || !mc_store_chunk_is_loaded(world.store,pos.x>>4,pos.z>>4)) return -1;
    return classify(static_cast<std::uint16_t>(mc_store_get(world.store,pos.x,pos.y,pos.z)));
}

bool complete_bed(const MobWorld& world,Site head,int code) {
    if (code < bed_head || code >= bed_head+4) return false;
    const int dir=code-bed_head;
    Site foot{head.x-dx[dir],head.y,head.z-dz[dir]};
    if (at(world,foot)!=bed_foot+dir) return false;
    return mc_reg_block_of_state_exact(mc_store_get(world.store,head.x,head.y,head.z)) ==
           mc_reg_block_of_state_exact(mc_store_get(world.store,foot.x,foot.y,foot.z));
}

bool house(const MobWorld& world, int cx, int cz, Site& entrance) {
    mc::chunkdata::Snapshot snapshot{};
    if (!mc::chunkdata::read(world.store,cx,cz,snapshot) || !snapshot.structures || snapshot.invalid_structures)
        return false;
    const auto& blob=*snapshot.structures;
    std::unique_ptr<mc_nbt_tag,decltype(&mc_nbt_free)> root(mc_nbt_parse(blob.data(),blob.size()),mc_nbt_free);
    auto* starts=mc_nbt_find(root.get(),mc::structures::kStarts);
    auto* start=mc_nbt_find(starts,"minecraft:village_plains");
    const char* id=mc_nbt_get_string(mc_nbt_find(start,"id"));
    if (!id || std::strcmp(id,"minecraft:village_plains")!=0 ||
            mc_nbt_get_int(mc_nbt_find(start,"ChunkX"),INT32_MAX)!=cx ||
            mc_nbt_get_int(mc_nbt_find(start,"ChunkZ"),INT32_MAX)!=cz) return false;
    auto* children=mc_nbt_find(start,"Children");
    if (mc_nbt_count(children)!=1) return false;
    auto* box=mc_nbt_find(mc_nbt_at(children,0),"BB");
    if (mc_nbt_type(box)!=MC_NBT_INT_ARRAY || mc_nbt_array_len(box)!=6) return false;
    const auto x=mc_nbt_array_at(box,3,0)-4, y=mc_nbt_array_at(box,4,0)-4, z=mc_nbt_array_at(box,2,0)+4;
    if (x<cx*16+4 || x>cx*16+11 || z<cz*16+4 || z>cz*16+11 || y<1 || y>315) return false;
    const auto* name=mc_reg_block_name(mc_reg_block_of_state_exact(mc_store_get(world.store,
            static_cast<int>(x),static_cast<int>(y-1),static_cast<int>(z))));
    if (!name || !std::string_view(name).ends_with("oak_planks")) return false;
    entrance={static_cast<int>(x),static_cast<int>(y),static_cast<int>(z)};
    return true;
}

void populate(MobWorld& world, int cx, int cz, std::uint64_t tick, mc::mobs::SpawnGate gate) {
    const auto key=std::pair{cx,cz};
    auto& houses=world.settlements.houses;
    const auto existing=houses.find(key);
    if ((existing!=houses.end() && existing->second==3) ||
            (existing==houses.end() && houses.size()>=max_sites)) return;
    auto& lookup=world.district.visited;
    const auto index=(static_cast<unsigned>(cx)*131u + static_cast<unsigned>(cz)*17u) % lookup.size();
    auto& memo=lookup[index];
    if (memo.expiry>tick && memo.x==cx && memo.z==cz) return;
    if (!mc_store_chunk_is_loaded(world.store,cx,cz)) return;
    Site home;
    if (!house(world,cx,cz,home)) { memo={tick+1200,cx,cz}; return; }
    // Two side aisles have one potential resident each. A cancellation uses
    // its slot, but a temporary full mob pool does not consume the claim.
    for (int index_in_house=0; index_in_house<2 && world.count<kTotalCap; ++index_in_house) {
        const auto mask=static_cast<std::uint8_t>(1u<<index_in_house);
        auto found=houses.find(key);
        if (found!=houses.end() && (found->second&mask)) continue;
        const int x=home.x+(index_in_house ? 1 : -1);
        Site head{x,home.y,home.z-1}, workstation{x,home.y,home.z+1};
        const bool furnished=complete_bed(world,head,at(world,head));
        const double y=home.y+(furnished ? .5625 : 0.);
        const mc::mobs::motion::Box body{x+.2,y,home.z+.2,x+.8,y+1.95,home.z+.8};
        if (!mc::mobs::motion::Obstacles(world.store,body).empty()) {
            memo={tick+200,cx,cz};
            continue;
        }
        const int wire=summon_impl(world,"villager",x+.5,y,home.z+.5,true);
        if (wire<=0) break;
        auto& child=*world.mobs[world.count-1].villager_data;
        if (furnished) child.bed=head;
        const int job=at(world,workstation);
        if (job>0 && job<professions) {
            child.job=static_cast<std::uint8_t>(job);
            child.station=workstation;
        }
        houses[key]|=mask;
        (void)authorize_spawn(world,wire,mc::mobs::Origin::village,gate);
    }
}

void discover(MobWorld& world,const mc_mob_player* players,int count,std::uint64_t tick,mc::mobs::SpawnGate gate) {
    if (!g_natural_spawning || !world.writable || world.dimension || !players || count<=0 ||
        world.count>=kTotalCap) return;
    constexpr int ox[]={0,1,0,-1,0,-1,1,1,-1},oz[]={0,0,1,0,-1,-1,-1,1,1};
    // Round-robin loaded chunks only. At most eight checks per tick even on
    // crowded servers, with a small direct-mapped cache of non-village starts.
    const int budget=(std::min)(8,count);
    for (int step=0;step<budget;++step) {
        auto cursor=world.district.cursor++;
        const auto& p=players[cursor%static_cast<unsigned>(count)];
        if (!(std::abs(p.x)<=30000000. && std::abs(p.z)<=30000000.)) continue;
        const auto offset=(cursor/static_cast<unsigned>(count))%9;
        populate(world,(static_cast<int>(std::floor(p.x))>>4)+ox[offset],
                       (static_cast<int>(std::floor(p.z))>>4)+oz[offset],tick,gate);
    }
}

} // namespace residents
