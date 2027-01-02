// Assemble disjoint chunk visits. A crowd in one chunk still takes nine
// store lookups, and a cage next to a boundary advances once for all viewers.
void cage_chunks(CageSweep& sweep, const mc_mob_player* players, int count) {
    sweep.centers.clear();
    sweep.nearby.clear();
    for (int i=0; i<count; ++i) {
        const auto& p = players[i];
        if (!(std::abs(p.x)<30000016 && std::abs(p.z)<30000016)) continue;
        const CageSweep::Chunk pos{static_cast<int>(std::floor(p.x))>>4,
                                   static_cast<int>(std::floor(p.z))>>4};
        if (sweep.centers.empty() || sweep.centers.back()!=pos) sweep.centers.push_back(pos);
    }
    const auto deduplicate=[](auto& cells) {
        std::sort(cells.begin(),cells.end());
        cells.erase(std::unique(cells.begin(),cells.end()),cells.end());
    };
    if (sweep.centers.size()>1) deduplicate(sweep.centers);
    for (const auto& [px,pz] : sweep.centers) {
        for (int cx=px-1; cx<=px+1; ++cx)
            for (int cz=pz-1; cz<=pz+1; ++cz) sweep.nearby.emplace_back(cx,cz);
    }
    if (sweep.centers.size()>1) deduplicate(sweep.nearby);
}

void tick_spawners(MobWorld& world, const mc_mob_player* players, int count, mc::mobs::SpawnGate gate,
                   bool peaceful, int& light_budget) {
    if (!players || count<=0 || !world.writable || !mc::chunkdata::has_spawners(world.store)) return;
    const bool monsters = !peaceful && mc::rules::enabled(mc::rules::Id::SpawnMonsters);
    auto& sweep = world.cages;
    cage_chunks(sweep,players,count);
    const auto& chunks = sweep.nearby;
    if (chunks.empty()) return;

    // Hard budgets are per dimension. A saturated or obstructed group must
    // not monopolise the tick. Resume at the first unvisited coordinate and
    // wrap only as far as the first row processed this tick.
    int queries=8192, visits=2048, ready=64, attempts=128;
    auto begin = sweep.paused ? std::lower_bound(chunks.begin(),chunks.end(),sweep.resume) : chunks.begin();
    if (begin==chunks.end()) begin=chunks.begin();
    const std::size_t first = static_cast<std::size_t>(begin-chunks.begin());
    const std::size_t offset = sweep.paused && *begin==sweep.resume ? sweep.row : 0;
    sweep.paused=false;
    std::array<std::uint16_t,mc::chunkdata::kMaxSpawnerRows> pending;
    for (std::size_t step=0; step<chunks.size()+(offset>0); ++step) {
        const auto& key = chunks[(first+step)%chunks.size()];
        const auto [cx,cz] = key;
        const auto pause = [&](std::size_t row) {
            sweep.resume=key;
            sweep.row=row;
            sweep.paused=true;
        };
        if (!queries-- || !visits) { pause(0); return; }
        const auto rows = mc::chunkdata::spawners_in(world.store,cx,cz,true);
        if (!rows) continue;
        const auto end = (std::min)(rows->size(),step==chunks.size() ? offset : pending.size());
        std::size_t n=0;
        const auto publish = [&] {
            if (n==1) {
                const auto& row = (*rows)[pending[0]];
                (void)mc::chunkdata::set_spawner_delay(world.store,row,row.delay-1);
            } else if (n) {
                mc::chunkdata::advance_spawners(world.store,cx,cz,*rows,{pending.data(),n});
            }
            n=0;
        };
        for (std::size_t i=step ? 0 : offset; i<end; ++i) {
            if (!visits--) { publish(); pause(i); return; }
            const auto& row = (*rows)[i];
            if (!row.data || row.delay < -1 || row.entity_type < 0 ||
                (row.x>>4)!=cx || (row.z>>4)!=cz) continue;
            if (!mc::spawners::visible_type(row.entity_type,world.spawn_protocol) ||
                (!monsters && mc::spawners::rule(row.entity_type)!=mc::spawners::Rule::pasture)) continue;
            if (std::none_of(players,players+count,[&](const auto& p) { return cage_range(row,p); })) continue;
            if (row.delay>0) {
                pending[n++]=static_cast<std::uint16_t>(i);
                continue;
            }
            // Preserve read-after-write ordering for reentrant listeners.
            publish();
            if (!ready-- || !attempts) { pause(i); return; }
            tick_cage(world,row,players,count,gate,attempts,light_budget);
        }
        publish();
    }
}
