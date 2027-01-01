#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <numbers>

// Large fireballs are separate from throwable inventory items. They have a
// mob or player owner and fly along an accelerating, drag-limited direction.
namespace mc::fireballs {
inline constexpr int kType = 52;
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
    bool valid() const {
        return wire>0 && owner>0 && dimension>=0 && dimension<=2 && age>=0 && age<kMaxAge &&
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
        if (op==1 && count==3) {
            const Vec v{args[0],args[1],args[2]};
            if (!(v.length2()<=64.)) return false;
            velocity=v;
            ++generation;
            return true;
        }
        if (op==2 && count==2 && args[0]>=0 && args[0]<=kMaxPower && (args[1]==0 || args[1]==1)) {
            power=args[0];
            fire=args[1]!=0;
            return true;
        }
        return false;
    }
    void reflect(int actor, double yaw, double pitch, std::uint64_t now) {
        velocity=look(yaw,pitch);
        player=true;
        owner=actor;
        last_deflection=now;
        ++generation;
    }
    void advance(bool water) {
        position=position+velocity;
        velocity=(velocity+velocity.unit()*.1)*(water?.8:.95);
        ++age;
        if (!valid()) removed=true;
    }
};
inline Ball launch(int wire,int dim,int owner,Vec origin,Vec aim) {
    const auto toward=aim-origin;
    const Vec horizontal=Vec{toward.x,0,toward.z}.unit();
    const auto start=origin+horizontal*4.+Vec{0,2.5,0};
    return {wire,dim,owner,false,start,(aim-start).unit()*.1};
}
} // namespace mc::fireballs
