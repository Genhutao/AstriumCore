// Standalone C++20 test. This file uses the same section index and AABB
// filter as the running server, with an in-memory negative-coordinate chunk.
#include "../src/bridge/rose_index.h"
#include "../src/world/wither_rose.h"
#include <array>
#include <chrono>
#include <cstdio>
#include <stdexcept>
#include <thread>

namespace {
constexpr std::uint16_t flowerState = 1234;
struct Chunk {
    std::atomic<std::uint32_t> rose_sections{};
    std::atomic<std::uint16_t*> sections[24]{};
};
void verify(bool ok) {
    if (!ok) throw std::runtime_error("rose section invariant failed");
}
}

struct mc_chunk_store {
    Chunk chunk;
    mc::roses::Index<Chunk> index;
    std::array<std::uint16_t,4096> first{},last{};
    mc_chunk_store() {
        chunk.sections[0].store(first.data());
        chunk.sections[23].store(last.data());
    }
    void put(int si,int cell,std::uint16_t state) {
        auto* data=chunk.sections[si].load();
        std::atomic_ref<std::uint16_t>(data[cell]).store(state);
        index.update(chunk,si,cell,flowerState);
    }
};

namespace mc::roses {
bool active(mc_chunk_store* store) { return store->index.active(flowerState); }
std::uint32_t sections(const mc_chunk_store* store,int cx,int cz) noexcept {
    return cx==-1 && cz==0 ? store->chunk.rose_sections.load() : 0;
}
bool present(const mc_chunk_store* store,int x,int y,int z) noexcept {
    const auto* data=store->chunk.sections[(y+64)>>4].load();
    return x>=-16 && x<0 && z>=0 && z<16 && data &&
        std::atomic_ref<const std::uint16_t>(data[(y&15)*256+z*16+(x&15)]).load()==flowerState;
}
}

namespace {
int hits(mc_chunk_store& store,double x,double y,double z, double width=.6) {
    int count=0;
    mc::roses::for_each(&store,x,y,z,width,1.8,[&](int,int,int){++count;return true;});
    return count;
}

void check_index() {
    using namespace mc::roses;
    mc_chunk_store world, other;
    verify(!active(&world));
    world.first[0]=flowerState;
    world.last.back()=flowerState;
    world.index.loaded(world.chunk,1u|(1u<<23));
    verify(active(&world) && !active(&other));
    verify(near_player(&world,-16.5,-64.,-.5));
    verify(!near_player(&world,-16.5,0.,-.5));
    verify(hits(world,-16.2,-64.,-.2)==1);
    verify(hits(world,-16.3,-64.,-.3)==0);
    verify(hits(world,-16.4,-64.,-.4,1.2)==1);
    verify(hits(world,.2,318.,16.2)==1);
    verify(hits(world,.2,320.,16.2)==0);
    verify(hits(other,-16.,-64.,0.)==0);

    world.put(0,0,0);
    world.put(0,0,flowerState); // ABA before the queued cleanup
    world.put(23,4095,0);
    verify(active(&world) && sections(&world,-1,0)==1);
    world.put(0,1,flowerState);
    world.put(0,0,0);
    verify(active(&world) && hits(world,-15.,-64.,0.,2.)==1);
    world.put(0,1,0);
    world.index.update(world.chunk,0,1,flowerState); // duplicate notification
    verify(!active(&world) && sections(&world,-1,0)==0);

    for (int cell=0; cell<4096; ++cell) world.put(0,cell,flowerState);
    verify(active(&world));
    for (int cell=0; cell<4096; ++cell) world.put(0,cell,0);
    verify(!active(&world));
    std::atomic<bool> done{};
    std::thread writer([&] {
        for (int i=0; i<5000; ++i) {
            world.put(0,0,flowerState);
            world.put(0,0,0);
        }
        world.put(0,0,flowerState);
        done.store(true);
    });
    while (!done.load()) (void)active(&world);
    writer.join();
    verify(active(&world) && hits(world,-16.,-64.,0.)==1);
    world.put(0,0,0);
    world.index.clear();
    verify(!active(&world));
}

// A whole dimension without flowers pays this once before iterating mobs,
// never per mob. Keep the branch result observable to the optimizer.
double median_gate() {
    using namespace std::chrono;
    mc_chunk_store empty;
    std::array<double,11> ns{};
    constexpr int loops=1000000;
    for (double& sample:ns) {
        int n=0;
        auto start=steady_clock::now();
        for (int i=0;i<loops;++i) n+=mc::roses::active(&empty);
        sample=duration<double,std::nano>(steady_clock::now()-start).count()/loops;
        verify(!n);
    }
    std::sort(ns.begin(),ns.end());
    return ns[ns.size()/2];
}
}

int main() {
    check_index();
    std::printf("PASS rose index load, overlap, negative corners, bulk, races, teardown. Empty gate %.2f ns/dimension pass.\n",median_gate());
}
