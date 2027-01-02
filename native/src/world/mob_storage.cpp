#include "mob_storage.h"
#include "mob_breeding.h"
#include "shulker.h"

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstring>
#include <fstream>
#include <limits>
#include <set>

#include "miniz.h"

namespace mc::mobs {
namespace {
// v1 is the original little-endian mobs.dat layout, including health before
// yaw and pitch. v2 adds a dimension, a despawn timer per row and a CRC32.
static_assert(std::endian::native == std::endian::little);
static_assert(sizeof(int) == 4 && sizeof(float) == 4 && sizeof(double) == 8);
// Use the oldest complete format for each dimension. v3 adds spectral
// duration, v4 adds a newborn's age and variant, v5 preserves the exact
// spawn source, parents' cooldown and the active breeding player's UUID.
// v6 adds a single byte after dimension. It lives in the same atomic,
// checksummed file as the dragon, never in a separately committed flag.
// v7 appends End structures, crystals, ritual and a pending kill reward to
// those same records. The defeated bit denotes absence after a kill, while
// previous is independent and remains true during repeated fights.
// v8 carries remaining fire, plus creeper settings when non-default.
// The header distinguishes v5, v6 and v7 payloads without an empty arena.
// v9 extends the per-row flags with a sparse trio of tipped-arrow
// timers. v10 adds an account UUID and remaining anger for neutral mobs.
// Continue to select the oldest format capable of storing the active state.
// v12 adds a sparse array only for effects that do not fit the v9 record.
// Ordinary arrows still round trip through the original bounded v9 fields.
// V13 uses a separate row bit for command/plugin timers (flags, infinite,
// nonstandard durations and levels). V9/V12 encodings remain byte-identical.
constexpr char kCommands[] = "MCMOB13\n";
// Version 14 reserves origin 7 for verified potion offspring. The shape of
// each row is unchanged. Never reinterpret an invalid earlier origin as valid.
constexpr char kTrial[] = "MCMOB14\n";
// V16 stores Wither charge and portal policy. Ephemeral entity numbers and
// attack targets are never saved. The V15 house ledger can coexist with it.
constexpr char kWither[] = "MCMOB16\n";
// V17 appends a non-empty bit mask of occupied or exhausted city sites to
// the V16 payload. Persist deaths and plugin vetoes in the same transaction.
constexpr char kEndCity[] = "MCMOB17\n";
constexpr char kShip[] = "MCMOB18\n";
constexpr char kVillagers[] = "MCMOB15\n";
constexpr char kPotions[] = "MCMOB12\n";
constexpr char kHead[] = "MCMOB11\n";
constexpr char kAngry[] = "MCMOB10\n";
constexpr char kTipped[] = "MCMOBS9\n";
constexpr char kCombat[] = "MCMOBS8\n";
constexpr char kArena[] = "MCMOBS7\n";
constexpr char kBattle[] = "MCMOBS6\n";
constexpr char kTraits[] = "MCMOBS5\n";
constexpr char kHatched[] = "MCMOBS4\n";
constexpr char kEffects[] = "MCMOBS3\n";
constexpr char kMagic[] = "MCMOBS2\n";
constexpr char kLegacy[] = "MCMOBS1\n";
constexpr std::size_t kMagicBytes = 8;
constexpr std::size_t kNameLimit = 4096;
constexpr std::size_t kMaxSize = 128 + (kNameLimit + 164 + 7 * PotionTimers::count + max_head_bytes) * kCapacity + 26 * end::kMaxCrystals + 56 * end::kMaxBreaths;

constexpr std::size_t kMaxVillageSize = kMaxSize + 14 + villager::max_sites * 9 +
        kCapacity * (villager::max_book + 64);

struct Reader {
    const std::uint8_t* current;
    std::size_t remaining;

    template <class T>
    bool next(T& value) noexcept {
        if (remaining < sizeof(T)) return false;
        std::memcpy(&value, current, sizeof(T));
        current += sizeof(T);
        remaining -= sizeof(T);
        return true;
    }
};

using Bytes = std::vector<std::uint8_t>;

template <class T>
void append(Bytes& bytes, const T& value) {
    const auto* data = reinterpret_cast<const std::uint8_t*>(&value);
    bytes.insert(bytes.end(), data, data + sizeof(T));
}

#include "villager_storage.inl"

bool valid(const Record& record) {
    const auto& s = record.state;
    return !record.name.empty() && record.name.size() <= kNameLimit &&
        record.name.find('\0') == std::string::npos && record.net_type >= 0 &&
        std::fabs(s.x) <= 30000000 && std::fabs(s.z) <= 30000000 && std::fabs(s.y) <= 4096 &&
        std::isfinite(s.vx) && std::isfinite(s.vy) && std::isfinite(s.vz) &&
        std::isfinite(s.yaw) && std::isfinite(s.pitch) && std::isfinite(s.health) && s.health > 0 &&
        s.anger_ticks>=0 && s.anger_ticks<=780 &&
        (!s.anger_ticks || record.name=="enderman" || record.name=="zombified_piglin") &&
        // A live timer without a UUID records universal anger.
        (s.anger_ticks || s.anger_target==std::array<std::uint8_t,16>{}) &&
        s.age_ticks >= 0 && s.attack_cooldown >= 0 && s.out_of_range_ticks >= 0 && s.glow_ticks >= 0 &&
        s.fire_ticks >= 0 && s.head.valid() && s.tipped.valid() && s.explosive.valid() && (!s.explosive.changed() || record.name=="creeper") &&
        s.growth_ticks <= breeding::growth && (!s.growth_ticks || s.hatched) && s.hatched <= 3 &&
        (s.hatched <= 1 || record.name == "chicken") && s.origin <= Origin::end_city &&
        (s.origin != Origin::end_city || (record.name=="shulker" && record.net_type==shulker::type &&
            !s.hatched && !s.cooldown && !s.love_ticks && s.health<=shulker::max_health)) &&
        (s.origin != Origin::build_wither || (record.name=="wither" && record.net_type==wither::type &&
            !s.hatched && !s.cooldown && !s.love_ticks && s.health<=wither::max_health)) &&
        (s.origin != Origin::village || (record.name == "villager" && record.net_type == villager::type &&
            !s.hatched && !s.love_ticks && !s.cooldown)) &&
        (s.origin != Origin::potion || (!s.hatched && !s.cooldown && !s.love_ticks &&
            ((record.name == "silverfish" && record.net_type == 114 && s.health <= 8) ||
             (record.name == "slime" && record.net_type == 117 && s.health <= 4)))) &&
        (s.origin != Origin::spawner || (record.name == "blaze" && !s.hatched &&
            !s.love_ticks && !s.cooldown)) &&
        (s.origin != Origin::end_battle || (record.name == "ender_dragon" && !s.hatched &&
            s.health <= 200 && !s.cooldown && !s.love_ticks && std::abs(s.x) < 128 &&
            std::abs(s.z) < 128 && s.y >= 32 && s.y <= 192)) &&
        (s.origin != Origin::breeding || (s.hatched && breeding::food_tag(record.name))) &&
        s.cooldown <= breeding::cooldown && s.love_ticks <= breeding::love &&
        (!s.growth_ticks || (!s.cooldown && !s.love_ticks)) &&
        (!s.love_ticks || (!s.cooldown && breeding::food(record.name,s.love_item))) &&
        (s.love_ticks || (!s.love_item && s.breeder == std::array<std::uint8_t,16>{}));
}

bool decode(Reader& reader, bool legacy, bool effects, bool hatches, bool traits, bool combat, bool tipped, bool angry, bool gear, bool potions, bool commands, Record& record) {
    std::uint16_t length;
    if (!reader.next(length) || !length || length > kNameLimit || reader.remaining < length) return false;
    record.name.assign(reinterpret_cast<const char*>(reader.current), length);
    reader.current += length;
    reader.remaining -= length;
    auto& s = record.state;
    std::uint8_t grounded;
    if (!reader.next(record.net_type) || !reader.next(s.x) || !reader.next(s.y) || !reader.next(s.z) ||
        !reader.next(s.vx) || !reader.next(s.vy) || !reader.next(s.vz) || !reader.next(s.health) ||
        !reader.next(s.yaw) || !reader.next(s.pitch) || !reader.next(s.age_ticks) ||
        !reader.next(s.attack_cooldown) || !reader.next(grounded) || grounded > 1 ||
        (!legacy && !reader.next(s.out_of_range_ticks)) || (effects && !reader.next(s.glow_ticks))) return false;
    if (hatches && (!reader.next(s.growth_ticks) || !reader.next(s.hatched))) return false;
    if (traits) {
        if (!reader.next(s.origin) || !reader.next(s.cooldown) || !reader.next(s.love_ticks) ||
                !reader.next(s.love_item) || !reader.next(s.breeder)) return false;
    } else if (s.hatched) {
        s.origin = Origin::egg;
    }
    if (combat) {
        std::uint8_t special{};
        if (!reader.next(s.fire_ticks) || !reader.next(special) || special>(commands ? 63 : potions ? 31 : gear ? 15 : angry ? 7 : tipped ? 3 : 1)) return false;
        if (special&1) {
            std::uint8_t flags{};
            auto& c=s.explosive;
            if (record.name!="creeper" || !reader.next(c.length) || !reader.next(c.elapsed) ||
                !reader.next(c.radius) || !reader.next(flags) || flags>3) return false;
            c.powered=(flags&1)!=0;
            c.ignited=(flags&2)!=0;
        }
        if (special & 2) {
            if (special & (16 | 32)) return false;
            for (int id : {PotionTimers::slowness, PotionTimers::poison, PotionTimers::weakness}) {
                std::uint16_t ticks{};
                if (!reader.next(ticks) || (ticks && !s.tipped.put(id, ticks, 0))) return false;
            }
            if (!s.tipped.active || s.tipped.extended()) return false;
        }
        if (special & 32) {
            std::uint8_t count{};
            if ((special & 16) || !reader.next(count) || !count || count > PotionTimers::count) return false;
            for (int i = 0; i < count; ++i) {
                PotionState row{};
                if (!reader.next(row.id) || !reader.next(row.amplifier) || !reader.next(row.flags) ||
                    !reader.next(row.ticks) || s.tipped.has(row.id) || !s.tipped.set(row)) return false;
            }
            if (!s.tipped.wide() || (s.glow_ticks && s.tipped.has(PotionTimers::glowing))) return false;
        }
        if (special & 16) {
            std::uint8_t count{};
            if (!reader.next(count) || !count || count > PotionTimers::count) return false;
            for (int i = 0; i < count; ++i) {
                std::uint8_t id{}, amplifier{};
                std::uint16_t ticks{};
                if (!reader.next(id) || !reader.next(amplifier) || !reader.next(ticks) ||
                    id >= PotionTimers::count || s.tipped.has(id) ||
                    !s.tipped.put(id, ticks, amplifier)) return false;
            }
        }
        if ((special&4) && (!reader.next(s.anger_ticks) || !s.anger_ticks ||
                            !reader.next(s.anger_target))) return false;
        if (special&8) {
            std::uint16_t size{};
            if (!reader.next(s.head.sunlight) || !reader.next(size) ||
                size>max_head_bytes || size>reader.remaining || (!size && s.head.sunlight<0)) return false;
            if (size) {
                s.head.item=std::make_shared<const HeadBytes>(reader.current,reader.current+size);
                reader.current+=size;
                reader.remaining-=size;
            }
        }
    }
    s.on_ground = grounded != 0;
    return valid(record);
}

void encode(Bytes& bytes, const Record& record) {
    const auto& s = record.state;
    append(bytes, static_cast<std::uint16_t>(record.name.size()));
    bytes.insert(bytes.end(), record.name.begin(), record.name.end());
    append(bytes, record.net_type);
    for (const double v : {s.x, s.y, s.z, s.vx, s.vy, s.vz, s.health}) append(bytes, v);
    append(bytes, s.yaw);
    append(bytes, s.pitch);
    append(bytes, s.age_ticks);
    append(bytes, s.attack_cooldown);
    append(bytes, static_cast<std::uint8_t>(s.on_ground));
    append(bytes, s.out_of_range_ticks);
}
bool decode_arena(Reader& reader, end::Arena& state) {
    std::uint8_t flags;
    std::uint16_t count;
    auto& death = state.death;
    if (!reader.next(flags) || flags > 63 || !reader.next(state.gateways) ||
        !reader.next(state.phase) || !reader.next(state.elapsed) ||
        !reader.next(death.remaining) || !reader.next(count) || count > end::kMaxCrystals) return false;
    state.previous = (flags & 1) != 0;
    state.podium = (flags & 2) != 0;
    state.open = (flags & 4) != 0;
    state.seeded = (flags & 8) != 0;
    state.check_ritual = (flags & 16) != 0;
    state.crystals.resize(count);
    for (auto& c : state.crystals) {
        if (!reader.next(c.x) || !reader.next(c.y) || !reader.next(c.z) ||
            !reader.next(c.flags) || !reader.next(c.origin) ||
            !reader.next(c.bx) || !reader.next(c.by) || !reader.next(c.bz)) return false;
    }
    if (flags & 32) {
        std::uint8_t n;
        if (!reader.next(n) || !n || n > end::kMaxBreaths) return false;
        state.breaths.resize(n);
        for (auto& b : state.breaths)
            if (!reader.next(b.kind) || !reader.next(b.age) || !reader.next(b.radius) ||
                !reader.next(b.x) || !reader.next(b.y) || !reader.next(b.z) ||
                !reader.next(b.vx) || !reader.next(b.vy) || !reader.next(b.vz)) return false;
    }
    return !death.remaining || (reader.next(death.x) && reader.next(death.y) && reader.next(death.z) &&
        reader.next(death.yaw) && reader.next(death.xp) && reader.next(death.attacker) && reader.next(death.source));
}

void encode_arena(Bytes& bytes, const end::Arena& state) {
    const auto& death = state.death;
    append(bytes, static_cast<std::uint8_t>(static_cast<unsigned>(state.previous) | (state.podium << 1) | (state.open << 2) |
                                          (state.seeded << 3) | (state.check_ritual << 4) |
                                          (!state.breaths.empty() << 5)));
    append(bytes, state.gateways);
    append(bytes, state.phase);
    append(bytes, state.elapsed);
    append(bytes, death.remaining);
    append(bytes, static_cast<std::uint16_t>(state.crystals.size()));
    for (const auto& c : state.crystals) {
        append(bytes,c.x); append(bytes,c.y); append(bytes,c.z);
        append(bytes,c.flags); append(bytes,c.origin);
        append(bytes,c.bx); append(bytes,c.by); append(bytes,c.bz);
    }
    if (!state.breaths.empty()) {
        append(bytes,static_cast<std::uint8_t>(state.breaths.size()));
        for (const auto& b : state.breaths) {
            append(bytes,b.kind); append(bytes,b.age); append(bytes,b.radius);
            append(bytes,b.x); append(bytes,b.y); append(bytes,b.z);
            append(bytes,b.vx); append(bytes,b.vy); append(bytes,b.vz);
        }
    }
    if (!death.remaining) return;
    append(bytes,death.x); append(bytes,death.y); append(bytes,death.z);
    append(bytes,death.yaw); append(bytes,death.xp);
    append(bytes,death.attacker); append(bytes,death.source);
}
} // namespace

std::filesystem::path save_path(const char* world_directory, int dimension) {
    if (!world_directory || !*world_directory || dimension < 0 || dimension > 2) return {};
    std::filesystem::path root(world_directory);
    if (dimension) root /= dimension == 1 ? "DIM-1" : "DIM1";
    return root / "mobs.dat";
}

bool load_records(const std::filesystem::path& path, int dimension, std::vector<Record>& records, bool* defeated,
                  end::Arena* arena, villager::Settlements* settlements) {
    if (path.empty() || !records.empty()) return false;
    if (!std::filesystem::exists(path)) return true;
    const auto size = std::filesystem::file_size(path);
    if (size < kMagicBytes + 4 || size > kMaxVillageSize) return false;
    std::ifstream input(path, std::ios::binary);
    if (size > kMaxSize) {
        char magic[kMagicBytes];
        if (!input.read(magic,kMagicBytes) ||
            (std::memcmp(magic,kVillagers,kMagicBytes) && std::memcmp(magic,kWither,kMagicBytes) &&
             std::memcmp(magic,kEndCity,kMagicBytes) && std::memcmp(magic,kShip,kMagicBytes))) return false;
        input.seekg(0);
    }
    Bytes bytes(static_cast<std::size_t>(size));
    if (!input.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(size))) return false;
    const bool legacy = !std::memcmp(bytes.data(), kLegacy, kMagicBytes);
    const bool ship = !std::memcmp(bytes.data(), kShip, kMagicBytes);
    const bool city = ship || !std::memcmp(bytes.data(), kEndCity, kMagicBytes);
    const bool bosses = city || !std::memcmp(bytes.data(), kWither, kMagicBytes);
    const bool village = bosses || !std::memcmp(bytes.data(), kVillagers, kMagicBytes);
    const bool trial = village || !std::memcmp(bytes.data(), kTrial, kMagicBytes);
    const bool commands = trial || !std::memcmp(bytes.data(), kCommands, kMagicBytes);
    const bool potions = commands || !std::memcmp(bytes.data(), kPotions, kMagicBytes);
    const bool gear = potions || !std::memcmp(bytes.data(), kHead, kMagicBytes);
    const bool angry = gear || !std::memcmp(bytes.data(), kAngry, kMagicBytes);
    const bool tipped = angry || !std::memcmp(bytes.data(), kTipped, kMagicBytes);
    const bool combat = tipped || !std::memcmp(bytes.data(), kCombat, kMagicBytes);
    bool extended = !std::memcmp(bytes.data(), kArena, kMagicBytes);
    bool battle = extended || !std::memcmp(bytes.data(), kBattle, kMagicBytes);
    const bool traits = combat || battle || !std::memcmp(bytes.data(), kTraits, kMagicBytes);
    const bool hatches = traits || !std::memcmp(bytes.data(), kHatched, kMagicBytes);
    const bool effects = hatches || !std::memcmp(bytes.data(), kEffects, kMagicBytes);
    Reader reader{bytes.data() + kMagicBytes, bytes.size() - kMagicBytes};
    if (!legacy) {
        if ((!effects && std::memcmp(bytes.data(), kMagic, kMagicBytes) != 0) || reader.remaining < 12) return false;
        std::uint32_t expected;
        std::memcpy(&expected, bytes.data() + bytes.size() - sizeof(expected), sizeof(expected));
        if (mz_crc32(MZ_CRC32_INIT, bytes.data(), bytes.size() - sizeof(expected)) != expected) return false;
        reader.remaining -= sizeof(expected);
        int stored_dimension;
        if (!reader.next(stored_dimension) || stored_dimension != dimension) return false;
    }
    if (combat) {
        std::uint8_t payload{};
        if (!reader.next(payload) || payload<5 || payload>7) return false;
        extended=payload==7;
        battle=payload>=6;
    }
    std::uint8_t killed = 0;
    if (extended && !arena) return false;
    if (battle && ((!extended && dimension != 2) || !defeated || !reader.next(killed) || killed > 1)) return false;
    std::uint32_t count;
    if (!reader.next(count) || count > kCapacity) return false;
    std::vector<Record> staged;
    staged.reserve(count);
    for (std::uint32_t i = 0; i < count; ++i) {
        if (!decode(reader, legacy, effects, hatches, traits, combat, tipped, angry, gear, potions, commands, staged.emplace_back())) return false;
        if (!trial && staged.back().state.origin == Origin::potion) return false;
        if (!village && staged.back().state.origin == Origin::village) return false;
        if (village && !read_villager(reader,staged.back())) return false;
        auto& row=staged.back();
        if (!city && row.state.origin==Origin::end_city) return false;
        if (!bosses && row.state.origin==Origin::build_wither) return false;
        if (row.name=="wither") {
            if (row.net_type!=wither::type || row.state.health>wither::max_health) return false;
            row.state.boss=std::make_shared<wither::Controller>();
            if (bosses) {
                auto& boss=*row.state.boss;
                std::uint8_t portal{};
                if (!reader.next(boss.meta.ticks) || boss.meta.ticks<0 ||
                    !reader.next(portal) || portal>1) return false;
                boss.portal=portal!=0;
            }
        } else if (bosses && row.net_type==wither::type) return false;
    }
    villager::Settlements houses;
    if (village && (!settlements || !read_houses(reader,houses) || !valid_villagers(staged,dimension,houses))) return false;
    end::Arena staged_arena;
    if (extended && !decode_arena(reader, staged_arena)) return false;
    std::uint16_t city_sites{};
    end::ShipFrame frame;
    if (ship) {
        std::uint8_t flags{};
        if (!reader.next(flags) || !end::ShipFrame::unpack(flags,dimension,frame)) return false;
    }
    if (city) {
        const auto live = std::count_if(staged.begin(), staged.end(), [](const Record& row) {
            return row.state.origin == Origin::end_city;
        });
        if (!arena || !reader.next(city_sites) || (!ship && !city_sites) ||
            !shulker::ledger_ok(city_sites, dimension, static_cast<unsigned>(live))) return false;
    }
    if (reader.remaining) return false;
    const auto bound = std::count_if(staged.begin(), staged.end(), [](const Record& r) {
        return r.state.origin == Origin::end_battle;
    });
    if (extended) {
        if (bound > 1 || !staged_arena.valid(dimension,killed != 0,bound != 0)) return false;
        if (killed && staged_arena.previous && !staged_arena.podium && !staged_arena.seeded &&
            !staged_arena.death.remaining) staged_arena.legacy = true;
        *arena = std::move(staged_arena);
    } else {
        if (bound != (battle && !killed ? 1 : 0)) return false;
        if (battle && arena) {
            *arena = {};
            arena->legacy = true;
            arena->previous = killed != 0;
        }
    }
    if (arena) {
        arena->city_sites = city_sites;
        arena->ship_frame = frame;
    }
    if (defeated) *defeated = killed != 0;
    if (settlements) *settlements = std::move(houses);
    records.swap(staged);
    return true;
}

bool save_records(const std::filesystem::path& path, int dimension, const std::vector<Record>& records, bool defeated,
                  const end::Arena* arena, const villager::Settlements* settlements) {
    if (path.empty() || records.size() > kCapacity) return false;
    const auto bound = std::count_if(records.begin(), records.end(), [](const Record& r) {
        return r.state.origin == Origin::end_battle;
    });
    const bool extended = arena && arena->persistent();
    const bool battle = extended || defeated || bound;
    if (extended) {
        if (bound > 1 || !arena->valid(dimension, defeated, bound != 0)) return false;
    } else if (battle && (dimension != 2 || bound != (defeated ? 0 : 1))) return false;
    const auto city_sites = arena ? arena->city_sites : std::uint16_t{};
    if (arena && !arena->ship_frame.valid(dimension)) return false;
    const auto ship = arena ? arena->ship_frame.pack() : std::uint8_t{};
    const auto inhabitants = std::count_if(records.begin(),records.end(),[](const Record& row) {
        return row.state.origin == Origin::end_city;
    });
    if (!shulker::ledger_ok(city_sites,dimension,static_cast<unsigned>(inhabitants))) return false;
    if (!ship && !city_sites && !battle && records.empty() && dimension && !std::filesystem::exists(path)) return true;
    Bytes bytes;
    bytes.reserve(20 + records.size() * 100);
    const bool bosses=ship || city_sites || std::any_of(records.begin(), records.end(), [](const Record& row) {
        return row.state.boss && (row.state.origin==Origin::build_wither ||
               row.state.boss->meta.ticks || row.state.boss->portal);
    });
    const bool village = bosses || (settlements && settlements->persistent());
    if (village && !settlements) return false;
    if (village && !valid_villagers(records,dimension,*settlements)) return false;
    const bool trial = village || std::any_of(records.begin(), records.end(), [](const Record& row) {
        return row.state.origin == Origin::potion;
    });
    const bool commands = trial || std::any_of(records.begin(), records.end(), [](const Record& row) {
        return row.state.tipped.wide();
    });
    const bool potions = commands || std::any_of(records.begin(), records.end(), [](const Record& row) {
        return row.state.tipped.extended();
    });
    const bool gear = potions || std::any_of(records.begin(),records.end(),[](const Record& row) {
        return row.state.head.changed();
    });
    const bool angry = gear || std::any_of(records.begin(),records.end(),[](const Record& row) {
        return row.state.anger_ticks!=0;
    });
    const bool tipped = angry || std::any_of(records.begin(),records.end(),[](const Record& row) {
        return row.state.tipped.packed()!=0;
    });
    const bool combat = tipped || std::any_of(records.begin(), records.end(), [](const Record& row) {
        return row.state.fire_ticks || row.state.explosive.changed();
    });
    const bool traits = combat || battle || std::any_of(records.begin(),records.end(), [](const Record& row){
        const auto& state = row.state;
        return state.cooldown || state.love_ticks || state.origin != (state.hatched ? Origin::egg : Origin::legacy);
    });
    const bool hatches = traits || std::any_of(records.begin(),records.end(),
            [](const Record& row){ return row.state.hatched != 0; });
    const bool effects = hatches || std::any_of(records.begin(),records.end(),
            [](const Record& row){ return row.state.glow_ticks > 0; });
    const char* magic = ship ? kShip : city_sites ? kEndCity : bosses ? kWither : village ? kVillagers : trial ? kTrial : commands ? kCommands : potions ? kPotions : gear ? kHead : angry ? kAngry : tipped ? kTipped : combat ? kCombat : extended ? kArena : battle ? kBattle : traits ? kTraits : hatches ? kHatched : effects ? kEffects : kMagic;
    bytes.insert(bytes.end(), magic, magic + kMagicBytes);
    append(bytes, dimension);
    if (combat) append(bytes,static_cast<std::uint8_t>(extended ? 7 : battle ? 6 : 5));
    if (battle) append(bytes, static_cast<std::uint8_t>(defeated));
    append(bytes, static_cast<std::uint32_t>(records.size()));
    for (const auto& row : records) {
        if (!valid(row) || (!village && (row.state.villager_data || row.state.origin == Origin::village))) return false;
        encode(bytes, row);
        if (effects) append(bytes, row.state.glow_ticks);
        if (hatches) {
            append(bytes, row.state.growth_ticks);
            append(bytes, row.state.hatched);
        }
        if (traits) {
            append(bytes, row.state.origin);
            append(bytes, row.state.cooldown);
            append(bytes, row.state.love_ticks);
            append(bytes, row.state.love_item);
            append(bytes, row.state.breeder);
        }
        if (combat) {
            const auto& c=row.state.explosive;
            append(bytes,row.state.fire_ticks);
            const auto& effect=row.state.tipped;
            append(bytes,static_cast<std::uint8_t>((c.changed()?1:0)|(effect.wide()?32:effect.extended()?16:effect.active?2:0)|
                                                   (row.state.anger_ticks?4:0)|(row.state.head.changed()?8:0)));
            if (c.changed()) {
                append(bytes,c.length);
                append(bytes,c.elapsed);
                append(bytes,c.radius);
                append(bytes,static_cast<std::uint8_t>((c.powered ? 1 : 0)|(c.ignited ? 2 : 0)));
            }
            if (effect.extended()) {
                const bool wide = effect.wide();
                append(bytes, static_cast<std::uint8_t>(effect.entries.size()));
                for (const auto& entry : effect.entries) {
                    append(bytes, entry.id);
                    append(bytes, entry.amplifier);
                    if (wide) {
                        append(bytes, entry.flags);
                        append(bytes, entry.ticks);
                    } else append(bytes, static_cast<std::uint16_t>(entry.ticks));
                }
            } else if (effect.active) {
                append(bytes, effect.duration16(PotionTimers::slowness));
                append(bytes, effect.duration16(PotionTimers::poison));
                append(bytes, effect.duration16(PotionTimers::weakness));
            }
            if (row.state.anger_ticks) {
                append(bytes,row.state.anger_ticks);
                append(bytes,row.state.anger_target);
            }
            const auto& head=row.state.head;
            if (head.changed()) {
                append(bytes,head.sunlight);
                append(bytes,static_cast<std::uint16_t>(head.item ? head.item->size() : 0));
                if (head.item) bytes.insert(bytes.end(),head.item->begin(),head.item->end());
            }
        }
        if (row.state.villager_data) write_villager(bytes,*row.state.villager_data);
        if ((row.name=="wither")!=!!row.state.boss || (row.net_type==wither::type)!=!!row.state.boss) return false;
        if (bosses && row.state.boss) {
            if (row.state.boss->meta.ticks<0 || row.state.health>wither::max_health) return false;
            append(bytes,row.state.boss->meta.ticks);
            append(bytes,static_cast<std::uint8_t>(row.state.boss->portal));
        }
    }
    if (village) write_houses(bytes,*settlements);
    if (extended) encode_arena(bytes,*arena);
    if (ship) append(bytes,ship);
    if (ship || city_sites) append(bytes,city_sites);
    append(bytes, static_cast<std::uint32_t>(mz_crc32(MZ_CRC32_INIT, bytes.data(), bytes.size())));
    std::filesystem::create_directories(path.parent_path());
    auto tmp = path;
    tmp += ".tmp";
    std::ofstream stream(tmp, std::ios::binary | std::ios::trunc);
    if (!stream.write(reinterpret_cast<const char*>(bytes.data()),
                      static_cast<std::streamsize>(bytes.size()))) return false;
    stream.close();
    if (!stream) return false;
    // Leave the previous generation untouched on a failed write or rename.
    std::filesystem::rename(tmp, path);
    return true;
}

} // namespace mc::mobs
