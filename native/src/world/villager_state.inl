// Main-thread state access. No callback or JNI reference survives a request.
namespace villager {

static Profile* resolve(int dimension,std::uint32_t wire) {
    const auto found = locate(wire);
    if (!found.world || found.world->dimension != dimension) return nullptr;
    auto& m = found.world->mobs[found.index];
    if (!m.def || m.def->id != type || !(m.health > 0)) return nullptr;
    return m.villager_data.get();
}

const Profile* read(int dimension,std::uint32_t wire) {
    return resolve(dimension,wire);
}

Appearance appearance(std::uint32_t wire) {
    const auto found = locate(wire);
    const auto* m = found.mob();
    if (!m || !m->villager_data) return {};
    const auto& v = *m->villager_data;
    return {v.id,static_cast<std::uint8_t>(found.world->dimension),v.kind,v.job,v.level,v.shake};
}

int wire_for(int dimension,std::uint64_t high,std::uint64_t low) {
    if (!valid_dimension(dimension) || high != (uuid_prefix | static_cast<std::uint64_t>(dimension)) ||
            (low & ~id_limit) != variant || !(low & id_limit)) return 0;
    const auto& world = worlds[dimension];
    for (int i=0; i<world.count; ++i) {
        const auto& m = world.mobs[i];
        if (m.villager_data && m.villager_data->id == (low & id_limit) && m.active && !m.pending_spawn &&
                m.health > 0) return static_cast<int>(m.wire_id);
    }
    return 0;
}

std::uint64_t edit(int dimension,std::uint32_t wire,std::uint64_t revision,
                   int kind,int job,int level,int xp,int restocks,Bytes* book) {
    if (!revision || kind < 0 || kind >= kinds || job < 0 || job >= professions ||
        level < 1 || level > 5 || xp < 0 || restocks < 0 || (book && book->size() > max_book)) return 0;
    auto* v = resolve(dimension,wire);
    if (!v || v->revision != revision || !worlds[dimension].writable) return 0;
    // Allocate before publishing any part of the edit. Moved byte storage is
    // held as immutable so a stale observer cannot mutate the approved book.
    if (book) v->book = book->empty() ? nullptr : std::make_shared<const Bytes>(std::move(*book));
    if (v->job != job) {
        v->station={};
        v->candidate={};
        v->next_search=v->retry=0;
        v->restock_after=0;
    }
    v->kind = static_cast<std::uint8_t>(kind);
    v->job = static_cast<std::uint8_t>(job);
    v->level = static_cast<std::uint8_t>(level);
    v->xp = xp;
    v->restocks = restocks;
    v->revision = villager_revision();
    return v->revision;
}

bool trading(int dimension,std::uint32_t wire,int player) {
    auto* v = resolve(dimension,wire);
    if (!v || player < 0) return false;
    v->trader = player;
    return true;
}

bool memory(int dimension,std::uint32_t wire,int key,int action,Site& pos) {
    auto* v=resolve(dimension,wire);
    if (!v || key<0 || key>2 || action<0 || action>2) return false;
    auto& target=key==0 ? v->bed : key==1 ? v->station : v->candidate;
    if (!action) { pos=target; return true; }
    auto& world=worlds[dimension];
    if (!world.writable) return false;
    if (action==2) target={};
    else {
        if (!pos.assigned() || !pos.valid() || residents::claimed(world,*v,pos,key==0)) return false;
        const int code=residents::at(world,pos);
        if (key==0) {
            if (!residents::complete_bed(world,pos,code)) return false;
        } else {
            if (code<=0 || code>=professions || (v->job && v->job!=code)) return false;
            if (key==1) {
                if (v->job!=code) return false;
                v->candidate={};
            } else {
                if (v->station.assigned()) return false;
                v->candidate_job=code;
                v->give_up=world.district.tick+180;
            }
        }
        target=pos;
    }
    v->next_search=world.district.tick+20;
    v->retry=0;
    return true;
}

bool shake(int dimension,std::uint32_t wire) {
    auto* v = resolve(dimension,wire);
    if (!v) return false;
    v->shake = 40;
    return true;
}

// A listener may change a block, reassign a profession, remove a resident,
// or compact the pool. Re-resolve by wire and revision on both sides of the
// event and never hold a pointer into a mob slot across a callback.
static Profile* current(int dimension,const Action& row) {
    auto* profile=resolve(dimension,row.wire);
    if (!profile || profile->revision!=row.revision || profile->trader) return nullptr;
    auto& world=worlds[dimension];
    const int actual=residents::at(world,row.site);
    if (actual<0) return nullptr;
    if (row.job==0) {
        if (profile->station!=row.site || actual==profile->job || profile->xp || profile->level>1)
            return nullptr;
    } else {
        const auto* mob=locate(row.wire).mob();
        if (!mob || !residents::reached(world,*mob,row.site)) return nullptr;
        if (row.job<0) {
            if (profile->station!=row.site || actual!=profile->job || profile->restocks>=2) return nullptr;
        } else if (profile->job || actual!=row.job || profile->candidate!=row.site ||
                   residents::claimed(world,*profile,row.site,false)) return nullptr;
    }
    return profile;
}

void settle(int dimension,Career career,Work work) {
    if (!valid_dimension(dimension)) return;
    auto& district=worlds[dimension].district;
    for (const auto row:district.tasks) {
        auto* v=current(dimension,row);
        if (!v) continue;
        if (row.job<0) {
            const int before=v->restocks;
            const auto id=v->id;
            if (work) work(dimension,static_cast<int>(row.wire),true);
            v=resolve(dimension,row.wire);
            // The trade ledger counts successful restocks, including offers
            // reset via an event. A skipped refill does not consume a slot.
            if (v && v->id==id && v->station==row.site && v->restocks>before)
                v->restock_after=district.time+2400;
            continue;
        }
        const auto job=career ? career(dimension,static_cast<int>(row.wire),row.job) : row.job;
        if (job<0 || job>=professions || !(v=current(dimension,row)) || job==v->job) continue;
        v->job=static_cast<std::uint8_t>(job);
        v->station=job==row.job && job>0 ? row.site : Site{};
        v->candidate={};
        v->next_search=v->retry=0;
        v->restocks=0;
        v->restock_after=0;
        // Keep reputation. The trade ledger rebuilds offers for the new profession.
        v->revision=villager_revision();
        if (work) work(dimension,static_cast<int>(row.wire),false);
    }
    district.tasks.clear();
}

} // namespace villager
