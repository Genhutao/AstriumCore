// In the nether_portal translation unit, shares state resolution and the
// compare/exchange + dirty/light publication used by manual ignition.
namespace {
int distance2(Pos a,Pos b) {
    const int dx=a.x-b.x,dy=a.y-b.y,dz=a.z-b.z;
    return dx*dx+dy*dy+dz*dz;
}

bool existing(Read& read, Pos target, int radius, Pos& destination) {
    const auto& s=states();
    int best=INT32_MAX;
    // Loaded cells take priority over disk reads of the very same chunk.
    // Visit residents first so a nearby match prunes distant disk lookups.
    for (bool disk : {false,true}) {
        for (int cx=(target.x-radius)>>4;cx<=((target.x+radius)>>4);++cx) {
            const int x0=cx*16;
            for (int cz=(target.z-radius)>>4;cz<=((target.z+radius)>>4);++cz) {
                const int z0=cz*16;
                if (distance2(target,{std::clamp(target.x,x0,x0+15),target.y,
                                      std::clamp(target.z,z0,z0+15)})>best) continue;
                if (disk==static_cast<bool>(mc_store_chunk_is_loaded(read.store,cx,cz))) continue;
                auto mask=store_detail::portal_sections(read.store,cx,cz,disk);
                for (int section=0;mask;++section,mask>>=1) {
                    if (!(mask&1u)) continue;
                    const auto* cells=mc_store_section_ptr(read.store,cx,cz,section);
                    if (!cells) continue;
                    for (int i=0;i<4096;++i) {
                        const auto id=std::atomic_ref<const std::uint16_t>(cells[i]).load(std::memory_order_relaxed);
                        if (id!=s.axis_x && id!=s.axis_z) continue;
                        const Pos p{x0+(i&15),section*16-64+(i>>8),z0+((i>>4)&15)};
                        const int score=distance2(p,target);
                        if (score>best || (score==best && p.y>=destination.y) ||
                            std::abs(p.x-target.x)>radius || std::abs(p.z-target.z)>radius) continue;
                        // Only stand in the bottom layer. A top-down first hit
                        // strands players high up or against an incomplete gate.
                        if (read({p.x,p.y-1,p.z})!=s.obsidian || read(p)!=id ||
                            read({p.x,p.y+1,p.z})!=id) continue;
                        destination=p;
                        best=score;
                    }
                }
            }
        }
    }
    return best!=INT32_MAX;
}

// New frames are planned on air and ordinary terrain only. Player storage,
// protected blocks and fluids cannot be overwritten to fit a destination.
bool floor_block(std::uint32_t state) {
    if (!state || !blast::known(state) || blast::has_fluid(state)) return false;
    static const std::array terrain{
        default_state("stone"),default_state("dirt"),default_state("grass_block"),
        default_state("deepslate"),default_state("gravel"),default_state("netherrack"),
        default_state("basalt"),default_state("blackstone"),default_state("end_stone"),
        default_state("crimson_nylium"),default_state("warped_nylium"),default_state("soul_soil"),
        default_state("sand"),default_state("sandstone"),default_state("obsidian"),
        default_state("coarse_dirt"),default_state("smooth_basalt"),default_state("tuff")
    };
    return std::find(terrain.begin(),terrain.end(),state)!=terrain.end();
}

struct Site {
    Pos p;
    bool axis_x;
    Pos at(int across,int up,int out) const {
        return {p.x+(axis_x?across:out),p.y+up,p.z+(axis_x?out:across)};
    }

    // Require room for a 4x5 frame and a walkable two-block-deep exit on
    // at least one side. Pad any opposite gap. The fallback floats the
    // complete pad in clear air without hollowing out terrain.
    bool plan(Read& read,bool fallback,Rows* output) const {
        const auto& s=states();
        const auto record=[&](Pos where,std::uint32_t old,std::uint32_t next) {
            if (output) output->insert(output->end(),
                {where.x,where.y,where.z,static_cast<int>(old),static_cast<int>(next)});
        };
        bool walkable=false;
        for (int side : {-1,1}) {
            bool ground=true;
            for (int i=0;i<2;++i) for (int d=1;d<=2;++d) {
                const auto below=at(i,-1,side*d);
                const auto state=read(below);
                if (blast::air(state)) {
                    ground=false;
                    record(below,state,s.obsidian);
                } else if (floor_block(state)) {
                    record(below,state,state);
                } else return false;
                for (int j=0;j<3;++j) {
                    const auto here=at(i,j,side*d);
                    const auto air=read(here);
                    if (!blast::air(air)) return false;
                    record(here,air,air);
                }
            }
            walkable|=ground;
        }
        if (!fallback && !walkable) return false;
        const auto gate=axis_x?s.axis_x:s.axis_z;
        for (int i=-1;i<=2;++i) for (int j=-1;j<=3;++j) {
            const auto here=at(i,j,0);
            const auto old=read(here);
            if (!blast::air(old) && !(j==-1 && floor_block(old))) return false;
            const bool wall=i==-1 || i==2 || j==-1 || j==3;
            record(here,old,wall?s.obsidian:gate);
        }
        return true;
    }
};

bool create(Read& read,Pos target,int radius,Pos& destination,Rows& edits) {
    const int floor=read.dim ? 2 : -63;
    const int top=read.dim ? 123 : 316;
    // Include the two cells on either side of the frame. Never reinterpret
    // an unloaded neighbour as air or create a partial frame at a chunk edge.
    const int margin=radius+2;
    for (int cx=(target.x-margin)>>4;cx<=((target.x+margin)>>4);++cx)
        for (int cz=(target.z-margin)>>4;cz<=((target.z+margin)>>4);++cz) {
            char error[128]{};
            if (mc_store_load_chunk(read.store,cx,cz,error,sizeof(error))==MC_STORE_CHUNK_ERROR) return false;
        }
    for (const bool fallback : {false,true}) {
        Site best{};
        int score=INT32_MAX;
        const Pos hint{target.x,std::clamp(target.y,fallback ? (read.dim?36:64) : floor,top),target.z};
        for (int dx=-radius;dx<=radius;++dx) for (int dz=-radius;dz<=radius;++dz) {
            const int horizontal=dx*dx+dz*dz;
            if (horizontal>=score) continue;
            const int x=target.x+dx,z=target.z+dz;
            const int lower=fallback ? (read.dim?33:floor) : floor;
            for (int y=top;y>=lower;--y) {
                const Pos p{x,y,z};
                const int metric=distance2(hint,p);
                if (metric>=score) continue;
                if (!fallback && !floor_block(mc_store_get(read.store,x,y-1,z))) continue;
                if (!blast::air(mc_store_get(read.store,x,y,z))) continue;
                for (bool axis : {true,false}) {
                    Site site{p,axis};
                    if (!site.plan(read,fallback,nullptr)) continue;
                    best=site;
                    score=metric;
                    break;
                }
            }
        }
        if (score==INT32_MAX) continue;
        if (!best.plan(read,fallback,&edits)) return false;
        destination=best.p;
        return true;
    }
    return false;
}
} // namespace

bool plan_destination(mc_chunk_store* store,Pos target,Search options,Pos& result,Rows& edits) {
    edits.clear();
    if (options.radius<0 || options.radius>128 ||
        options.creation_radius<0 || options.creation_radius>32) return false;
    if (!store || target.x < -29999000 || target.x > 29999000 ||
        target.z < -29999000 || target.z > 29999000) return false;
    Read read{store,mc_store_dimension(store)};
    const auto& s=states();
    if (read.dim<0 || read.dim>1 || !s.obsidian || s.obsidian>65535 ||
        !s.axis_x || !s.axis_z || s.axis_x>65535 || s.axis_z>65535) return false;
    target.y=std::clamp(target.y,-64,319);
    if (existing(read,target,options.radius,result)) return true;
    return options.can_create && create(read,target,options.creation_radius,result,edits);
}

bool install_destination(mc_chunk_store* store,const Rows& edits) {
    if (!store || edits.empty()) return false;
    Read read{store,mc_store_dimension(store)};
    if (read.dim<0 || read.dim>1) return false;
    {
        std::lock_guard guard(net::play_store_write_mutex());
        if (!write_locked(read,edits)) return false;
    }
    publish(read.dim,edits);
    return true;
}
