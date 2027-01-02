#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace mc::mobs::wither {

inline constexpr int type=145, skull=147, build_ticks=220;
inline constexpr double max_health=300.;

struct Meta {
    std::array<int,3> targets{};
    int ticks{};
    bool operator==(const Meta&) const = default;
};

struct Controller {
    Meta meta;
    bool portal{};
    std::array<int,3> delays{20,10,15};
    std::array<int,3> idle{};
    int retaliation{}, destroy{}, search{}, blind{};
    std::uint32_t revision{};
};

enum class Phase { starting, regenerate, detonate, acquire, fire, break_blocks };
struct Event {
    int wire;
    Phase phase;
    int head{}, target{};
    bool charged{}, retaliation{};
    double x{}, y{}, z{};
    std::uint32_t revision{};
};

int begin(int dimension,int x,int y,int z,float yaw);
bool active(int dimension,int wire);
bool invulnerable(int dimension,int wire,bool arrow=false);
bool read(int dimension,int wire,Meta& data,bool* portal=nullptr);
bool action(int dimension,int wire,int op,int value);
bool heal(int dimension,int wire,double before,double amount);
void consume(int dimension,std::vector<Event>& events);
bool commit_target(int dimension,const Event& proposal,int resolved);
bool allied(int target_type);

} // namespace mc::mobs::wither
