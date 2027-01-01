#pragma once

#include "buffer.h"
#include <algorithm>
#include <cmath>
#include <cstdint>

namespace mc::net {

inline void write_lp_vec3(WriteBuffer& out, double x, double y, double z) {
    // LpVec3.write（build/tmp/decompiled/net/minecraft/network/LpVec3.java）：
    //   sanitize: NaN -> 0.0，clamp 到 ±1.7179869183E10
    //   absMax < 3.051944088384301E-5 -> writeByte(0)
    //   否则 l = ceilLong(max)；flag = (l & 3) != l；
    //     l1 = flag ? (l & 3) | 4 : l
    //     l5 = l1 | pack(x/l)<<3 | pack(y/l)<<18 | pack(z/l)<<33
    //     writeByte(l5) writeByte(l5>>8) writeInt(l5>>16)；flag 时再 VarInt(l>>2)
    //   pack(u) = Math.round((u * 0.5 + 0.5) * 32766.0)
    constexpr double kLpMax = 1.7179869183E10;
    constexpr double kLpMin = 3.051944088384301E-5;
    constexpr double kLpQuantized = 32766.0;
    auto sanitize = [](double v) {
        if (!std::isfinite(v)) {
            return 0.0;
        }
        return std::clamp(v, -kLpMax, kLpMax);
    };
    const double sx = sanitize(x);
    const double sy = sanitize(y);
    const double sz = sanitize(z);
    const double max = std::max(std::fabs(sx), std::max(std::fabs(sy), std::fabs(sz)));
    if (max < kLpMin) {
        out.append_u8(0);  // Vec3.ZERO 的真实编码 = 单字节 0
        return;
    }
    // Mth.ceilLong：value > (long)value ? (long)value + 1 : (long)value
    const std::int64_t truncated = static_cast<std::int64_t>(max);
    const std::int64_t l = (max > static_cast<double>(truncated)) ? truncated + 1
                                                                   : truncated;
    const bool flag = (l & 3L) != l;
    const std::int64_t l1 = flag ? ((l & 3L) | 4L) : l;
    auto pack = [](double unpacked) {
        return static_cast<std::int64_t>(
            std::floor((unpacked * 0.5 + 0.5) * kLpQuantized + 0.5));  // Java Math.round
    };
    const std::int64_t l5 = l1 | (pack(sx / static_cast<double>(l)) << 3) |
                            (pack(sy / static_cast<double>(l)) << 18) |
                            (pack(sz / static_cast<double>(l)) << 33);
    out.append_u8(static_cast<std::uint8_t>(l5));
    out.append_u8(static_cast<std::uint8_t>(l5 >> 8));
    out.append_i32(static_cast<std::int32_t>(l5 >> 16));
    if (flag) {
        out.append_varint(static_cast<std::int32_t>(l >> 2));
    }
}

}  // namespace mc::net
