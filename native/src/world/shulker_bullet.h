#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

// A shulker bullet shares the host's bounded hostile projectile pool and
// observer list. Its guidance, damage and impact behaviour are independent.
namespace mc::mobs::shulker {

template<class Vec>
struct Guidance {
    // Match the native six direction ids (DOWN, UP, NORTH, SOUTH, WEST, EAST).
    static constexpr std::array<Vec, 6> sides{{
        {0,-1,0},{0,1,0},{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}
    }};
    bool enabled = false;
    int target = 0;
    int direction = -1;
    int steps = 0;
    Vec delta{};

    static int axis(int face) noexcept { return face < 0 ? -1 : face/2; }
    static double component(Vec p,int face) noexcept {
        return face<2 ? p.y : face<4 ? p.z : p.x;
    }
    static bool integer(double v, int low, int high) noexcept {
        return v>=low && v<=high && v==std::floor(v);
    }

    bool edit(int op, const double* values, int count) noexcept {
        if (!enabled || !values) return false;
        if (op==5 && count==1 && integer(values[0],0,2147483647)) {
            target=static_cast<int>(values[0]);
            steps=0;
            direction=-1;
            return true;
        }
        if (op==6 && count==3) {
            const Vec next{values[0],values[1],values[2]};
            if (!next.finite() || next.length2()>64.) return false;
            delta=next;
            return true;
        }
        if (op==7 && count==1 && integer(values[0],-1,5)) {
            direction=static_cast<int>(values[0]);
            return true;
        }
        if (op==8 && count==1 && integer(values[0],0,2147483647)) {
            steps=static_cast<int>(values[0]);
            return true;
        }
        return false;
    }

    // Prefer an unblocked axis which shortens the path. Switch axes when
    // reaching the target plane, on timeout, or before entering a solid cell.
    template<class Clear>
    void steer(Vec pos, Vec aim, Clear&& passable, std::uint32_t random) {
        const Vec distance=aim-pos;
        std::array<int,6> best{}, fallback{};
        int preferred=0, available=0;
        if (distance.length2()>=4.) {
            for (int i=0;i<6;++i) {
                const auto step=sides[i];
                if (!passable(pos+step)) continue;
                fallback[available++]=i;
                if (axis(i)==axis(direction)) continue;
                const double to=std::floor(component(aim,i))-std::floor(component(pos,i));
                if (to*component(step,i)>0.) best[preferred++]=i;
            }
        }
        direction=preferred ? best[random%preferred] : available ? fallback[random%available] : -1;
        delta=(direction<0 ? distance.unit() : sides[direction])*.15;
        steps=10+static_cast<int>((random>>8)%5u)*10;
    }

    template<class Clear, class Random>
    void guide(Vec pos, Vec& velocity, Vec aim, Clear&& passable, Random&& random) {
        if (!target) {
            velocity.y-=.04;
            return;
        }
        if (steps<=0 || (direction>=0 && (!passable(pos+sides[direction]) ||
                std::floor(component(aim,direction))==std::floor(component(pos,direction))))) {
            steer(pos,aim,passable,random());
        }
        auto accelerate=[](double value){return std::clamp(value*1.025,-1.,1.);};
        delta={accelerate(delta.x),accelerate(delta.y),accelerate(delta.z)};
        velocity=velocity+(delta-velocity)*.2;
        --steps;
    }
};

} // namespace mc::mobs::shulker
