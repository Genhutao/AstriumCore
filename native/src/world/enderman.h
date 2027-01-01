#pragma once

#include <array>
#include <cmath>
#include <cstdint>
#include "mob_worlds.h"

namespace mc::mobs::enderman {

inline constexpr int type=41, piglin=154;
inline constexpr double eye=2.55, follow_sq=64.*64.;
inline constexpr int attention=5;
enum class Reason : int { projectile, stare, toward, water, daylight, hurt, acquire };
struct Point { double x{}, y{}, z{}; };
struct Request {
    std::uint32_t wire{};
    int player{};
    Reason reason{};
};

struct Focus {
    int candidate{}, ticks{}, retry{}, distant{}, teleport_delay{};
    int target_age{};
    bool screaming{}, stared{};

    bool observe(int id) noexcept {
        if (id!=candidate) { candidate=id; ticks=retry=0; }
        if (!id) return false;
        if (retry>0 && --retry>0) return false;
        if (ticks<attention) ++ticks;
        if (ticks<attention) return false;
        retry=20;
        return true;
    }
};

inline std::array<double,3> look(float yaw,float pitch) noexcept {
    constexpr double radians=3.14159265358979323846/180.;
    const double h=yaw*radians, v=pitch*radians, flat=std::cos(v);
    return {-std::sin(h)*flat,-std::sin(v),std::cos(h)*flat};
}

// Compare before normalizing the target vector. This is the
// distance-dependent eye cone, not a fixed field of view.
inline bool looking(const std::array<double,3>& view,double dx,double dy,double dz) noexcept {
    const double dot=view[0]*dx+view[1]*dy+view[2]*dz;
    return dot>0. && (dot+.025)*(dot+.025)>dx*dx+dy*dy+dz*dz;
}

// Requests are plain values. No state pointer escapes world simulation to a
// callback, and all mutations revalidate the session-local mob ID afterwards.
int take_requests(int dimension, Request* out,int limit);
bool accept(const mc_mob_view& expected,int candidate,int target,const std::uint8_t* uuid);
bool pose(int wire,int op,bool value);
void forgive(int dimension,const std::uint8_t* uuid);
bool choose(const mc_mob_view& expected,Reason reason,const Point* target,Point& out);
bool move(const mc_mob_view& expected,Point to);
bool wet(const mc_mob_view& expected);
bool in_daylight(const mc_mob_view& expected);
} // namespace mc::mobs::enderman
