// Included inside mc::mobs. Lookups are repeated after callbacks because the
// entity pool may have compacted or the world may have changed underneath us.
namespace enderman {
namespace {
Mob* current(const MobLookup& found,const mc_mob_view& expected) {
    if (!found.world) return nullptr;
    auto& m=found.world->mobs[found.index];
    if (!m.active || m.pending_spawn || !m.def || m.def->id!=type || m.pool_slot<0 ||
        m.pool_slot!=expected.pool_slot || m.health<=0. || m.health!=expected.health ||
        m.x!=expected.x || m.y!=expected.y || m.z!=expected.z || !loaded(*found.world,m.x,m.z)) return nullptr;
    return &m;
}

void direct(MobWorld& world,Mob& m,int player,const std::uint8_t* uuid,bool universal=false) {
    if (!player || !uuid) return;
    if (std::all_of(uuid,uuid+16,[](auto b) { return b==0; })) return;
    if (universal) m.anger_target={};
    else std::copy_n(uuid,m.anger_target.size(),m.anger_target.begin());
    m.anger_ticks=400+20*static_cast<int>(rng_next(world)%20);
    m.target_player=player;
    m.focus={};
    m.focus.screaming=m.def->id==type;
    m.focus.target_age=m.age_ticks;
    m.route.cancel();
}

std::string_view name(std::uint32_t state) {
    if (!state) return "air";
    if (state>=mc_reg_state_count()) return {};
    const auto* key=mc_reg_block_name(mc_reg_block_of_state(state));
    return key ? std::string_view(key) : std::string_view{};
}

bool water(std::string_view key) {
    return key=="water" || key=="bubble_column" || key=="kelp" || key=="kelp_plant" ||
        key=="seagrass" || key=="tall_seagrass";
}

bool unsafe(std::string_view key) {
    return key.empty() || water(key) || key=="lava" || key=="magma_block" || key=="fire" ||
        key=="soul_fire" || key=="campfire" || key=="soul_campfire" || key=="powder_snow" ||
        key=="cactus" || key=="nether_portal" || key=="end_portal" || key=="end_gateway";
}

int cell(double v) noexcept { return static_cast<int>(std::floor(v)); }
int bottom(int dimension) { return dimension ? 0 : -64; }
int top(int dimension) { return dimension==1 ? 128 : dimension==2 ? 256 : 320; }

// Only walk downwards in an already loaded column. Empty sections are
// skipped without generating terrain or testing sixteen air cells.
bool floor_at(const MobWorld& world,Point& p) {
    const int x=cell(p.x),z=cell(p.z);
    int y=(std::min)(cell(p.y),top(world.dimension)-1);
    for (;y>=bottom(world.dimension);--y) {
        if (!mc_store_section_ptr(world.store,x>>4,z>>4,(y+64)>>4)) {
            y=(y>>4)*16;
            continue;
        }
        const auto state=mc_store_get(world.store,x,y,z);
        if (!state) continue;
        if (unsafe(name(state))) return false;
        const auto shape=collision::bounds(state,x,y,z);
        if (shape.empty()) continue;
        const auto surface=shape.surface(p.x-.01,p.z-.01,p.x+.01,p.z+.01,y+1.);
        if (!(surface>y)) return false;
        p.y=surface;
        return true;
    }
    return false;
}

bool safe(const MobWorld& world,const Mob& m,Point p) {
    if (!(std::abs(p.x)<29999984. && std::abs(p.z)<29999984. && p.y>bottom(world.dimension) &&
          p.y+m.def->height<=top(world.dimension))) return false;
    const auto body=motion::Size(*m.def).body(p.x,p.y,p.z);
    const int floor=cell(p.y-1.e-6);
    for (int x=cell(body.x0);x<=cell(body.x1);++x)
        for (int z=cell(body.z0);z<=cell(body.z1);++z) {
            if (!mc_store_chunk_is_loaded(world.store,x>>4,z>>4)) return false;
            for (int y=floor;y<=cell(body.y1);++y) {
                const auto state=mc_store_get(world.store,x,y,z);
                if (state && unsafe(name(state))) return false;
            }
        }
    const int x=cell(p.x),z=cell(p.z);
    const auto shape=collision::bounds(mc_store_get(world.store,x,floor,z),x,floor,z);
    if (shape.empty() || !(std::abs(shape.surface(p.x-.01,p.z-.01,p.x+.01,p.z+.01,p.y+1.e-6)-p.y)<1.e-6))
        return false;
    return motion::Obstacles(world.store,body).empty();
}

bool soaked(const MobWorld& world,const Mob& m) {
    const int x=cell(m.x),z=cell(m.z);
    for (int y=cell(m.y);y<=cell(m.y+2.9);++y)
        if (water(name(mc_store_get(world.store,x,y,z)))) return true;
    return world.dimension==0 && world.weather.rain &&
           world.weather.rain(world.store,x,cell(m.y+eye),z);
}

bool daylight(const MobWorld& world,const Mob& m) {
    return world.dimension==0 && world.weather.darkening<4 && world.weather.open &&
        world.weather.open(world.store,cell(m.x),cell(m.y),cell(m.z));
}
} // namespace

void retaliate(MobWorld& world,Mob& m,int player,const std::uint8_t* uuid) {
    if (!m.def || (m.def->id!=type && m.def->id!=piglin) || !player || !uuid) return;
    const bool universal=mc::rules::enabled(mc::rules::Id::UniversalAnger);
    direct(world,m,player,uuid,universal);
    if (m.def->id!=piglin || !m.anger_ticks) return;
    // A nearby group reacts to the actual aggressor, never the nearest
    // uninvolved visitor. Do not replace another active fight.
    for (int i=0;i<world.count;++i) {
        auto& other=world.mobs[i];
        if (!other.active || other.pending_spawn || !other.def || other.def->id!=piglin ||
            other.anger_ticks || other.health<=0. || !loaded(world,other.x,other.z)) continue;
        const double dx=m.x-other.x,dz=m.z-other.z;
        if (std::abs(m.y-other.y)<=10. && dx*dx+dz*dz<=35.*35.) direct(world,other,player,uuid,universal);
    }
}

int take_requests(int dimension,Request* out,int limit) {
    if (!valid_dimension(dimension) || !out || limit<=0) return 0;
    auto& requests=worlds[dimension].attention;
    const int n=(std::min)(limit,static_cast<int>(requests.size()));
    std::copy_n(requests.begin(),n,out);
    requests.clear();
    return n;
}

bool accept(const mc_mob_view& expected,int candidate,int target,const std::uint8_t* uuid) {
    const auto found=locate(expected.wire_id);
    auto* m=current(found,expected);
    if (!m || m->anger_ticks || candidate<=0 || m->focus.candidate!=candidate ||
        m->focus.ticks<attention || !target || !uuid) return false;
    direct(*found.world,*m,target,uuid);
    if (!m->anger_ticks) return false;
    m->focus.stared=true;
    return true;
}

void forgive(int dimension,const std::uint8_t* uuid) {
    if (!valid_dimension(dimension) || !uuid || !mc::rules::enabled(mc::rules::Id::ForgiveDeadPlayers)) return;
    auto& world=worlds[dimension];
    for (int i=0;i<world.count;++i) {
        auto& m=world.mobs[i];
        if (!m.active || !m.anger_ticks || !std::equal(m.anger_target.begin(),m.anger_target.end(),uuid)) continue;
        m.anger_ticks=0;
        m.anger_target={};
        m.target_player=0;
        m.focus={};
        m.route.cancel();
    }
}

bool pose(int wire,int op,bool value) {
    const auto found=locate(static_cast<std::uint32_t>(wire));
    if (!found.world) return false;
    auto& m=found.world->mobs[found.index];
    if (!m.active || m.pending_spawn || !m.def || m.def->id!=type || m.health<=0.) return false;
    if (op==0) m.focus.screaming=value;
    else if (op==1) m.focus.stared=value;
    else return false;
    return true;
}

bool wet(const mc_mob_view& expected) {
    const auto found=locate(expected.wire_id);
    const auto* m=current(found,expected);
    return m && soaked(*found.world,*m);
}

bool in_daylight(const mc_mob_view& expected) {
    const auto found=locate(expected.wire_id);
    const auto* m=current(found,expected);
    return m && !m->anger_ticks && daylight(*found.world,*m);
}

bool choose(const mc_mob_view& expected,Reason reason,const Point* target,Point& out) {
    const auto found=locate(expected.wire_id);
    const auto* m=current(found,expected);
    if (!m) return false;
    auto& world=*found.world;
    Point center{m->x,m->y,m->z};
    if (target) {
        const double dx=target->x-m->x,dy=target->y-(m->y+1.45),dz=target->z-m->z;
        const double distance=std::sqrt(dx*dx+dy*dy+dz*dz);
        if (!(distance>1.e-6)) return false;
        const double step=(std::min)(16.,distance)/distance;
        center={center.x+dx*step,center.y+dy*step,center.z+dz*step};
    }
    const int attempts=reason==Reason::projectile ? 64 : 16;
    for (int i=0;i<attempts;++i) {
        const double span=target ? 8. : 64.;
        const int height=target ? 16 : 64;
        Point p{center.x+(rng_unit(world)-.5)*span,
                center.y+static_cast<int>(rng_next(world)%height)-height/2,
                center.z+(rng_unit(world)-.5)*span};
        if (std::abs(p.x)>=29999984. || std::abs(p.z)>=29999984. ||
            !loaded(world,p.x,p.z) || !floor_at(world,p) || !safe(world,*m,p)) continue;
        if (std::abs(p.x-m->x)<.5 && std::abs(p.z-m->z)<.5 && std::abs(p.y-m->y)<.5) continue;
        out=p;
        return true;
    }
    return false;
}

bool move(const mc_mob_view& expected,Point p) {
    const auto found=locate(expected.wire_id);
    auto* m=current(found,expected);
    if (!m || !safe(*found.world,*m,p)) return false;
    m->x=p.x; m->y=p.y; m->z=p.z;
    m->vx=m->vy=m->vz=0.;
    m->on_ground=true;
    m->route.cancel();
    m->wander_ticks=0;
    m->focus.distant=0;
    m->focus.teleport_delay=10;
    pool_write_position(m->pool_slot,p.x,p.y,p.z);
    return true;
}
} // namespace enderman
