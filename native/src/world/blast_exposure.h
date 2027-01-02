#pragma once

#include "collision_ray.h"
#include "store.h"

#include <cmath>

namespace mc::blast {

inline double exposure(const mc_chunk_store* store, double x0, double y0, double z0,
                       double px, double py, double pz, double w, double h) {
    // Sample the target's bounding volume. A blocked or unloaded ray cannot
    // contribute damage, even close to a chunk edge or through partial cover.
    const double dx=1./(w*2.+1.),dy=1./(h*2.+1.);
    const double correction=(1.-std::floor(1./dx)*dx)*.5;
    int hits=0,total=0;
    for (double x=0;x<=1.;x+=dx) for (double z=0;z<=1.;z+=dx) for (double y=0;y<=1.;y+=dy) {
        ++total;
        const mc::collision::Ray ray(px+(x-.5)*w+correction,py+y*h,pz+(z-.5)*w+correction,
                                      x0,y0,z0);
        if (ray.clear(128,[&](int bx,int by,int bz) {
            return mc_store_chunk_is_loaded(store,bx>>4,bz>>4) &&
                   ray.clip(mc_store_get(store,bx,by,bz),bx,by,bz)>=1.;
        })) ++hits;
    }
    return total ? static_cast<double>(hits)/total : 0;
}

} // namespace mc::blast
