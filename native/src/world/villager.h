#pragma once

#include <array>
#include <cstdint>
#include <map>
#include <memory>
#include <utility>
#include <vector>

namespace mc::mobs::villager {

inline constexpr int type = 139;
inline constexpr int no_job = 0, farmer = 5, nitwit = 11;
inline constexpr int kinds = 7, professions = 15;
inline constexpr int plains = 2;
inline constexpr std::size_t max_book = 256 * 1024;
inline constexpr std::size_t max_sites = 131072;
inline constexpr std::uint64_t uuid_prefix = 0x4d4356494c4c4000ULL;
inline constexpr std::uint64_t id_limit = 0x3fffffffffffffffULL;
inline constexpr std::uint64_t variant = 0x8000000000000000ULL;
using Bytes = std::vector<std::uint8_t>;

struct Site {
    int x{}, y{-4096}, z{};
    bool assigned() const noexcept { return y != -4096; }
    bool valid() const noexcept {
        return assigned() ? x >= -30000000 && x <= 30000000 && z >= -30000000 && z <= 30000000 &&
                            y >= -64 && y < 320 : x == 0 && z == 0;
    }
    bool operator==(const Site&) const = default;
};

struct Settlements {
    // Monotonic id reservation also survives removal of the last villager.
    std::uint64_t last_id{};
    std::map<std::pair<int,int>,std::uint8_t> houses;
    bool persistent() const noexcept { return last_id || !houses.empty(); }
    bool valid(int dimension) const noexcept {
        if (last_id > id_limit || houses.size() > max_sites || (dimension && !houses.empty())) return false;
        for (const auto& [chunk,mask] : houses) {
            if (chunk.first < -1875000 || chunk.first > 1875000 ||
                chunk.second < -1875000 || chunk.second > 1875000 || !mask || mask > 3) return false;
        }
        return true;
    }
};

// Only villagers allocate a profile. Both the immutable trade blob and profile
// move with the mob through dense-row compaction, unload and activation.
struct Profile {
    std::uint64_t id{}, revision{};
    int trader{};
    std::uint8_t shake{}; // visual timer, not a saved trade mutation
    std::uint8_t kind{plains}, job{}, level{1};
    int xp{}, restocks{};
    std::int64_t work_day{-1}, restock_after{};
    Site station, bed;
    Site candidate; // transient destination before the workstation is reached
    std::uint64_t retry{}, next_search{};
    int candidate_job{};
    Site blocked;
    std::uint64_t give_up{}, retry_blocked{};
    std::shared_ptr<const Bytes> book;
    bool valid() const noexcept {
        return id && id <= id_limit && kind < kinds && job < professions && level >= 1 && level <= 5 &&
               xp >= 0 && restocks >= 0 && work_day >= -1 && restock_after >= 0 &&
               station.valid() && bed.valid() && (!book || (!book->empty() && book->size() <= max_book));
    }
};

struct Visit {
    std::uint64_t expiry{};
    int x{}, z{};
};

struct Action {
    std::uint32_t wire{};
    std::uint64_t revision{};
    int job{}; // 0 loses a site, -1 requests restock
    Site site;
};

struct District {
    std::array<Visit,128> visited{};
    std::uint64_t cursor{}, tick{};
    int scan_budget{}, next_slot{512}, first_slot{};
    std::int64_t time{};
    std::vector<Action> tasks;
};

struct Appearance {
    std::uint64_t id{};
    std::uint8_t dimension{}, kind{plains}, job{}, level{1}, shake{};
    bool operator==(const Appearance&) const = default;
    void uuid(std::uint8_t out[16]) const noexcept {
        const auto high = uuid_prefix | dimension;
        const auto low = variant | id;
        for (int i = 0; i < 8; ++i) {
            out[i] = static_cast<std::uint8_t>(high >> (56-8*i));
            out[i+8] = static_cast<std::uint8_t>(low >> (56-8*i));
        }
    }
};

using Career = int(*)(int dimension, int wire, int job);
using Work = void(*)(int dimension, int wire, bool restock);
void settle(int dimension, Career career, Work work);
Appearance appearance(std::uint32_t wire);
const Profile* read(int dimension, std::uint32_t wire);
int wire_for(int dimension, std::uint64_t high, std::uint64_t low);
std::uint64_t edit(int dimension, std::uint32_t wire, std::uint64_t revision,
                   int kind, int job, int level, int xp, int restocks, Bytes* book);
// 0 = HOME, 1 = JOB_SITE, 2 = POTENTIAL_JOB_SITE. Actions read, set, clear.
bool memory(int dimension,std::uint32_t wire,int key,int action,Site& pos);
bool shake(int dimension, std::uint32_t wire);
bool trading(int dimension, std::uint32_t wire, int player);

} // namespace mc::mobs::villager
