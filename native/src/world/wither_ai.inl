// Inside mc::mobs. Queue plugin-visible actions, then resolve their wires
// again outside the dense mob loop to tolerate nested entity creation/removal.
namespace wither {
// The Wither ignores the skeletons and zombies tags plus phantoms
// and other withers. Never treat a boat or loose projectile as a victim.
bool allied(int id) {
    switch (id) {
        case 16: case 20: case 38: case 67: case 97: case 99:
        case 115: case 116: case 128: case 145: case 146: case 149:
        case 150: case 151: case 152: case 153: case 154: return true;
        default: return false;
    }
}

struct Aim {
    int id{};
    double x{},y{},z{},eye{},distance2{};
};

struct Search {
    MobWorld& world;
    const Mob& m;
    const mc_mob_player* players;
    int count;
    const TargetState* states;

    Aim candidate(int id,double x,double y,double z,double eye) const {
        const auto dx=x-m.x,dy=y-m.y,dz=z-m.z;
        return {id,x,y,z,eye,dx*dx+dy*dy+dz*dz};
    }
    Aim player(int i) const {
        if (states && !states[i].attackable) return {};
        const auto& p=players[i];
        return candidate(p.entity_id,p.x,p.y,p.z,states ? states[i].eye_height : 1.62);
    }
    Aim entity(const Mob& other) const {
        if (&other==&m || !other.active || !other.def || other.pending_spawn || other.health<=0 ||
            other.def->id==5 || allied(other.def->id)) return {};
        const auto* species=defaults(other.def->id);
        if (!species || species->range<0 || !loaded(world,other.x,other.z)) return {};
        return candidate(static_cast<int>(other.wire_id),other.x,other.y,other.z,
                         (std::min)(4.,other.size_scale()*other.def->height*.85));
    }
    Aim find(int id) const {
        if (id<=0) return {};
        const auto index=locate(static_cast<std::uint32_t>(id));
        if (index.world) return index.world==&world ? entity(world.mobs[index.index]) : Aim{};
        for (int i=0;i<count;++i) if (players[i].entity_id==id) return player(i);
        return {};
    }
    bool visible(const Aim& aim) const {
        return aim.id>0 && ghast::sight(world.store,m,aim.x,aim.y,aim.z,aim.eye,2.975);
    }
    Aim nearest(double radius,int skip=0) const {
        Aim best{};
        best.distance2=radius*radius;
        auto choose=[&](const Aim& value) {
            if (value.id>0 && value.id!=skip && value.distance2<best.distance2 && visible(value)) best=value;
        };
        for (int i=0;i<count;++i) choose(player(i));
        for (int i=0;i<world.count;++i) choose(entity(world.mobs[i]));
        return best;
    }
};

// Keep every axis of the airborne pursuit in the loaded collision volume.
// A charged (armored) wither descends into melee range of its primary victim.
void steer(MobWorld& world,Mob& m,const Aim& target) {
    double vx=m.vx*.91,vy=m.vy*.6,vz=m.vz*.91;
    if (target.id) {
        const double dx=target.x-m.x,dz=target.z-m.z,d2=dx*dx+dz*dz;
        if (m.y<target.y || (m.health>max_health/2 && m.y<target.y+5))
            vy=(std::max)(0.,vy)*.7+.18;
        else if (m.y>target.y+(m.health>max_health/2 ? 6. : 1.5))
            vy-=.12;
        if (d2>9.) {
            const double speed=.18/std::sqrt(d2);
            vx=.4*vx+dx*speed;
            vz=.4*vz+dz*speed;
        }
        if (d2>1.e-6) m.yaw=static_cast<float>(std::atan2(-dx,dz)*180./3.141592653589793);
    }
    if (std::abs(vx)+std::abs(vy)+std::abs(vz)<1.e-5) {
        m.vx=m.vy=m.vz=0.;
        return;
    }
    vx=std::clamp(vx,-.8,.8);
    vz=std::clamp(vz,-.8,.8);
    vy=std::clamp(vy,-.8,.8);
    if (m.y+vy<(world.dimension ? 0. : -64.) || m.y+vy>(world.dimension ? 252.5 : 316.5)) vy=0.;
    auto box=motion::Size(*m.def).body(m.x,m.y,m.z);
    const collision::Box area{box.x0+(std::min)(0.,vx),box.y0+(std::min)(0.,vy),box.z0+(std::min)(0.,vz),
                              box.x1+(std::max)(0.,vx),box.y1+(std::max)(0.,vy),box.z1+(std::max)(0.,vz)};
    const motion::Obstacles obstacles(world.store,area);
    vy=obstacles.advance<motion::Axis::y>(box,vy);
    obstacles.slide(box,vx,vz);
    m.x+=vx; m.y+=vy; m.z+=vz;
    m.vx=vx; m.vy=vy; m.vz=vz;
    m.on_ground=false;
}

void step(MobWorld& world,Mob& m,const mc_mob_player* players,int count,
          const TargetState* states,int difficulty) {
    auto& data=*m.boss;
    const int wire=static_cast<int>(m.wire_id);
    if (data.meta.ticks>0) {
        if (m.age_ticks%10==0 && m.health<max_health) world.wither_events.push_back({wire,Phase::starting});
        if (--data.meta.ticks==0) world.wither_events.push_back({wire,Phase::detonate});
        return;
    }
    if (m.age_ticks%20==0 && m.health<max_health)
        world.wither_events.push_back({wire,Phase::regenerate});
    if (data.destroy>0 && --data.destroy==0) world.wither_events.push_back({wire,Phase::break_blocks});
    auto& ids=data.meta.targets;
    const Search search{world,m,players,players ? count : 0,states};
    auto primary=search.find(ids[0]);
    const bool seen=search.visible(primary);
    if (seen) data.blind=0;
    if (!primary.id || primary.distance2>40.*40. || (!seen && ++data.blind>60)) {
        m.target_player=ids[0]=0;
        primary={};
    }
    if (data.search>0) --data.search;
    if (data.retaliation || (!primary.id && !data.search)) {
        auto preferred=search.find(data.retaliation);
        const bool retaliation=preferred.id && preferred.distance2<=40.*40.;
        data.retaliation=0;
        data.search=10;
        if (!retaliation && !primary.id) preferred=search.nearest(40.);
        if (preferred.id && preferred.id!=ids[0]) {
            Event request{wire,Phase::acquire,0,preferred.id,false,retaliation};
            request.revision=data.revision;
            world.wither_events.push_back(request);
        }
    }
    steer(world,m,primary);
    for (int head=0;head<3;++head) {
        if (data.delays[head]>0 && --data.delays[head]>0) continue;
        if (!head) {
            if (!primary.id || !seen || primary.distance2>400.) continue;
            data.delays[0]=20;
            world.wither_events.push_back({wire,Phase::fire,0,primary.id,rng_next(world)%1000==0});
            continue;
        }
        auto aim=search.find(ids[head]);
        if (!aim.id || aim.distance2>30.*30. || !search.visible(aim)) {
            // A rejected acquisition must not leak into the side heads.
            aim=primary.id && seen && primary.distance2<=400. ? primary : Aim{};
            ids[head]=aim.id;
        }
        if (aim.id) {
            world.wither_events.push_back({wire,Phase::fire,head,aim.id,false});
            data.idle[head]=0;
            data.delays[head]=40+static_cast<int>(rng_next(world)%20);
        } else {
            data.delays[head]=10+static_cast<int>(rng_next(world)%10);
            if (difficulty>=2 && count>0 && ++data.idle[head]>15) {
                auto offset=[&](double n) {return ((rng_next(world)%65536)/32768.-1.)*n;};
                world.wither_events.push_back({wire,Phase::fire,head,0,true,false,
                                               m.x+offset(10.),m.y+offset(5.),m.z+offset(10.)});
                data.idle[head]=0;
            }
        }
    }
}
} // namespace wither
