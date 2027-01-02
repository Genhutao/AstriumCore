#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <numbers>
#include "shulker.h"
#include "shulker_bullet.h"

// Ghast fireballs, blaze fireballs and Wither skulls are separate from throwable inventory items. They have a
// mob or player owner and fly along an accelerating, drag-limited direction.
namespace mc::fireballs {
inline constexpr int kType = 52;
inline constexpr int kSmall = 118;
inline constexpr int kSkull = 147;
inline constexpr int kLimit = 512;
inline constexpr int kMaxAge = 600;
inline constexpr double kMaxPower = 32.;
struct Vec {
    double x{}, y{}, z{};
    Vec operator+(Vec other) const { return {x+other.x,y+other.y,z+other.z}; }
    Vec operator-(Vec other) const { return {x-other.x,y-other.y,z-other.z}; }
    Vec operator*(double n) const { return {x*n,y*n,z*n}; }
    double length2() const { return x*x+y*y+z*z; }
    bool finite() const { return std::isfinite(x) && std::isfinite(y) && std::isfinite(z); }
    Vec unit() const {
        const double d=length2();
        return d>1.e-14 && std::isfinite(d) ? *this * (1./std::sqrt(d)) : Vec{};
    }
};
inline Vec look(double yaw, double pitch) {
    constexpr double unit=std::numbers::pi/180.;
    const double horizontal=std::cos(pitch*unit);
    return {-std::sin(yaw*unit)*horizontal,-std::sin(pitch*unit),std::cos(yaw*unit)*horizontal};
}
struct Ball {
    int wire{}, dimension{}, owner{};
    bool player{};
    Vec position{}, velocity{};
    double power=1.;
    int age{};
    bool fire=true, fresh=true, removed=false;
    unsigned generation{};
    std::uint64_t last_deflection{};
    bool small{}, skull{}, charged{}, charge_dirty{};
    mc::mobs::shulker::Guidance<Vec> homing{};
    int type() const noexcept {
        return homing.enabled ? mc::mobs::shulker::bullet_type : skull ? kSkull : small ? kSmall : kType;
    }
    bool valid() const {
        return wire>0 && owner>=0 && (!player || owner) && dimension>=0 && dimension<=2 && age>=0 && age<kMaxAge &&
               std::abs(position.x)<30000000. && std::abs(position.z)<30000000. &&
               position.y>=-64 && position.y<320 && velocity.length2()<=64. &&
               power>=0 && power<=kMaxPower && !removed;
    }
    bool edit(int op, const double* args, int count) {
        if (removed) return false;
        if (op==0 && count==0) {
            removed=true;
            return true;
        }
        if (!args) return false;
        if (homing.enabled && op>=5) return homing.edit(op,args,count);
        if (op==1 && count==3) {
            const Vec v{args[0],args[1],args[2]};
            if (!(v.length2()<=64.)) return false;
            velocity=v;
            ++generation;
            return true;
        }
        if (op==2 && count==2 && args[0]>=0 && args[0]<=kMaxPower && (args[1]==0 || args[1]==1)) {
            if (homing.enabled || (small && args[0]!=0.)) return false;
            power=args[0];
            fire=args[1]!=0;
            return true;
        }
        if (op==4 && skull && count==1 && (args[0]==0. || args[0]==1.)) {
            const bool next=args[0]!=0.;
            charge_dirty |= next!=charged;
            charged=next;
            return true;
        }
        if (op==3 && count==2 && args[0]>=0. && args[0]<=2147483647. &&
            args[0]==std::floor(args[0]) && (args[1]==0. || (args[1]==1. && args[0]>0.))) {
            owner=static_cast<int>(args[0]);
            player=args[1]!=0;
            return true;
        }
        return false;
    }
    void reflect(int actor, double yaw, double pitch, std::uint64_t now) {
        if (small || skull || homing.enabled) return;
        velocity=look(yaw,pitch);
        player=true;
        owner=actor;
        last_deflection=now;
        ++generation;
    }
    void advance(bool water) {
        position=position+velocity;
        if (!homing.enabled) velocity=(velocity+velocity.unit()*.1)*(water?.8:charged?.73:.95);
        ++age;
        if (!valid()) removed=true;
    }
};
inline Ball launch_bullet(int wire,int dim,int owner,int target,Vec origin) {
    Ball shot{wire,dim,owner,false,origin+Vec{0,.5,0},{}};
    shot.homing.enabled=true;
    shot.homing.target=target;
    shot.homing.direction=1; // exclude the vertical axis for a horizontal launch
    shot.power=0.;
    shot.fire=false;
    return shot;
}
inline Ball launch_skull(int wire,int dim,int owner,Vec origin,Vec target,bool charged) {
    Ball shot{wire,dim,owner,false,origin,(target-origin).unit()*.1};
    shot.skull=true;
    shot.charged=charged;
    shot.fire=false;
    return shot;
}
inline Ball launch(int wire,int dim,int owner,Vec origin,Vec aim) {
    const auto toward=aim-origin;
    const Vec horizontal=Vec{toward.x,0,toward.z}.unit();
    const auto start=origin+horizontal*4.+Vec{0,2.5,0};
    return {wire,dim,owner,false,start,(aim-start).unit()*.1};
}
// Aim from the middle of the blaze's body. The muzzle is half a block
// above that centre. Horizontal dispersion uses two independent triangles.
template<class Random>
inline Ball launch_small(int wire,int dim,int owner,Vec feet,Vec target,Random&& random,double half_height=.9) {
    const auto delta=target-Vec{0.,half_height,0.}-feet;
    const double deviation=2.297*.5*std::sqrt(std::sqrt(delta.length2()));
    const auto triangle=[&]() { const double first=random(); return first-random(); };
    const double x=triangle(), z=triangle();
    const Vec center=feet+Vec{0.,.9,0.};
    const auto direction=target-center+Vec{x*deviation,0.,z*deviation};
    Ball shot{wire,dim,owner,false,center+Vec{0.,.5,0.},direction.unit()*.1};
    shot.small=true;
    shot.power=0.;
    return shot;
}
} // namespace mc::fireballs
