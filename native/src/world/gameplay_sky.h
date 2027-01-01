#pragma once

#include <algorithm>

namespace mc::sky {

// Stored thunder intensity is independent of rain. The public thunder level
// is scaled by the rain level before the two weather layers are applied.
struct Weather {
    float rain{};
    float thunder{};
    bool raining() const noexcept { return static_cast<double>(rain) > 0.2; }
};

// 1.21.11 gameplay/sky_light_level. The day timeline multiplies a base
// level of 15, then the weather modifiers blend toward moonlight (4).
inline int darken(int day_time, Weather weather) noexcept {
    int tick = day_time % 24000;
    if (tick < 0) tick += 24000;
    float factor = 1.0f;
    constexpr float night = 4.0f / 15.0f;
    if (tick < 133 || tick >= 22330) {
        const int dawn = tick < 133 ? tick + 1670 : tick - 22330;
        factor = night + (dawn / 1803.0f) * (1.0f - night);
    } else if (tick > 11867) {
        factor = tick >= 13670 ? night : 1.0f + ((tick - 11867) / 1803.0f) * (night - 1.0f);
    }
    float light = 15.0f * factor;
    if (weather.rain > 0.0f) {
        const float storm = weather.rain * weather.thunder;
        const auto mix = [&](float strength, float weight) {
            const float target = light + strength * (4.0f - light);
            light += weight * (target - light);
        };
        mix(0.3125f, weather.rain - storm);
        mix(0.52734375f, storm);
    }
    return std::clamp(static_cast<int>(15.0f - light), 0, 11);
}

// The monsters_burn track and isBrightOutside have different thresholds.
inline bool monsters_burn(int daytime) noexcept {
    return (daytime >= 0 && daytime < 12542) || (daytime >= 23460 && daytime < 24000);
}

inline bool exposed_roll(int darkening, float sample) noexcept {
    // A directly exposed voxel receives all 15 levels of sky before weather.
    const float brightness = (15 - darkening) / 15.0f;
    const float light = brightness / (4.0f - 3.0f * brightness);
    return light > 0.5f && sample * 30.0f < (light - 0.4f) * 2.0f;
}

} // namespace mc::sky
