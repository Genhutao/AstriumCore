// Included in store.cpp. Measure loaded sections without allocating terrain
// or consulting the lighting engine. Segment values use the store read ABI.
namespace mc::beacons {
namespace {
std::uint32_t default_state(const char* name) {
    const int id=mc_reg_find_block(name);
    return id < 0 ? UINT32_MAX : mc_reg_block_default_state(static_cast<unsigned>(id));
}
bool foundation(std::uint32_t block) {
    static const std::array blocks{default_state("iron_block"), default_state("gold_block"),
        default_state("diamond_block"), default_state("emerald_block"), default_state("netherite_block")};
    return std::find(blocks.begin(),blocks.end(),block)!=blocks.end();
}

bool commit(mc_chunk_store* store, const Beacon& before, Beacon proposal) {
    const Pos p = at(before);
    if (!proposal.data || at(proposal)!=p || proposal.instance!=before.instance) return false;
    auto* chunk = lookup_chunk(store,p.x >> 4,p.z >> 4);
    if (!chunk) return false;
    const int dim=mc_store_dimension(store);
    std::unique_lock guard(store->metadata.mutex);
    auto& extra=chunk->extras;
    if (extra.invalid_beacons || !extra.beacons || store_get_impl(store,p.x,p.y,p.z)!=state()) return false;
    const auto it=locate(*extra.beacons,p);
    if (it==extra.beacons->end() || it->data!=before.data || it->instance!=before.instance) return false;
    if (*it->data==*proposal.data) return true;
    std::size_t bytes=proposal.data->size();
    for (const auto& row : *extra.beacons) {
        if (row.data && row.instance!=before.instance) bytes+=row.data->size();
        if (bytes>kLimit) return false;
    }
    auto next=std::make_shared<Beacons>(*extra.beacons);
    (*next)[static_cast<std::size_t>(it-extra.beacons->begin())]=std::move(proposal);
    if (mc_world_dirty_mark_chunk_dim(dim,p.x >> 4,p.z >> 4)!=MC_WS_OK) return false;
    extra.beacons=std::move(next);
    extra.replace_beacons=true;
    return true;
}
} // namespace

int measure(const mc_chunk_store* store, Pos p) {
    if (!store || !valid(p) || store_get_impl(store,p.x,p.y,p.z)!=state()) return -1;
    const auto* chunk=lookup_chunk(store,p.x >> 4,p.z >> 4);
    if (!chunk) return -1;
    // The first ring is the cheapest rejection for decorative beacons.
    int levels=0;
    for (int d=1; d<=4; ++d) {
        bool complete=true;
        for (int z=p.z-d; complete && z<=p.z+d; ++z) {
            for (int x=p.x-d; x<=p.x+d; ++x) {
                if (!foundation(store_get_impl(store,x,p.y-d,z))) {
                    complete=false;
                    break;
                }
            }
        }
        if (!complete) break;
        levels=d;
    }
    if (!levels) return 0;
    static const auto bedrock=default_state("bedrock");
    const int end = store->dimension==0 && !store->classic_754 ? kSections : 20;
    const int column = ((p.z&15)<<4) | (p.x&15);
    for (int section=(p.y+65)>>4; section<end; ++section) {
        const auto* cells=chunk->sections[section].load(std::memory_order_acquire);
        if (!cells) continue;
        for (int y=std::max(0,p.y+65-section*16); y<16; ++y) {
            const auto block=std::atomic_ref<const std::uint16_t>(cells[y*256+column]).load(std::memory_order_relaxed);
            if (block && block!=bedrock &&
                mc_light_data::opacity(mc_light_data::profile_for_state(block))>=15) return 0;
        }
    }
    return levels;
}

bool read(const mc_chunk_store* store, Pos p, Beacon& out) {
    if (!store || !valid(p)) return false;
    const auto* chunk=lookup_chunk(store,p.x >> 4,p.z >> 4);
    if (!chunk) return false;
    std::shared_lock guard(store->metadata.mutex);
    const auto& extra=chunk->extras;
    if (!extra.beacons || extra.invalid_beacons || store_get_impl(store,p.x,p.y,p.z)!=state()) return false;
    const auto it=locate(*extra.beacons,p);
    if (it==extra.beacons->end() || !it->data) return false;
    out=*it;
    return true;
}

bool write(mc_chunk_store* store, Pos p, std::uint64_t instance, const Bytes& expected,
           const Bytes& proposal) {
    Beacon before;
    if (!instance || !read(store,p,before) || before.instance!=instance ||
        *before.data!=expected || proposal.size()>kLimit) return false;
    Tag tag(mc_nbt_parse(proposal.data(),proposal.size()),mc_nbt_free);
    const char* name=tag ? mc_nbt_name(tag.get()) : nullptr;
    Beacon next;
    next.instance=instance;
    // The levels belong to the actual base. Neither a network request nor
    // an older plugin snapshot may upgrade a pyramid by supplying an int.
    return tag && (!name || !*name) && encode(tag.get(),next,true) && next.levels==before.levels &&
           *next.data==proposal && commit(store,before,std::move(next));
}

bool refresh(mc_chunk_store* store, const Beacon& expected, int levels) {
    if (!expected.data || levels<0 || levels>4 || levels==expected.levels) return false;
    Tag tag(mc_nbt_parse(expected.data->data(),expected.data->size()),mc_nbt_free);
    if (!tag) return false;
    auto* old=mc_nbt_find(tag.get(),"Levels");
    if (old ? !mc_nbt_set_int(old,levels) : !append(tag.get(),mc_nbt_new_int("Levels",levels))) return false;
    Beacon next;
    next.instance=expected.instance;
    return encode(tag.get(),next,true) && commit(store,expected,std::move(next));
}
} // namespace mc::beacons
