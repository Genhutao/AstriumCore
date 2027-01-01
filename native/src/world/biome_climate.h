#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <utility>

#include "../../gen/biome_climate.gen.h"
#include "legacy_random.h"

namespace mc::climate {

inline const Biome* resolve(int id,std::string_view key) noexcept {
    // The vanilla wire table is sorted. Check the name as well, so a registry
    // with a different order can never borrow a neighbour's climate.
    if (static_cast<std::size_t>(id)<biomes.size() && biomes[id].key==key) return &biomes[id];
    const auto it=std::lower_bound(biomes.begin(),biomes.end(),key,
        [](const Biome& a,std::string_view b){return a.key<b;});
    return it!=biomes.end() && it->key==key ? &*it : nullptr;
}

namespace detail {

// Match the seeded 2-D fields used by BiomeClimate, including int->float
// rounding at large coordinates. No allocation or RNG draws per query.
class Simplex {
    std::array<std::uint8_t,256> permutation{};
    double corner(int i,int j,double x,double z) const noexcept {
        double t=.5-x*x-z*z;
        if (t<=0.) return 0.;
        constexpr int dx[]={1,-1,1,-1,1,-1,1,-1,0,0,0,0};
        constexpr int dz[]={1,1,-1,-1,0,0,0,0,1,-1,1,-1};
        const auto g=permutation[(i+permutation[j&255])&255]%12;
        t*=t;
        return t*t*(dx[g]*x+dz[g]*z);
    }
public:
    explicit Simplex(mc::random::Legacy& random) noexcept {
        // Three origin coordinates are drawn even for unshifted octaves.
        for (int n=0;n<3;++n) { random.next(26); random.next(27); }
        for (unsigned i=0;i<256;++i) permutation[i]=static_cast<std::uint8_t>(i);
        for (unsigned i=0;i<256;++i) std::swap(permutation[i],permutation[i+random.bounded(256-i)]);
    }
    static Simplex seeded(std::uint64_t seed) noexcept {
        mc::random::Legacy random(seed);
        return Simplex(random);
    }
    double at(double x,double z) const noexcept {
        const double skew=(std::sqrt(3.)-1.)*.5;
        const double unskew=(3.-std::sqrt(3.))/6.;
        const double offset=(x+z)*skew;
        const int i=static_cast<int>(std::floor(x+offset)),j=static_cast<int>(std::floor(z+offset));
        const double origin=(i+j)*unskew;
        const double u=x-(i-origin),v=z-(j-origin);
        const int a=(u>v),b=1-a;
        return 70.*(corner(i,j,u,v)+corner(i+a,j+b,u-a+unskew,v-b+unskew)+
                    corner(i+1,j+1,u-1+2.*unskew,v-1+2.*unskew));
    }
};

inline bool thawed(int x,int z) noexcept {
    static const auto info=Simplex::seeded(2345);
    static const auto ocean=[] {
        mc::random::Legacy random(3456);
        return std::array{Simplex(random),Simplex(random),Simplex(random)};
    }();
    double u=x*.05,v=z*.05,amplitude=1./7.,value=0.;
    for (const auto& field:ocean) {
        value+=field.at(u,v)*amplitude;
        u*=.5; v*=.5; amplitude*=2.;
    }
    return value*7.+info.at(x*.2,z*.2)<.3 && info.at(x*.09,z*.09)<.8;
}

} // namespace detail

inline float temperature(const Biome& biome,int x,int y,int z,int sea=63) noexcept {
    const float base=biome.frozen && detail::thawed(x,z) ? .2f : biome.base;
    const int threshold=sea+17;
    if (y<=threshold) return base;
    static const auto height=detail::Simplex::seeded(1234);
    const float variation=static_cast<float>(height.at(static_cast<float>(x)/8.f,static_cast<float>(z)/8.f)*8.);
    return base-(variation+static_cast<float>(y)-static_cast<float>(threshold))*.05f/40.f;
}

// Select the same perturbed quart centre as the Java computed-biome API.
// Unsigned arithmetic is intentional. Java long multiplication wraps.
inline int corner(std::uint64_t salt,int x,int y,int z) noexcept {
    const auto mix=[](std::uint64_t value,std::uint64_t add) {
        return value*(value*6364136223846793005ULL+1442695040888963407ULL)+add;
    };
    const auto offset=[](std::uint64_t bits) {
        return (static_cast<int>((bits>>24)&1023)-512)*(.9/1024.);
    };
    const int qx=(x-2)>>2, qy=(y-2)>>2, qz=(z-2)>>2;
    const double fx=((x-2)&3)*.25, fy=((y-2)&3)*.25, fz=((z-2)&3)*.25;
    double best=16.;
    int result=0;
    for (int i=0;i<8;++i) {
        const int a=i>>2,b=(i>>1)&1,c=i&1;
        const std::uint64_t u=qx+a,v=qy+b,w=qz+c;
        auto bits=mix(mix(mix(salt,u),v),w);
        bits=mix(mix(mix(bits,u),v),w);
        const auto dx=fx-a+offset(bits);
        bits=mix(bits,salt);
        const auto dy=fy-b+offset(bits),dz=fz-c+offset(mix(bits,salt));
        const auto distance=dz*dz+dy*dy+dx*dx;
        if (distance<best) { best=distance; result=i; }
    }
    return result;
}

enum Precipitation : int { unknown=-1, none=0, rain=1, snow=2 };

inline Precipitation precipitation(const Biome& biome,int x,int y,int z,int sea=63) noexcept {
    if (!biome.precipitation) return none;
    return temperature(biome,x,y,z,sea)<.15f ? snow : rain;
}

} // namespace mc::climate
