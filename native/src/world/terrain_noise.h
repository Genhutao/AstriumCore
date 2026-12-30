#pragma once

#include <array>
#include <cmath>
#include <cstdint>

namespace mc::worldgen::noise {

constexpr std::uint64_t mix64(std::uint64_t z) noexcept {
    z += 0x9E3779B97F4A7C15ULL;
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
    return z ^ (z >> 31);
}

// 2D 格点哈希（与 vn2 的 lattice 坐标一一对应）。
inline std::uint64_t hash2(std::uint64_t seed, std::int64_t x, std::int64_t z,
                           std::uint64_t salt) noexcept {
    std::uint64_t h = seed ^ (salt * 0xD6E8FEB86659FD93ULL);
    h ^= mix64(static_cast<std::uint64_t>(x) * 0x9E3779B97F4A7C15ULL);
    h = mix64(h + static_cast<std::uint64_t>(z) * 0xC2B2AE3D27D4EB4FULL);
    return h;
}

inline double unit_signed(std::uint64_t h) noexcept {
    // 高 53 位 → [-1, 1) 的 double（与 Python 原型一致）。
    return static_cast<double>(h >> 11) * (2.0 / 9007199254740992.0) - 1.0;
}

inline double unit01(std::uint64_t h) noexcept {
    return static_cast<double>(h >> 11) * (1.0 / 9007199254740992.0);
}

constexpr double smoothstep(double t) noexcept { return t * t * (3.0 - 2.0 * t); }

double value_noise2(std::uint64_t seed, double x, double z, std::uint64_t salt) noexcept {
    const double fx0 = std::floor(x);
    const double fz0 = std::floor(z);
    const std::int64_t ix = static_cast<std::int64_t>(fx0);
    const std::int64_t iz = static_cast<std::int64_t>(fz0);
    const double fx = x - fx0;
    const double fz = z - fz0;
    const double ux = smoothstep(fx);
    const double uz = smoothstep(fz);
    const double v00 = unit_signed(hash2(seed, ix, iz, salt));
    const double v10 = unit_signed(hash2(seed, ix + 1, iz, salt));
    const double v01 = unit_signed(hash2(seed, ix, iz + 1, salt));
    const double v11 = unit_signed(hash2(seed, ix + 1, iz + 1, salt));
    const double a = v00 + (v10 - v00) * ux;
    const double b = v01 + (v11 - v01) * ux;
    return a + (b - a) * uz;
}

double fbm2(std::uint64_t seed, double x, double z, int octaves, std::uint64_t salt) noexcept {
    double total = 0.0;
    double amplitude = 1.0;
    double norm = 0.0;
    double freq = 1.0;
    for (int i = 0; i < octaves; ++i) {
        total += amplitude * value_noise2(seed, x * freq, z * freq,
                                          salt + static_cast<std::uint64_t>(i * 131));
        norm += amplitude;
        amplitude *= 0.5;
        freq *= 2.0;
    }
    return total / norm;
}

// A dense 16x16 tile and the point sampler share the octave constants and
// arithmetic order. A tile hashes each lattice point once. Interpolate in X
// before Z, exactly as value_noise2 does, including for negative coordinates.
template<int Octaves, int Salt, int PeriodX, int PeriodZ = PeriodX>
struct Field {
    static_assert(Octaves >= 1 && Octaves <= 3 && PeriodX > 0 && PeriodZ > 0);
    static constexpr int frequency = 1 << (Octaves - 1);
    static constexpr int columns = 2 + (15 * frequency + PeriodX - 1) / PeriodX;
    static constexpr int rows = 2 + (15 * frequency + PeriodZ - 1) / PeriodZ;

    static double sample(std::uint64_t seed, int x, int z) noexcept {
        return fbm2(seed, static_cast<double>(x) / PeriodX, static_cast<double>(z) / PeriodZ,
                    Octaves, Salt);
    }

    class Tile {
        struct Axis {
            int base;
            int cell[16];
            double fraction[16];

            Axis(int origin, int period, int freq) noexcept {
                for (int i = 0; i < 16; ++i) {
                    const double t = (static_cast<double>(origin + i) / period) * freq;
                    const double integral = std::floor(t);
                    if (i == 0) base = static_cast<int>(integral);
                    cell[i] = static_cast<int>(integral) - base;
                    fraction[i] = smoothstep(t - integral);
                }
            }
        };

        struct Octave {
            double along_x[rows][16];
            int near_row[16];
            double weight[16];

            double sample(int x, int z) const noexcept {
                const int i = near_row[z];
                const double a = along_x[i][x];
                return a + (along_x[i + 1][x] - a) * weight[z];
            }
        };
        Octave octaves_[Octaves];

    public:
        Tile(std::uint64_t seed, int base_x, int base_z) noexcept {
            for (int i = 0; i < Octaves; ++i) {
                const Axis x(base_x, PeriodX, 1 << i);
                const Axis z(base_z, PeriodZ, 1 << i);
                auto& octave = octaves_[i];
                for (int j = 0; j < 16; ++j) {
                    octave.near_row[j] = z.cell[j];
                    octave.weight[j] = z.fraction[j];
                }
                for (int r = 0; r <= z.cell[15] + 1; ++r) {
                    double nodes[columns];
                    for (int c = 0; c <= x.cell[15] + 1; ++c) {
                        nodes[c] = unit_signed(hash2(seed, x.base + c, z.base + r, Salt + i * 131));
                    }
                    for (int j = 0; j < 16; ++j) {
                        const int k = x.cell[j];
                        const double a = nodes[k];
                        octave.along_x[r][j] = a + (nodes[k + 1] - a) * x.fraction[j];
                    }
                }
            }
        }

        double operator()(int lx, int lz) const noexcept {
            double total = 0.0, amplitude = 1.0, norm = 0.0;
            for (const auto& octave : octaves_) {
                total += amplitude * octave.sample(lx, lz);
                norm += amplitude;
                amplitude *= 0.5;
            }
            return total / norm;
        }
    };
};

} // namespace mc::worldgen::noise
