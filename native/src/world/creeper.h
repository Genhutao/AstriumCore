#pragma once

#include <algorithm>
#include <array>
#include <cstdint>
#include <limits>

namespace mc::mobs::creeper {
inline constexpr int type = 32;
inline constexpr double start_sq = 9.;
inline constexpr double maintain_sq = 49.;
using Row = std::array<int,8>;

// Session identities and edit revisions never go into a world save.
struct Settings {
    std::uint16_t length = 30, elapsed = 0;
    std::uint8_t radius = 3;
    bool powered = false, ignited = false;
    bool valid() const noexcept { return length>0 && length<=32767 && elapsed<=length && radius<=32; }
    bool changed() const noexcept { return length!=30 || elapsed || radius!=3 || powered || ignited; }
    float power() const noexcept { return static_cast<float>((std::min)(32,radius*(powered ? 2 : 1))); }
};

struct Fuse {
    int igniter = 0, revision = 1;
    bool swelling = false, force = false, committing = false;

    void changed() noexcept {
        revision = revision == (std::numeric_limits<int>::max)() ? 1 : revision+1;
    }
    Row snapshot(const Settings& s) const noexcept {
        return {s.powered,s.length,s.elapsed,s.radius,s.ignited,igniter,swelling ? 1 : -1,revision};
    }
    bool edit(Settings& s,int op,int value,int expected) noexcept {
        if (committing || expected!=revision) return false;
        switch (op) {
            case 0:
                if (value!=0 && value!=1) return false;
                s.powered=value!=0;
                break;
            case 1:
                if (value<1 || value>32767) return false;
                s.length=static_cast<std::uint16_t>(value);
                if (s.elapsed>s.length) s.elapsed=s.length;
                break;
            case 2:
                if (value<0 || value>s.length) return false;
                s.elapsed=static_cast<std::uint16_t>(value);
                break;
            case 3:
                if (value<0 || value>32) return false;
                s.radius=static_cast<std::uint8_t>(value);
                break;
            case 4:
                if (value< -1) return false;
                s.ignited=value>=0;
                igniter=s.ignited ? value : 0;
                break;
            case 5:
                if (value!=0 || force) return false;
                force=true;
                break;
            default: return false;
        }
        changed();
        return true;
    }
    bool ready(const Settings& s) const noexcept { return force || s.elapsed>=s.length; }
    void reset(Settings& s) noexcept {
        force=swelling=committing=s.ignited=false;
        s.elapsed=0;
        igniter=0;
        changed();
    }
    void advance(Settings& s,bool visible,double distance_sq) noexcept {
        if (committing || ready(s)) return;
        const bool charge=s.ignited || (visible &&
            (distance_sq<start_sq || (swelling && distance_sq<=maintain_sq)));
        if (!charge && !swelling && !s.elapsed) return;
        swelling=charge;
        if (swelling) ++s.elapsed;
        else if (s.elapsed) --s.elapsed;
        changed();
    }
};

bool read(int dimension,int wire,Row& row);
bool action(int dimension,int wire,int op,int value,int revision);
bool begin(int dimension,int wire,int revision);
void finish(int dimension,int wire,bool detonated);
bool active(int dimension,int wire);
} // namespace mc::mobs::creeper
