#pragma once

#include <array>
#include <cmath>
#include <cstddef>
#include "mob_storage.h"
#include "mob_worlds.h"

namespace mc::mobs::dragon {

// Only the last 17 samples of DragonFlightHistory are read by the server
// hitboxes, and none of them are part of the save format. Keep the history
// and the cached body geometry off the hot path for all ordinary mobs.
class Pose {
    struct Sample { double y; float yaw; };
    std::array<Sample,17> history_{};
    int head_ = -1;
    bool hover_ = true;
    bool sitting_ = false;
    float turn_ = 0;
    std::array<HitBox,kDragonParts> boxes_{};
    double x_ = 0, y_ = 0, z_ = 0;
    float yaw_ = 0;
    bool current_ = false;
    static constexpr float rad = .017453292f;

    // Mth.sin/cos use a 16-bit table, truncating *after* the cosine offset.
    // Compute just the visited entries, once per changed pose, without a
    // second 256-KiB table. Reduce very large plugin-supplied angles safely.
    static float trig(float angle, bool cosine = false) noexcept {
        constexpr double step = 6.283185307179586 / 65536.;
        const auto index = std::trunc(angle * 10430.378350470453 + (cosine ? 16384. : 0.));
        if (!std::isfinite(index)) return 0.f;
        const auto wrapped = static_cast<int>(std::fmod(index,65536.)) & 65535;
        return static_cast<float>(std::sin(wrapped * step));
    }

    const Sample& get(int age) const noexcept {
        return history_[static_cast<std::size_t>((head_ + 17 - age) % 17)];
    }
public:
    void record(double y, float yaw, bool sitting, float turn) noexcept {
        if (head_ < 0) history_.fill({y,yaw});
        head_ = (head_ + 1) % 17;
        history_[static_cast<std::size_t>(head_)] = {y,yaw};
        hover_ = false;
        sitting_ = sitting;
        turn_ = turn;
        current_ = false;
    }

    bool sitting() const noexcept { return sitting_; }

    const std::array<HitBox,kDragonParts>& boxes(const State& m) noexcept {
        if (current_ && m.x == x_ && m.y == y_ && m.z == z_ && m.yaw == yaw_) return boxes_;
        if (head_ < 0) {
            // DragonHoverPhase lowers the head, but unlike the sitting
            // attack phases it does not deflect arrows.
            history_.fill({m.y,m.yaw});
            head_ = 0;
        }
        x_ = m.x;
        y_ = m.y;
        z_ = m.z;
        yaw_ = m.yaw;
        const auto& base = get(5);
        const float pitch = static_cast<float>(base.y - get(10).y) * 10.f * rad;
        const float yaw = yaw_ * rad;
        const float sn = trig(yaw), cs = trig(yaw,true);
        const float up = trig(pitch), forward = trig(pitch,true);
        const float head = yaw - .01f * turn_;
        const float sn_head = trig(head), cs_head = trig(head,true);
        const float dy = sitting_ || hover_ ? -1.f : static_cast<float>(base.y - get(0).y);
        boxes_[0] = {x_+sn_head*6.5f*forward, y_+dy+6.5f*up, z_-cs_head*6.5f*forward, 1,1,1};
        boxes_[1] = {x_+sn_head*5.5f*forward, y_+dy+5.5f*up, z_-cs_head*5.5f*forward, 3,3,2};
        boxes_[2] = {x_+sn*.5f,y_,z_-cs*.5f,5,3,3};
        for (int i = 0; i < 3; ++i) {
            const auto& prev = get(12+2*i);
            const float angle = yaw + std::remainder(prev.yaw - base.yaw,360.f) * rad;
            const float length = static_cast<float>(i+1) * 2.f;
            boxes_[3+i] = {x_-(sn*1.5f+trig(angle)*length)*forward,
                           y_+prev.y-base.y-(length+1.5f)*up+1.5,
                           z_+(cs*1.5f+trig(angle,true)*length)*forward,2,2,4+i};
        }
        boxes_[6] = {x_+cs*4.5f,y_+2,z_+sn*4.5f,4,2,7};
        boxes_[7] = {x_-cs*4.5f,y_+2,z_-sn*4.5f,4,2,8};
        current_ = true;
        return boxes_;
    }
};

} // namespace mc::mobs::dragon
