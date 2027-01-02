// Shared block effects for end crystals, ghast fireballs and the dragon.
// All choices are made outside the write lock. A plugin sees the old blocks,
// can remove entries or veto the event, and cannot inject new coordinates.
namespace blast_blocks {
using mc::blast::Cell;
using mc::fireballs::Vec;
using Cells=std::vector<Cell>;

struct Source {
    int dim,wire,kind;
    Vec pos;
    bool current() const {
        if (kind!=0 && !mc::rules::enabled(mc::rules::Id::MobGriefing)) return false;
        if (kind==4) return mc::mobs::creeper::active(dim,wire);
        if (kind==11 || kind==13) return mc::mobs::wither::active(dim,wire);
        if (kind==2) return wire>0 && mc::mobs::end::state().wire==wire;
        if (kind==1 || kind==12) return fireball_tick::active(wire);
        return wire>0 && mc::mobs::end::arena(dim).find(wire);
    }
};

// The podium only awards a single egg per world. The resurrection
// sequence and the new dragon share its coordinates. Once a player moves
// it off this pedestal, the usual destruction rules apply again.
bool trophy(int dim,const Cell& cell) {
    constexpr auto at=mc::end_layout::kEgg;
    return dim==2 && cell.x==at.x && cell.y==at.y && cell.z==at.z &&
           mc::dragon_egg::is_egg(cell.state);
}

bool allowed(std::uint32_t state,bool dragon) {
    if (!mc::blast::known(state) || mc::blast::air(state) || mc::blast::unbreakable(state) ||
        mc::blast::has_fluid(state) || mc::containers::kind_of_state(state)!=mc::containers::Kind::none) return false;
    const auto* name=mc_reg_block_name(mc_reg_block_of_state_exact(state));
    if (!name || mc::command::unmanaged_entity(name)) return false;
    return !dragon || (!mc_block_tag_contains_name("minecraft:dragon_immune",name) &&
                       !mc_block_tag_contains_name("minecraft:dragon_transparent",name));
}

float random_unit() {
    static thread_local std::mt19937 random(static_cast<unsigned>(
        std::chrono::steady_clock::now().time_since_epoch().count()));
    return static_cast<float>(random()>>8)*(1.f/16777216.f);
}

bool approve(const Source& src,Cells& candidates,float& yield) {
    HostActionCall call;
    if (!call.env || !call.jni.block_explosion) return true;
    std::vector<jint> points;
    points.reserve(3*candidates.size());
    for (const auto& cell : candidates) points.insert(points.end(),{cell.x,cell.y,cell.z});
    auto* env=call.env;
    const auto n=static_cast<jsize>(points.size());
    auto input=env->NewIntArray(n);
    if (call.failed("networkBlockExplosion(allocate)") || !input) return false;
    if (n) env->SetIntArrayRegion(input,0,n,points.data());
    if (call.failed("networkBlockExplosion(write)")) { env->DeleteLocalRef(input); return false; }
    auto result=static_cast<jintArray>(env->CallStaticObjectMethod(call.jni.bootstrap_cls,call.jni.block_explosion,
        src.dim,src.wire,src.kind,src.pos.x,src.pos.y,src.pos.z,yield,input));
    env->DeleteLocalRef(input);
    if (call.failed("networkBlockExplosion") || !result) return false;
    const auto count=env->GetArrayLength(result);
    if (count<1 || count>n/3+1) { env->DeleteLocalRef(result); return false; }
    points.resize(static_cast<std::size_t>(count));
    env->GetIntArrayRegion(result,0,count,points.data());
    env->DeleteLocalRef(result);
    if (call.failed("networkBlockExplosion(read)") || !src.current()) return false;
    yield=std::bit_cast<float>(points[0]);
    if (!std::isfinite(yield) || yield<0.f) return false;
    Cells retained;
    retained.reserve(count-1);
    std::vector<bool> seen(candidates.size());
    for (int i=1;i<count;++i) {
        const auto index=static_cast<std::size_t>(points[i]);
        if (index>=candidates.size() || seen[index]) return false;
        seen[index]=true;
        retained.push_back(candidates[index]);
    }
    candidates.swap(retained);
    return true;
}

void drops(int dim,const Cell& cell,float yield) {
    if (!(yield>0) || !g_do_tile_drops.load(std::memory_order_relaxed)) return;
    // Explosion loot always uses an empty tool. Never borrow the shooter's
    // held item, which could otherwise apply Silk Touch or Fortune.
    int ids[32]{},counts[32]{};
    int pairs=inventory_block_drop_stacks(static_cast<int>(cell.state),0,ids,counts,32);
    if (pairs<0) {
        ids[0]=inventory_network_item_id_of_state(static_cast<int>(cell.state));
        counts[0]=1;
        pairs=1;
    }
    for (int i=0;i<pairs;++i) {
        if (ids[i]<=0 || counts[i]<=0) continue;
        int count=counts[i];
        if (yield<1.f) {
            count=0;
            for (int n=0;n<counts[i];++n) if (random_unit()<yield) ++count;
        }
        if (count) queue_itemdrop_spawn(cell.x,cell.y,cell.z,ids[i],count,dim);
    }
}

int commit(const Source& src,mc_chunk_store* store,Cells& candidates,float yield,Cells* ignition=nullptr) {
    if (!src.current() || (src.kind==2 && candidates.empty()) ||
        (src.kind!=13 && !approve(src,candidates,yield))) return -1;
    std::size_t n=0;
    {
        std::lock_guard guard(play_store_write_mutex());
        for (const auto cell : candidates) {
            if (!mc_store_chunk_is_loaded(store,cell.x>>4,cell.z>>4) ||
                !mc::store_detail::compare_exchange(store,cell.x,cell.y,cell.z,cell.state,0)) continue;
            (void)mc_world_dirty_mark_block_dim(src.dim,cell.x,cell.y,cell.z);
            candidates[n++]=cell;
        }
    }
    candidates.resize(n);
    for (const auto& cell : candidates) {
        play_light_mark_change_dim(src.dim,cell.x,cell.y,cell.z,cell.state,0);
        play_broadcast_block_update(cell.x,cell.y,cell.z,0,src.dim);
        drops(src.dim,cell,yield);
        if (ignition) ignition->push_back({cell.x,cell.y,cell.z,0});
    }
    return static_cast<int>(n);
}

void ignite(const Source& src,mc_chunk_store* store,const Cells& candidates) {
    HostActionCall call;
    const auto fire=dim_block_state("fire");
    const auto supports=[&](const Cell& c) {
        if (c.y<=(src.dim ? 0 : -64) || !mc::blast::air(mc_store_get(store,c.x,c.y,c.z))) return false;
        const auto below=mc_store_get(store,c.x,c.y-1,c.z);
        if (mc::blast::air(below) || mc::blast::has_fluid(below)) return false;
        const auto top=mc::collision::bounds(below,c.x,c.y-1,c.z)
            .surface(c.x+.05,c.z+.05,c.x+.95,c.z+.95,c.y+1e-6);
        return std::abs(top-c.y)<1e-6;
    };
    for (const auto& cell : candidates) {
        if (random_unit()>=1.f/3.f || !supports(cell)) continue;
        if (!src.current() || !fire) return;
        if (call.env && call.jni.blast_ignite) {
            const bool ok=call.env->CallStaticBooleanMethod(call.jni.bootstrap_cls,call.jni.blast_ignite,
                src.dim,src.wire,src.kind,cell.x,cell.y,cell.z)!=JNI_FALSE;
            if (call.failed("networkBlastIgnite") || !ok || !src.current() || !supports(cell)) continue;
        }
        (void)end_world::Builder{store}.put(cell.x,cell.y,cell.z,fire);
    }
}

// Charged skulls use a resistance cap on breakable blocks. Keep the
// tag lookup out of individual ray steps, and fluids fully shielding.
bool vulnerable_to_wither(std::uint32_t state) {
    if (!mc::blast::known(state) || mc::blast::unbreakable(state) || mc::blast::has_fluid(state)) return false;
    static const auto table=[] {
        std::vector<std::uint8_t> vulnerable(mc_reg_block_count());
        for (std::uint32_t block=0;block<vulnerable.size();++block)
            if (const auto* name=mc_reg_block_name(block))
                vulnerable[block]=!mc_block_tag_contains_name("minecraft:wither_immune",name);
        return vulnerable;
    }();
    const auto id=mc_reg_block_of_state_exact(state);
    return id<table.size() && table[id];
}

int explode(const Source& src,mc_chunk_store* store,float radius,bool fire,bool charged=false) {
    if (!store || !src.current()) return 0;
    const bool decay=mc::rules::enabled(src.kind==0 ? mc::rules::Id::BlockExplosionDropDecay :
                                                     mc::rules::Id::MobExplosionDropDecay);
    Cells candidates,ignition;
    int cx=INT32_MIN,cz=INT32_MIN;
    bool loaded=false;
    auto read=[&](int x,int y,int z)->std::uint32_t {
        if (y<(src.dim?0:-64) || y>=(src.dim?256:320)) return UINT32_MAX;
        if (cx!=(x>>4) || cz!=(z>>4)) {
            cx=x>>4; cz=z>>4;
            loaded=mc_store_chunk_is_loaded(store,cx,cz)!=0;
        }
        return loaded ? mc_store_get(store,x,y,z) : UINT32_MAX;
    };
    const auto* crystal=src.kind==0 && src.dim==2 ? mc::mobs::end::arena().find(src.wire) : nullptr;
    const bool ritual=crystal && (crystal->flags & mc::mobs::end::Ritual);
    mc::blast::trace(src.pos.x,src.pos.y,src.pos.z,radius,fire,read,random_unit,
        [&](Cell cell,bool air) {
            if (air) {
                if (ignition.size()<mc::blast::kCandidateLimit) ignition.push_back(cell);
            } else if (candidates.size()<mc::blast::kCandidateLimit && allowed(cell.state,false)) {
                if ((!ritual || !trophy(src.dim,cell)) &&
                    ((src.kind!=11 && src.kind!=12) || vulnerable_to_wither(cell.state)))
                    candidates.push_back(cell);
            }
        }, charged ? vulnerable_to_wither : nullptr);
    const int broken=commit(src,store,candidates,decay && radius>1.f ? 1.f/radius : 1.f,fire?&ignition:nullptr);
    if (broken>=0 && fire) ignite(src,store,ignition);
    return (std::max)(0,broken);
}

void dragon(int wire) {
    if (!wire || !mc::rules::enabled(mc::rules::Id::MobGriefing)) return;
    mc_mob_view actor{};
    int dim=-1;
    std::array<mc::mobs::HitBox,mc::mobs::kDragonParts> boxes{};
    if (!mc::mobs::lookup(static_cast<std::uint32_t>(wire),dim,actor) || dim!=2 || actor.health<=0 ||
        !mc::mobs::dragon_boxes(actor,boxes)) return;
    auto* store=mc_store_dimension_store(dim);
    if (!store) return;
    Cells candidates;
    // Head, neck and body displace blocks. Wing and tail AABBs only hit entities.
    for (int i=0;i<3;++i) {
        const auto& box=boxes[i];
        const int x0=static_cast<int>(std::floor(box.x-box.width*.5));
        const int x1=static_cast<int>(std::floor(box.x+box.width*.5));
        const int z0=static_cast<int>(std::floor(box.z-box.width*.5));
        const int z1=static_cast<int>(std::floor(box.z+box.width*.5));
        const int y0=static_cast<int>(std::floor(box.y));
        const int y1=static_cast<int>(std::floor(box.y+box.height));
        for (int x=x0;x<=x1;++x) for (int z=z0;z<=z1;++z) {
            if (!mc_store_chunk_is_loaded(store,x>>4,z>>4)) continue;
            for (int y=y0;y<=y1;++y) {
                const auto state=mc_store_get(store,x,y,z);
                if (!state || trophy(2,{x,y,z,state}) || !allowed(state,true)) continue;
                if (std::none_of(candidates.begin(),candidates.end(),[&](const Cell& c) {
                        return c.x==x && c.y==y && c.z==z;
                    })) candidates.push_back({x,y,z,state});
            }
        }
    }
    if (candidates.empty()) return;
    if (commit({2,wire,2,{actor.x,actor.y,actor.z}},store,candidates,0.f)>0) {
        const auto& c=candidates.front();
        end_world::effect({c.x,c.y,c.z},2008);
    }
}
} // namespace blast_blocks
