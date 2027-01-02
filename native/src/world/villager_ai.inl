// Runs in the regular mob tick. Expensive searches are bounded per world.
// Plugin code is deferred until the mob array is no longer being iterated.
namespace residents {
using namespace mc::mobs::villager;
namespace nav = mc::mobs::navigation;
namespace motion = mc::mobs::motion;

bool claimed(const MobWorld& world,const Profile& owner,Site where,bool home) {
    const auto owns = [&](const auto& row) {
        const auto& v=row.villager_data;
        return v && v->id!=owner.id && (home ? v->bed==where : v->station==where);
    };
    for (int i=0; i<world.count; ++i) if (owns(world.mobs[i])) return true;
    for (const auto& record:world.pending) if (owns(record.state)) return true;
    return false;
}

void find_sites(MobWorld& world,Mob& m,int slot,std::uint64_t tick) {
    auto& v=*m.villager_data;
    if (tick<v.next_search) return;
    const bool housing=!v.bed.assigned();
    const bool working=!m.growth_ticks && v.job!=nitwit && !v.station.assigned() && !v.candidate.assigned();
    if (!housing && !working) return;
    auto& budget=world.district;
    if (budget.scan_budget<=0 || slot>budget.first_slot) return;
    if (--budget.scan_budget==0 && slot>0) budget.next_slot=slot-1;
    v.next_search=tick + 30 + m.wire_id%11;
    const int mx=static_cast<int>(std::floor(m.x)), my=static_cast<int>(std::floor(m.y));
    const int mz=static_cast<int>(std::floor(m.z)), y0=(std::max)(-64,my-3), y1=(std::min)(319,my+3);
    constexpr int range=12;
    int d_job=range*range+1,d_home=d_job;
    // Read existing sections once, including the parts of adjacent chunks in
    // range. Never load a chunk or claim a bed missing its matching half.
    for (int cz=(mz-range)>>4; cz<=(mz+range)>>4; ++cz) {
        const int az=cz*16, z0=(std::max)(mz-range,az), z1=(std::min)(mz+range,az+15);
        for (int cx=(mx-range)>>4; cx<=(mx+range)>>4; ++cx) {
            if (!mc_store_chunk_is_loaded(world.store,cx,cz)) continue;
            const int ax=cx*16, x0=(std::max)(mx-range,ax), x1=(std::min)(mx+range,ax+15);
            for (int sy=(y0+64)>>4; sy<=(y1+64)>>4; ++sy) {
                const auto* cells=mc_store_section_ptr(world.store,cx,cz,sy);
                if (!cells) continue;
                const int bottom=sy*16-64;
                for (int y=(std::max)(y0,bottom); y<=(std::min)(y1,bottom+15); ++y) {
                    for (int z=z0; z<=z1; ++z) {
                        const auto* row=cells+((y-bottom)*16+z-az)*16;
                        for (int x=x0; x<=x1; ++x) {
                            const auto state=std::atomic_ref<const std::uint16_t>(row[x-ax])
                                .load(std::memory_order_relaxed);
                            if (!state) continue;
                            const auto code=classify(state);
                            if (!code) continue;
                            const int distance=(x-mx)*(x-mx)+(z-mz)*(z-mz)+(y-my)*(y-my);
                            const Site site{x,y,z};
                            if (working && distance<d_job && code<professions && (!v.job || v.job==code) &&
                                (site!=v.blocked || tick>=v.retry_blocked) && site.valid() &&
                                !claimed(world,v,site,false)) {
                                d_job=distance;
                                v.candidate=site;
                                v.candidate_job=code;
                                v.give_up=tick+180;
                            } else if (housing && distance<d_home && code>=bed_head && code<bed_head+4 &&
                                site.valid() && complete_bed(world,site,code) && !claimed(world,v,site,true)) {
                                d_home=distance;
                                v.bed=site;
                            }
                        }
                    }
                }
            }
        }
    }
}

bool reached(const MobWorld& world,const Mob& m,Site site) {
    return mc::combat::melee_in_reach(world.store,m.x,m.y,m.z,site.x+.5,site.y,site.z+.5,4.,1.62,1.01);
}

void idle(Mob& m,double x,double z) {
    m.route.cancel();
    if (std::abs(m.x-x)+std::abs(m.z-z)>.01)
        m.yaw=static_cast<float>(std::atan2(m.x-x,z-m.z)*180./3.141592653589793);
}

nav::Heading step(MobWorld& world,Mob& m,const mc_mob_player* players,int count,
                  std::uint64_t tick,std::int64_t time,nav::Budget& paths,int slot) {
    auto& v=*m.villager_data;
    // The saved day, not uptime, controls replenishment across restarts.
    const auto day=(std::max<std::int64_t>)(0,world.weather.world_day);
    if (v.work_day!=day) {
        if (v.work_day>=0) {
            if (v.restocks) v.revision=villager_revision();
            v.restocks=0;
            v.restock_after=0;
        }
        v.work_day=day;
    }
    if (v.trader) {
        for (int i=0; players && i<count; ++i) {
            if (players[i].entity_id!=v.trader) continue;
            idle(m,players[i].x,players[i].z);
            return {};
        }
        m.route.cancel();
        return {};
    }
    if (!world.writable) return {};
    if (v.bed.assigned() && ((tick+m.wire_id)%20u)==0) {
        const int code=at(world,v.bed);
        if (code>=0 && !complete_bed(world,v.bed,code)) v.bed={};
    }
    if (v.station.assigned()) {
        const int kind=at(world,v.station);
        if (kind>=0 && kind!=v.job) {
            if (v.xp || v.level>1) {
                // Traded villagers keep their profession and book. They can
                // use a different site of the same profession later.
                v.station={};
                v.next_search=0;
            } else {
                if (tick>=v.retry) {
                    world.district.tasks.push_back({m.wire_id,v.revision,0,v.station});
                    v.retry=tick+20;
                }
                m.route.cancel();
                return {};
            }
        }
    }
    const bool at_work=time>=2000 && time<9000;
    if (v.candidate.assigned() && (at(world,v.candidate)!=v.candidate_job ||
            (v.job && v.job!=v.candidate_job) || (at_work && tick>=v.give_up))) {
        if (at_work && tick>=v.give_up) {
            v.blocked=v.candidate;
            v.retry_blocked=tick+200;
        }
        v.candidate={};
        v.next_search=0;
    }
    if (!at_work && v.candidate.assigned()) v.give_up=tick+180;
    find_sites(world,m,slot,tick);
    Site goal;
    if (at_work && !m.growth_ticks && v.job!=nitwit) {
        goal=v.station.assigned() ? v.station : v.candidate;
        if (goal.assigned() && reached(world,m,goal)) {
            idle(m,goal.x+.5,goal.z+.5);
            if (v.station.assigned()) {
                if (v.book && v.restocks<2 && v.restock_after<=time && tick>=v.retry) {
                    world.district.tasks.push_back({m.wire_id,v.revision,-1,goal});
                    v.retry=tick+80;
                }
            } else if (claimed(world,v,goal,false)) {
                v.candidate={};
                v.next_search=tick+5;
            } else if (v.job) {
                v.station=goal;
                v.candidate={};
            } else if (tick>=v.retry) {
                world.district.tasks.push_back({m.wire_id,v.revision,v.candidate_job,goal});
                v.retry=tick+20;
            }
            return {};
        }
    }
    if (!goal.assigned() && v.bed.assigned()) goal=v.bed;
    if (!goal.assigned() || std::abs(m.x-goal.x)>32 || std::abs(m.z-goal.z)>32) {
        m.route.cancel();
        return {};
    }
    return nav::steer(world.store,motion::Size(*m.def,m.size_scale()),m,goal.x+.5,goal.y,goal.z+.5,
                      m.route,paths,m.wire_id,slot,true);
}

} // namespace residents
