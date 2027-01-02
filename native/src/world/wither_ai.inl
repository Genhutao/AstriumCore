// Inside mc::mobs. Queue plugin-visible actions, then resolve their wires
// again outside the dense mob loop to tolerate nested entity creation/removal.
namespace wither {
void step(MobWorld& world,Mob& m,const mc_mob_player*,int,const TargetState*,int) {
    auto& data=*m.boss;
    const int wire=static_cast<int>(m.wire_id);
    if (data.meta.ticks>0) {
        if (m.age_ticks%10==0 && m.health<max_health) world.wither_events.push_back({wire,Phase::starting});
        if (--data.meta.ticks==0) world.wither_events.push_back({wire,Phase::detonate});
        return;
    }
    if (m.age_ticks%20==0 && m.health<max_health)
        world.wither_events.push_back({wire,Phase::regenerate});
}
} // namespace wither
