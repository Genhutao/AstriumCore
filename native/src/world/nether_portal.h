#pragma once

#include <algorithm>
#include <cstdint>
#include <vector>

struct mc_chunk_store;
namespace mc::nether_portal {
inline constexpr int kWidth = 21;
inline constexpr int kHeight = 21;
inline constexpr int kMaxCells = kWidth*kHeight+2*kWidth+2*kHeight;
inline constexpr int kWords = 5;
inline constexpr std::uint32_t kMissing = UINT32_MAX;
using Rows = std::vector<std::int32_t>;
struct Pos {
    int x,y,z;
    constexpr bool operator==(const Pos&) const = default;
};
struct Shape {
    Pos start{};
    int width{},height{};
    bool axis_x{};
    Pos cell(int i, int j) const {
        return {start.x+(axis_x?i:0),start.y+j,start.z+(axis_x?0:i)};
    }
    template<class Visit>
    bool visit(Visit&& visit_cell) const {
        for (int y=0; y<height; ++y)
            for (int i=0; i<width; ++i)
                if (!visit_cell(cell(i,y),true)) return false;
        // Corner blocks are optional and are never part of the transaction.
        for (int i=0; i<width; ++i)
            if (!visit_cell(cell(i,-1),false) || !visit_cell(cell(i,height),false)) return false;
        for (int y=0; y<height; ++y)
            if (!visit_cell(cell(-1,y),false) || !visit_cell(cell(width,y),false)) return false;
        return true;
    }
};

// Anchor the search in the actual adjacent ignition cell, never a nearby
// unrelated frame. Read must distinguish a missing chunk from air. Closed
// frames are validated in O(width*height) rather than trying all rectangles.
template<class Read,class Inside>
bool find(Pos at,bool axis_x,std::uint32_t obsidian,Read&& read,Inside&& inside,Shape& out) {
    if (!obsidian || obsidian==kMissing) return false;
    Shape result{at,0,0,axis_x};
    auto open=[&](int dx,int dy) {
        const auto state=read(result.cell(dx,dy));
        return state!=kMissing && inside(state);
    };
    if (!open(0,0)) return false;
    int down=0;
    while (down<kHeight && open(0,-down-1)) ++down;
    if (down==kHeight || read(result.cell(0,-down-1))!=obsidian) return false;
    result.start=result.cell(0,-down);
    int left=0;
    while (left<kWidth && open(-left-1,0)) ++left;
    if (left==kWidth || read(result.cell(-left-1,0))!=obsidian) return false;
    result.start=result.cell(-left,0);
    while (result.width<=kWidth && open(result.width,0)) ++result.width;
    if (result.width<2 || result.width>kWidth || read(result.cell(result.width,0))!=obsidian) return false;
    while (result.height<=kHeight && open(0,result.height)) ++result.height;
    if (result.height<3 || result.height>kHeight) return false;
    if (!result.visit([&](Pos p,bool inner) {
        const auto state=read(p);
        return state!=kMissing && (inner ? inside(state) : state==obsidian);
    })) return false;
    out=result;
    return true;
}

template<class Read>
Rows plan(const Shape& frame, std::uint32_t portal, Read&& read) {
    Rows values;
    values.reserve(static_cast<std::size_t>(frame.width*frame.height+2*(frame.width+frame.height))*kWords);
    frame.visit([&](Pos p,bool inner) {
        const auto old=read(p);
        values.insert(values.end(),{p.x,p.y,p.z,static_cast<int>(old),static_cast<int>(inner?portal:old)});
        return true;
    });
    return values;
}

// Run under the store's write mutex. Keep boundary preconditions in the
// snapshot but only write the interior, rolling back committed cells on
// allocation failure. Concurrent external writers keep their own newer edits.
template<class Read,class Replace>
bool commit(const Rows& edits,Read&& read,Replace&& replace) {
    if (edits.empty() || edits.size()%kWords || edits.size()>kWords*kMaxCells) return false;
    const auto at=[&](std::size_t i) { return Pos{edits[i],edits[i+1],edits[i+2]}; };
    for (std::size_t i=0;i<edits.size();i+=kWords)
        if (read(at(i))!=static_cast<std::uint32_t>(edits[i+3])) return false;
    for (std::size_t i=0;i<edits.size();i+=kWords) {
        if (edits[i+3]==edits[i+4] || replace(at(i),edits[i+3],edits[i+4])) continue;
        while (i) {
            i-=kWords;
            if (edits[i+3]!=edits[i+4]) (void)replace(at(i),edits[i+4],edits[i+3]);
        }
        return false;
    }
    return true;
}
bool frame(mc_chunk_store* store,Pos fire,Rows& result);
bool ignite(mc_chunk_store* store,const Rows& edits);
struct Search {
    int radius;
    int creation_radius;
    bool can_create;
};
// Empty edits means an existing gate was selected. Otherwise approve edits
// outside store locks and recheck every cell when installing the pair.
bool plan_destination(mc_chunk_store* store,Pos target,Search options,Pos& result,Rows& edits);
bool install_destination(mc_chunk_store* store,const Rows& edits);
void changed(mc_chunk_store* store,Pos point);
void forget(mc_chunk_store* store);
void tick();
} // namespace mc::nether_portal
