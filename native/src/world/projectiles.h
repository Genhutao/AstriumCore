#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <span>
#include <vector>

struct mc_chunk_store;

namespace mc::projectiles {

// The host tick owns projectile state, including admission. Network workers
// only retain the wire IDs of entities published to their connection.
constexpr std::size_t kCapacity = 2048;
constexpr int kGroundLifetime = 1200;
constexpr int kMaxAge = 72000;
constexpr int kArrowType = 6, kPearlType = 44, kBottleType = 48, kSpectralArrowType = 123;
constexpr int kEggType = 39, kSnowballType = 120;
constexpr int kPickup = 1, kCreativePickup = 2, kCritical = 4, kBurning = 8;
constexpr int kGround = 16, kNoGravity = 32, kLeftShooter = 64;
constexpr int kPearl = 128, kCrossbow = 256;
constexpr int kPierceShift = 9, kPierceMask = 127 << kPierceShift;
constexpr int kSpentShift = 16, kSpentMask = 127 << kSpentShift;
constexpr int kSpectral = 1 << 23, kBottle = 1 << 24;
constexpr int kSnowball = 1 << 25, kEgg = 1 << 26, kColdEgg = 1 << 27, kWarmEgg = 1 << 28;
constexpr int kMobShot = 1 << 29, kPotion = 1 << 30;
constexpr int kSplashType = 105, kLingeringType = 106, kCloudType = 3;
constexpr int kSplash = 0, kLingering = 1, kCloud = 2;
constexpr int kThrowableMask = kPearl | kBottle | kSnowball | kEgg | kPotion;
constexpr int kAllFlags = (kCrossbow * 2 - 1) | kPierceMask | kSpentMask | kSpectral |
                          kBottle | kSnowball | kEgg | kColdEgg | kWarmEgg | kMobShot | kPotion;
constexpr std::size_t kWords = 22;
using Words = std::array<std::int64_t, kWords>;
using Uuid = std::array<std::uint8_t, 16>;

// A cloud shares the projectile pool's stable IDs, visibility and persistent
// 22-word record. It is stationary: velocity and arrow collision fields are
// used for cloud settings on disk only, never passed to motion or clipping.
struct PotionCloud {
    float radius{}, radius_step{}, radius_on_use{}, duration_scale{};
    int duration{}, wait_time{}, reapplication_delay{}, duration_on_use{};
};

struct Arrow {
    std::int32_t id{}, dimension{};
    Uuid uuid{}, shooter{};
    double x{}, y{}, z{}, vx{}, vy{}, vz{}, damage{2};
    int flags{}, punch{}, age{}, life{}, block_x{}, block_y{}, block_z{}, state{}, shake{};
    // Upper 32 bits of word 13: spectral duration OR a mob arrow's
    // effect kind. Distinct accessors keep the semantics unambiguous.
    int glow_ticks{}, mob_effect{};
    // Potion projection: base id + 1 in bits 0..5, RGB in 6..29, instant in 30.
    // Word 14 discriminates splash bottles, lingering bottles and clouds.
    int potion_data{}, potion_kind{};
    PotionCloud cloud{};
    // The shooter wire is meaningful during one host session only.
    int mob_owner{};
    // Publication state and removal are deliberately transient.
    bool removed{}, changed{true}, fresh{true}, metadata_dirty{true};
    bool bottle_effect{}, throw_effect{};
    int collector{};
    // The remaining penetration budget survives restart. Wire IDs are specific
    // to a process, and only needed to avoid hitting one body several times.
    std::vector<int> pierced;
    // A cancelled hit consumes no penetration. Ignore only that continuous
    // overlap, allowing the same body to be hit after separation.
    struct Rejected { int target, tick; };
    std::vector<Rejected> rejected;
    bool ignoring(int target, double contact_time) noexcept;
    void reject(int target);
    bool clear_pierce{};
    int pierce_level() const noexcept { return (flags & kPierceMask) >> kPierceShift; }
    int penetrated() const noexcept { return (flags & kSpentMask) >> kSpentShift; }
    bool struck(int target) const noexcept;
    bool penetrate(int target);

    bool grounded() const noexcept { return (flags & kGround) != 0; }
    bool pearl() const noexcept { return (flags & kPearl) != 0; }
    bool bottle() const noexcept { return (flags & kBottle) != 0; }
    bool potion() const noexcept { return (flags & kPotion) != 0; }
    bool area_cloud() const noexcept { return potion() && potion_kind == kCloud; }
    int potion_id() const noexcept { return (potion_data & 63) - 1; }
    int potion_rgb() const noexcept { return (potion_data >> 6) & 0xffffff; }
    bool instant_potion() const noexcept { return (potion_data & (1 << 30)) != 0; }
    bool egg() const noexcept { return (flags & kEgg) != 0; }
    bool snowball() const noexcept { return (flags & kSnowball) != 0; }
    bool breaks_on_impact() const noexcept { return (flags & (kEgg | kSnowball)) != 0; }
    bool throwable() const noexcept { return (flags & kThrowableMask) != 0; }
    bool mob_shot() const noexcept { return (flags & kMobShot) != 0; }
    bool spectral() const noexcept { return (flags & kSpectral) != 0; }
    int type() const noexcept {
        if (potion()) return area_cloud() ? kCloudType : potion_kind == kLingering ? kLingeringType : kSplashType;
        if (egg()) return kEggType;
        if (snowball()) return kSnowballType;
        return pearl() ? kPearlType : bottle() ? kBottleType : spectral() ? kSpectralArrowType : kArrowType;
    }
    Words encode() const noexcept;
};

struct Impact {
    double t{1};
    int x{}, y{}, z{}, face{-1}, state{};
    double plane{};
    bool on_surface{};

    void align(double& px, double& py, double& pz) const noexcept {
        if (!on_surface) return;
        if (face < 2) py = plane;
        else if (face < 4) pz = plane;
        else px = plane;
    }
};

// One reserve/finish pair covers the Bukkit event chain. Callbacks may launch
// another projectile without relocating existing arrows or overbooking the pool.
int reserve();
bool finish(int id, const Words* proposed, int archer = 0);
std::span<Arrow> active() noexcept;
Arrow* by_id(int id) noexcept;
bool update(int id, const Words* update);
struct QueryBox {
    double x0, y0, z0, x1, y1, z1;
    bool anchors;
    bool includes(const Arrow& shot) const noexcept;
};
void snapshot(int dimension, int id, std::vector<std::int64_t>& out, const QueryBox* bounds = nullptr);
void snapshot_uuid(int dimension, std::int64_t high, std::int64_t low, std::vector<std::int64_t>& out);
void compact();
void discard_pearls(const std::uint8_t owner[16]);
int load(const char* world_dir);
int save(const char* world_dir);

// Advances no part of the trajectory when an intervening chunk is unloaded.
// Bottles, eggs and snowballs apply gravity and drag before clipping. No
// acceleration or movement is committed when that segment is not loaded.
bool throwable_sweep(Arrow& a, const mc_chunk_store* store, Impact& hit, bool water);
bool sweep(const Arrow& a, const mc_chunk_store* store, Impact& hit);
double contact(const Arrow& a, double x, double y, double z, double width, double height);
double contact(const Arrow& a, double x, double y, double z, double width, double height, double depth);
void fly(Arrow& a, bool in_water);
void stick(Arrow& a, const Impact& hit);
void unstick(Arrow& a);
} // namespace mc::projectiles
