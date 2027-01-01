#include "nether_portal.h"

#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "../bridge/store.h"
#include "../net/play_state.h"
#include "worldsave.h"
#include "blast_resistance.h"

#include <atomic>
#include <cmath>

#include <array>
#include <cstdio>
#include <deque>
#include <mutex>
#include <set>

namespace mc::nether_portal {
namespace {
std::uint32_t default_state(const char* name) {
    const int index=mc_reg_find_block(name);
    return index<0 ? kMissing : mc_reg_block_default_state(static_cast<std::uint32_t>(index));
}

std::uint32_t portal(bool axis_x) {
    const auto id=mc_reg_find_block("nether_portal");
    if (id<0) return kMissing;
    const char* keys[]{"axis"};
    const char* values[]{axis_x?"x":"z"};
    return mc_reg_state_of(static_cast<unsigned>(id),keys,values,1);
}
struct States {
    std::uint32_t obsidian=default_state("obsidian");
    std::uint32_t fire=static_cast<std::uint32_t>(mc_reg_find_block("fire"));
    std::uint32_t soul_fire=default_state("soul_fire");
    std::uint32_t cave=default_state("cave_air"), outside=default_state("void_air");
    std::uint32_t axis_x=portal(true), axis_z=portal(false);
    bool open(std::uint32_t state) const {
        return !state || state==cave || state==outside || state==soul_fire ||
               mc_reg_block_of_state_exact(state)==fire;
    }
};
const States& states() {
    static const States registry;
    return registry;
}

struct Read {
    mc_chunk_store* store;
    int dim;
    bool missing=false;
    std::uint32_t operator()(Pos p) {
        if (p.x < -30000000 || p.x >= 30000000 || p.z < -30000000 || p.z >= 30000000 ||
            p.y < (dim==0?-64:0) || p.y >= (dim==0?320:256)) return kMissing;
        if (!mc_store_chunk_is_loaded(store,p.x>>4,p.z>>4)) {
            missing=true;
            return kMissing;
        }
        return mc_store_get(store,p.x,p.y,p.z);
    }
};

bool read_plan(Read& read,Pos fire,Rows& edits,std::uint32_t required=0) {
    const auto& s=states();
    if (!s.obsidian || !s.axis_x || !s.axis_z || s.axis_x>65535 || s.axis_z>65535) return false;
    for (bool x : {true,false}) {
        const auto next=x?s.axis_x:s.axis_z;
        if (required && next!=required) continue;
        Shape shape;
        if (!find(fire,x,s.obsidian,read,[&](auto block) { return s.open(block); },shape)) continue;
        edits=plan(shape,next,read);
        return true;
    }
    return false;
}

void publish(int dim,const Rows& edits) {
    for (std::size_t i=0;i<edits.size();i+=kWords) {
        if (edits[i+3]==edits[i+4]) continue;
        const int x=edits[i], y=edits[i+1], z=edits[i+2];
        net::play_light_mark_change_dim(dim,x,y,z,edits[i+3],edits[i+4]);
        net::play_broadcast_block_update(x,y,z,edits[i+4],dim);
    }
}

bool write_locked(Read& read,const Rows& edits) {
    if (!commit(edits,read,[&](Pos p,int from,int to) {
        return store_detail::compare_exchange(read.store,p.x,p.y,p.z,from,to)!=0;
    })) return false;
    for (std::size_t i=0;i<edits.size();i+=kWords) if (edits[i+3]!=edits[i+4])
        (void)mc_world_dirty_mark_block_dim(read.dim,edits[i],edits[i+1],edits[i+2]);
    return true;
}

struct Change {
    mc_chunk_store* store;
    Pos point;
    int dim;
};
std::mutex input;
std::deque<Change> pending;

void inspect(const Change& edit,Pos p) {
    Read read{edit.store,edit.dim};
    const auto& s=states();
    const auto initial=read(p);
    if (initial==kMissing || (initial!=s.axis_x && initial!=s.axis_z)) return;
    Rows changes;
    {
        std::lock_guard guard(net::play_store_write_mutex());
        if (read(p)!=initial) return;
        Shape frame;
        const bool axis_x=initial==s.axis_x;
        if (find(p,axis_x,s.obsidian,read,[&](auto block){return block==initial;},frame) ||
            read.missing) return;
        // A failed frame check invalidates only the connected, coplanar
        // material. A neighbouring portal with the other axis is untouched.
        std::vector<Pos> todo{p};
        std::set<std::array<int,2>> seen;
        while (!todo.empty() && seen.size()<2048) {
            const auto here=todo.back();
            todo.pop_back();
            if (!seen.insert({axis_x?here.x:here.z,here.y}).second || read(here)!=initial) continue;
            changes.insert(changes.end(),{here.x,here.y,here.z,static_cast<int>(initial),0});
            if (changes.size()>=kMaxCells*kWords) break;
            for (int d : {-1,1}) {
                todo.push_back({here.x,here.y+d,here.z});
                todo.push_back({here.x+(axis_x?d:0),here.y,here.z+(axis_x?0:d)});
            }
        }
        if (read.missing || !write_locked(read,changes)) return;
    }
    publish(edit.dim,changes);
}
} // namespace

bool frame(mc_chunk_store* store,Pos p,Rows& result) {
    if (!store) return false;
    Read read{store,mc_store_dimension(store)};
    if (read.dim<0 || read.dim>1) return false;
    std::lock_guard guard(net::play_store_write_mutex());
    return read_plan(read,p,result);
}

bool ignite(mc_chunk_store* store,const Rows& edits) {
    if (!store || edits.size()<kWords || edits.size()>kWords*kMaxCells || edits.size()%kWords) return false;
    Read read{store,mc_store_dimension(store)};
    if (read.dim<0 || read.dim>1) return false;
    {
        std::lock_guard guard(net::play_store_write_mutex());
        Rows current;
        if (!read_plan(read,{edits[0],edits[1],edits[2]},current,edits[4]) ||
            current!=edits || !write_locked(read,current)) return false;
    }
    publish(read.dim,edits);
    std::fprintf(stderr,"[net] PORTAL IGNITED dim=%d inner=(%d,%d,%d) axis=%c\n",
        read.dim,edits[0],edits[1],edits[2],static_cast<unsigned>(edits[4])==states().axis_x?'x':'z');
    return true;
}

void changed(mc_chunk_store* store,Pos point) {
    const auto dim=mc_store_dimension(store);
    if (dim<0 || dim>1) return;
    std::lock_guard guard(input);
    pending.push_back({store,point,dim});
}
void forget(mc_chunk_store* store) {
    std::lock_guard guard(input);
    std::erase_if(pending,[&](const Change& task){return task.store==store;});
}
void tick() {
    std::vector<Change> batch;
    {
        std::lock_guard guard(input);
        if (pending.empty()) return;
        const auto amount=(std::min)(pending.size(),std::size_t{2048});
        batch.reserve(amount);
        for (std::size_t i=0;i<amount;++i) {
            batch.push_back(pending.front());
            pending.pop_front();
        }
    }
    for (const auto& item : batch) {
        if (mc_store_dimension_store(item.dim)!=item.store) continue;
        const auto p=item.point;
        for (int d : {-1,1}) {
            inspect(item,{p.x+d,p.y,p.z});
            inspect(item,{p.x,p.y+d,p.z});
            inspect(item,{p.x,p.y,p.z+d});
        }
    }
}
#include "nether_travel.inl"
} // namespace mc::nether_portal
