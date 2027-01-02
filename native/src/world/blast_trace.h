#pragma once

#include "blast_resistance.h"

#include <array>
#include <cmath>
#include <cstdint>
#include <vector>

namespace mc::blast {
inline constexpr std::size_t kCandidateLimit=65536;
struct Step { double x,y,z; };
struct Cell {
    int x,y,z;
    std::uint32_t state;
};
inline const auto& directions() {
    // Uniform grid on the six faces of a cube. Corners and edges are shared.
    static const auto table=[] {
        std::array<Step,16*16*16-14*14*14> result{};
        std::size_t n=0;
        for (int i=0;i<16;++i) for (int j=0;j<16;++j) for (int k=0;k<16;++k) {
            if (i>0 && i<15 && j>0 && j<15 && k>0 && k<15) continue;
            const double x=i*2./15.-1.,y=j*2./15.-1.,z=k*2./15.-1.;
            const double length=static_cast<double>(.3f)/std::sqrt(x*x+y*y+z*z);
            result[n++]={x*length,y*length,z*length};
        }
        return result;
    }();
    return table;
}

// One bit per possible cell instead of a hash entry per ray step. Only
// successful first visits reach emit. The strongest legal ray fits in <200 KiB.
template<bool trigger = false, class Read,class Random,class Emit>
void trace(double x,double y,double z,float radius,bool include_air,Read&& read,Random&& random,Emit&& emit,
           bool (*cap_resistance)(std::uint32_t)=nullptr) {
    if (!(radius>0 && radius<=32) || !(std::abs(x)<30000000. && std::abs(z)<30000000. &&
        y>=-64. && y<320.)) return;
    const int reach=static_cast<int>(std::ceil(1.3*radius*.3/.225))+1;
    const int side=2*reach+1;
    const int base_x=static_cast<int>(std::floor(x))-reach;
    const int base_y=static_cast<int>(std::floor(y))-reach;
    const int base_z=static_cast<int>(std::floor(z))-reach;
    std::vector<std::uint64_t> seen((side*side*side+63)/64);
    for (const auto step : directions()) {
        float force=radius*(.7f+random()*.6f);
        double px=x,py=y,pz=z;
        while (force>0) {
            const auto ix=static_cast<int>(std::floor(px)), iy=static_cast<int>(std::floor(py)),
                       iz=static_cast<int>(std::floor(pz));
            const int dx=ix-base_x,dy=iy-base_y,dz=iz-base_z;
            if (dx<0 || dx>=side || dy<0 || dy>=side || dz<0 || dz>=side) break;
            const auto state=read(ix,iy,iz);
            if (!known(state)) break;
            const bool empty=air(state);
            // Wind bursts use a tag of ray blockers instead of blast resistance.
            // The caller rejects those blocks (and unloaded data) in read().
            if constexpr (!trigger) {
                if (!empty) {
                    float strength=static_cast<float>(resistance(state));
                    if (strength>.8f && cap_resistance && cap_resistance(state)) strength=.8f;
                    force-=(strength+.3f)*.3f;
                }
            }
            if (force>0 && (include_air || !empty) && (trigger || (!unbreakable(state) && !has_fluid(state)))) {
                const int bit=(dy*side+dz)*side+dx;
                const auto mask=std::uint64_t{1}<<(bit&63);
                auto& word=seen[static_cast<unsigned>(bit)>>6];
                if (!(word&mask)) {
                    word|=mask;
                    emit(Cell{ix,iy,iz,state},empty);
                }
            }
            px+=step.x; py+=step.y; pz+=step.z;
            force-=.22500001f;
        }
    }
}
} // namespace mc::blast
