#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

struct mc_chunk_store;

namespace mc::roses {
bool active(mc_chunk_store* store);
std::uint32_t sections(const mc_chunk_store* store, int cx, int cz) noexcept;
bool present(const mc_chunk_store* store, int x, int y, int z) noexcept;

// Bukkit scale reaches 16. Do not cross JNI for the exact pose and scale
// unless a section overlapping even the largest player contains a rose.
inline bool near_player(const mc_chunk_store* store, double x, double y, double z) {
    if (!(std::abs(x) <= 30000064 && std::abs(z) <= 30000064 && y > -93. && y < 320.)) return false;
    const auto low = ((std::max)(-64,static_cast<int>(std::floor(y)))+64)>>4;
    const auto high = ((std::min)(319,static_cast<int>(std::floor(y+29.)))+64)>>4;
    const auto mask = (std::uint32_t{2}<<high) - (std::uint32_t{1}<<low);
    const int bx = static_cast<int>(std::floor(x));
    const int bz = static_cast<int>(std::floor(z));
    for (int cx=(bx-5)>>4; cx<=((bx+5)>>4); ++cx)
        for (int cz=(bz-5)>>4; cz<=((bz+5)>>4); ++cz)
            if (sections(store,cx,cz) & mask) return true;
    return false;
}

// Match integer cells overlapped by the entity volume, including contacts
// where the feet center remains outside the flower's column.
template<typename Visit>
void for_each(const mc_chunk_store* store, double x, double y, double z,
              double width, double height, Visit&& visit) {
    if (!(width > 0 && width <= 64 && height > 0 && height <= 128 &&
          std::abs(x) <= 30000064 && std::abs(z) <= 30000064 && y > -64.-height && y < 320.)) return;
    constexpr double epsilon = 1.e-5;
    const auto lo = [epsilon](double a) { return static_cast<int>(std::floor(a + epsilon)); };
    const auto hi = [epsilon](double a) { return static_cast<int>(std::floor(a - epsilon)); };
    int x0 = lo(x-width*.5), x1 = hi(x+width*.5);
    int z0 = lo(z-width*.5), z1 = hi(z+width*.5);
    int y0 = (std::max)(-64,lo(y)), y1 = (std::min)(319,hi(y+height));
    if (y0 > y1) return;
    const auto low = (y0+64) >> 4, high = (y1+64) >> 4;
    const auto mask = (std::uint32_t{2}<<high) - (std::uint32_t{1}<<low);
    for (int cx = x0>>4; cx <= (x1>>4); ++cx) {
        for (int cz = z0>>4; cz <= (z1>>4); ++cz) {
            const auto known = sections(store,cx,cz) & mask;
            if (!known) continue;
            for (int by = y0; by <= y1; ++by) {
                if (!(known & (std::uint32_t{1} << ((by+64)>>4)))) continue;
                for (int bx = (std::max)(cx*16,x0); bx <= (std::min)(cx*16+15,x1); ++bx)
                    for (int bz = (std::max)(cz*16,z0); bz <= (std::min)(cz*16+15,z1); ++bz)
                        if (present(store,bx,by,bz) && !visit(bx,by,bz)) return;
            }
        }
    }
}
} // namespace mc::roses
