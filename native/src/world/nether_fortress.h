#pragma once

#include <algorithm>
#include <array>
#include <cstdint>

namespace mc::worldgen::fortress {

// Distances run from the centre of the existing east-west bridge (z=8).
// Keep every old deck, fence and pier cell. Two steps climb over each rail
// and lead to independent, roofed blaze halls with harvestable wart beds.
using Bounds = std::array<std::int32_t,6>;
struct Wing {
    int x, direction;
    constexpr int z(int distance) const { return 8 + direction * distance; }

    constexpr Bounds box(int left, int bottom, int near_d, int right, int top, int far_d) const {
        return {x + left, bottom, (std::min)(z(near_d), z(far_d)),
                x + right, top, (std::max)(z(near_d), z(far_d))};
    }
    constexpr Bounds ramp() const { return box(-2,65,1,2,67,13); }
    constexpr Bounds hall() const { return box(-8,64,14,8,73,28); }
    constexpr int cage_z() const { return z(21); }

    template<class Visit>
    constexpr void supports(Visit visit) const {
        for (int dx : {-6,6}) for (int d : {16,26})
            visit(box(dx-1,20,d-1,dx+1,63,d+1));
    }
};
inline constexpr Wing wings[]{{-48,-1}, {48,1}};

struct Materials {
    std::uint16_t brick, rail_x, rail_z, north_stairs, south_stairs, sand, wart, lamp;
    std::uint16_t spawner = 0;
};
constexpr std::uint16_t carve = 0xffff;

constexpr bool crosses(const Bounds& b, int x, int z) {
    return x <= b[3] && x+15 >= b[0] && z <= b[5] && z+15 >= b[2];
}

// Return the full piece list for the owning start. All other chunks receive
// a reference only for a true intersection, including diagonally split wings.
template<class Visit>
void pieces(int x, int z, Visit visit) {
    for (const auto& wing : wings) {
        const auto record = [&](const Bounds& box) {
            if ((!x && !z) || crosses(box,x,z)) visit(box);
        };
        record(wing.ramp());
        record(wing.hall());
        wing.supports(record);
    }
}

// Only visit columns in this one chunk. All positions and emitted state IDs
// are absolute and independent of generation order and neighbouring chunks.
template<class Emit>
void generate(int base_x, int base_z, const Materials& p, Emit emit) {
    for (const auto& w : wings) {
        if (base_x > w.x+8 || base_x+15 < w.x-8) continue;
        if (crosses(w.ramp(),base_x,base_z)) {
            const auto stairs = w.direction < 0 ? p.north_stairs : p.south_stairs;
            for (int d=1; d<=13; ++d) {
                const int z = w.z(d);
                if (z < base_z || z > base_z+15) continue;
                for (int dx=-2; dx<=2; ++dx) {
                    const int x = w.x + dx;
                    if (x < base_x || x > base_x+15) continue;
                    const bool side = dx == -2 || dx == 2;
                    if (d==1 && side) continue;
                    if (d==1) {
                        emit(x,65,z,stairs);
                        emit(x,66,z,carve);
                    } else {
                        if (d>2) emit(x,65,z,p.brick);
                        emit(x,66,z,d==2 && !side ? stairs : p.brick);
                    }
                    emit(x,67,z,side ? p.rail_z : carve);
                    for (int y=68; y<=71; ++y) emit(x,y,z,carve);
                }
            }
        }
        if (!crosses(w.hall(),base_x,base_z)) continue;
        w.supports([&](const Bounds& b) {
            for (int z=(std::max)(base_z,b[2]); z<=(std::min)(base_z+15,b[5]); ++z)
                for (int x=(std::max)(base_x,b[0]); x<=(std::min)(base_x+15,b[3]); ++x)
                    for (int y=b[1]; y<=b[4]; ++y) emit(x,y,z,p.brick);
        });
        for (int d=14; d<=28; ++d) {
            const int z = w.z(d);
            if (z < base_z || z > base_z+15) continue;
            for (int x=(std::max)(base_x,w.x-8); x<=(std::min)(base_x+15,w.x+8); ++x) {
                const int dx = x - w.x, a = dx < 0 ? -dx : dx;
                const bool perimeter = a==8 || d==14 || d==28;
                const bool gate = d==14 && a<=1;
                const bool windows = a==8 ? d%4==0 || d%4==1 : a==4 || a==5;
                const bool post = perimeter && (a==8 ? d==14 || d==28 || d%4==3 : a==2 || a==6);
                const bool crop = a>=5 && a<=6 && d>=18 && d<=24 && p.wart;
                emit(x,64,z,p.brick);
                emit(x,65,z,p.brick);
                emit(x,66,z,crop ? p.sand : p.brick);
                for (int y=67; y<=71; ++y) {
                    auto state = carve;
                    if (perimeter && (!gate || y>=71)) {
                        state = !post && windows && y>=68 && y<=70 ?
                            (a==8 ? p.rail_z : p.rail_x) : p.brick;
                    } else if (crop && y==67) state=p.wart;
                    else if (p.spawner && !dx && z == w.cage_z() && y==67) state=p.spawner;
                    emit(x,y,z,state);
                }
                emit(x,72,z,a==5 && (d==16 || d==26) ? p.lamp : p.brick);
                emit(x,73,z,post ? p.brick : carve);
            }
        }
    }
}

} // namespace mc::worldgen::fortress
