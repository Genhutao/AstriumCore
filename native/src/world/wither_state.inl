// Included inside mc::mobs. All calls run on the host thread; the Java
// side receives copies and can never retain references into the dense pool.
namespace wither {
static Mob* resolve(int dim,int wire) {
    if (wire<=0) return nullptr;
    const auto found=locate(static_cast<std::uint32_t>(wire));
    if (!found.world || found.world->dimension!=dim) return nullptr;
    auto& mob=found.world->mobs[found.index];
    return mob.boss && mob.health>0 && loaded(*found.world,mob.x,mob.z) ? &mob : nullptr;
}

int begin(int dimension,int x,int y,int z,float yaw) {
    if (!valid_dimension(dimension)) return 0;
    auto& world=worlds[dimension];
    if (!world.store || !world.writable || !loaded(world,x+.5,z+.5)) return 0;
    const auto wire=summon_impl(world,"wither",x+.5,y+.55,z+.5,true);
    if (wire<=0) return 0;
    auto& boss=world.mobs[world.count-1];
    boss.pending_spawn=true;
    boss.origin=Origin::build_wither;
    boss.yaw=yaw;
    boss.boss->meta.ticks=build_ticks;
    boss.health=max_health/3;
    mc_entity_set_health(boss.pool_slot,boss.health);
    return wire;
}

bool active(int dim,int wire) {
    const auto* m=resolve(dim,wire);
    return m && !m->pending_spawn;
}

bool invulnerable(int dim,int wire,bool arrow) {
    const auto* m=resolve(dim,wire);
    return m && (m->boss->meta.ticks>0 || (arrow && m->health<=max_health/2));
}

bool read(int dim,int wire,Meta& data,bool* portal) {
    const auto* m=resolve(dim,wire);
    if (!m) return false;
    data=m->boss->meta;
    if (portal) *portal=m->boss->portal;
    return true;
}

bool action(int dim,int wire,int op,int value) {
    auto* m=resolve(dim,wire);
    if (!m || value<0) return false;
    auto& boss=*m->boss;
    if (op==0) boss.meta.ticks=value;
    else if (op==1 && value<=1) boss.portal=value!=0;
    else if (op==2) {
        boss.meta.ticks=build_ticks;
        m->health=max_health/3;
        mc_entity_set_health(m->pool_slot,m->health);
    } else if (op>=3 && op<=5 && value!=wire) {
        boss.meta.targets[op-3]=value;
        if (op==3) {
            m->target_player=value;
            boss.blind=0;
            boss.search=10;
            boss.retaliation=0;
        }
    } else return false;
    ++boss.revision;
    if ((op==0 || op==2) && boss.meta.ticks>0) {
        boss.meta.targets={};
        m->target_player=0;
        boss.delays={20,10,15};
        boss.retaliation=boss.destroy=boss.search=boss.blind=0;
        boss.idle={};
    }
    return true;
}

bool commit_target(int dimension,const Event& proposal,int resolved) {
    auto* m=resolve(dimension,proposal.wire);
    if (!m || m->pending_spawn || m->boss->revision!=proposal.revision ||
        m->boss->meta.ticks>0 || resolved<=0 || proposal.wire==resolved) return false;
    m->boss->meta.targets[0]=resolved;
    m->target_player=resolved;
    m->boss->blind=0;
    ++m->boss->revision;
    return true;
}

bool heal(int dim,int wire,double before,double amount) {
    auto* mob=resolve(dim,wire);
    if (!mob || mob->pending_spawn || mob->health!=before || !(amount>0) || !std::isfinite(amount) ||
        before>=max_health || mc_entity_health(mob->pool_slot)!=before) return false;
    mob->health=static_cast<float>((std::min)(max_health,before+amount));
    mc_entity_set_health(mob->pool_slot,mob->health);
    return true;
}

void consume(int dimension,std::vector<Event>& events) {
    events.clear();
    if (valid_dimension(dimension)) events.swap(worlds[dimension].wither_events);
}
} // namespace wither
