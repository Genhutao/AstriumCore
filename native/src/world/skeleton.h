#pragma once

#include <cmath>

namespace mc::mobs::skeleton {
constexpr int bogged=16, parched=97, type=115, stray=128;
constexpr bool archer(int id) noexcept {
    return id==type || id==stray || id==bogged || id==parched;
}
constexpr int tipped(int id) noexcept {
    return id==stray ? 1 : id==bogged ? 2 : id==parched ? 3 : 0;
}
constexpr int interval(int id, int difficulty) noexcept {
    return (difficulty==3 ? 20 : 40) + ((id==bogged || id==parched) ? 30 : 0);
}
constexpr double range_sq=15.*15., eye=1.74;
constexpr int draw_time=20;
struct Bow {
    int draw{}, seen{}, strafe{};
    bool clockwise{}, backwards{};

    // Attack cooldown runs on the mob. Do not transfer a drawn arrow to
    // another target, or release without a fresh line of sight.
    template<class Random>
    bool advance(int& cooldown, int id, int difficulty, bool visible, bool changed,
                 double distance_sq, Random random) {
        if (changed || !visible) {
            draw=seen=strafe=0;
            if (!visible) return false;
        }
        if (seen<20) ++seen;
        if (seen==20 && distance_sq<=range_sq) {
            if (++strafe>=20) {
                if (random()<.3) clockwise=!clockwise;
                if (random()<.3) backwards=!backwards;
                strafe=0;
            }
            if (distance_sq>.75*range_sq) backwards=false;
            else if (distance_sq<.25*range_sq) backwards=true;
        } else strafe=0;
        if (cooldown>0 || distance_sq>range_sq) { draw=0; return false; }
        if (++draw<=draw_time) return false;
        draw=0;
        cooldown=interval(id,difficulty);
        return true;
    }
    bool strafing(double distance_sq) const noexcept { return seen==20 && distance_sq<=range_sq; }
};

struct Shot {
    double vx,vy,vz,damage;
};

template<class Random>
Shot aim(double dx,double dy,double dz, int difficulty,Random random) {
    // Aim for the lower third of the target with a horizontal-distance
    // elevation correction, then perturb each normalized component.
    dy+=std::sqrt(dx*dx+dz*dz)*.2;
    const auto length=std::sqrt(dx*dx+dy*dy+dz*dz);
    const auto inv=length>1.e-7 ? 1./length : 0.;
    const auto deviation=.0172275*(14.-difficulty*4.);
    const auto speed=[&](double component) {
        const double n=random();
        return 1.6*(component*inv+(n-random())*deviation);
    };
    const double r=random();
    const double damage=2.+difficulty*.11+(r-random())*.57425;
    return {speed(dx),speed(dy),speed(dz),damage};
}
} // namespace mc::mobs::skeleton
