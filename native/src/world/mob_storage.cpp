#include "mob_storage.h"
#include "mob_breeding.h"

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstring>
#include <fstream>
#include <limits>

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
constexpr char kBattle[] = "MCMOBS6\n";
constexpr char kTraits[] = "MCMOBS5\n";
constexpr char kHatched[] = "MCMOBS4\n";
constexpr char kEffects[] = "MCMOBS3\n";
constexpr char kMagic[] = "MCMOBS2\n";
constexpr char kLegacy[] = "MCMOBS1\n";
constexpr std::size_t kMagicBytes = 8;
constexpr std::size_t kNameLimit = 4096;
constexpr std::size_t kMaxSize = 20 + (kNameLimit + 113) * kCapacity;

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

bool valid(const Record& record) {
    const auto& s = record.state;
    return !record.name.empty() && record.name.size() <= kNameLimit &&
        record.name.find('\0') == std::string::npos && record.net_type >= 0 &&
        std::fabs(s.x) <= 30000000 && std::fabs(s.z) <= 30000000 && std::fabs(s.y) <= 4096 &&
        std::isfinite(s.vx) && std::isfinite(s.vy) && std::isfinite(s.vz) &&
        std::isfinite(s.yaw) && std::isfinite(s.pitch) && std::isfinite(s.health) && s.health > 0 &&
        s.age_ticks >= 0 && s.attack_cooldown >= 0 && s.out_of_range_ticks >= 0 && s.glow_ticks >= 0 &&
        s.growth_ticks <= breeding::growth && (!s.growth_ticks || s.hatched) && s.hatched <= 3 &&
        (s.hatched <= 1 || record.name == "chicken") && s.origin <= Origin::end_battle &&
        (s.origin != Origin::end_battle || (record.name == "ender_dragon" && !s.hatched &&
            s.health <= 200 && !s.cooldown && !s.love_ticks && std::abs(s.x) < 16 &&
            std::abs(s.z) < 16 && s.y >= 100 && s.y <= 130)) &&
        (s.origin != Origin::breeding || (s.hatched && breeding::food_tag(record.name))) &&
        s.cooldown <= breeding::cooldown && s.love_ticks <= breeding::love &&
        (!s.growth_ticks || (!s.cooldown && !s.love_ticks)) &&
        (!s.love_ticks || (!s.cooldown && breeding::food(record.name,s.love_item))) &&
        (s.love_ticks || (!s.love_item && s.breeder == std::array<std::uint8_t,16>{}));
}

bool decode(Reader& reader, bool legacy, bool effects, bool hatches, bool traits, Record& record) {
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
} // namespace

std::filesystem::path save_path(const char* world_directory, int dimension) {
    if (!world_directory || !*world_directory || dimension < 0 || dimension > 2) return {};
    std::filesystem::path root(world_directory);
    if (dimension) root /= dimension == 1 ? "DIM-1" : "DIM1";
    return root / "mobs.dat";
}

bool load_records(const std::filesystem::path& path, int dimension, std::vector<Record>& records, bool* defeated) {
    if (path.empty() || !records.empty()) return false;
    if (!std::filesystem::exists(path)) return true;
    const auto size = std::filesystem::file_size(path);
    if (size < kMagicBytes + 4 || size > kMaxSize) return false;
    Bytes bytes(static_cast<std::size_t>(size));
    std::ifstream input(path, std::ios::binary);
    if (!input.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(size))) return false;
    const bool legacy = !std::memcmp(bytes.data(), kLegacy, kMagicBytes);
    const bool battle = !std::memcmp(bytes.data(), kBattle, kMagicBytes);
    const bool traits = battle || !std::memcmp(bytes.data(), kTraits, kMagicBytes);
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
    std::uint8_t killed = 0;
    if (battle && (dimension != 2 || !defeated || !reader.next(killed) || killed > 1)) return false;
    std::uint32_t count;
    if (!reader.next(count) || count > kCapacity) return false;
    std::vector<Record> staged;
    staged.reserve(count);
    for (std::uint32_t i = 0; i < count; ++i) {
        if (!decode(reader, legacy, effects, hatches, traits, staged.emplace_back())) return false;
    }
    if (reader.remaining) return false;
    const auto bound = std::count_if(staged.begin(), staged.end(), [](const Record& r) {
        return r.state.origin == Origin::end_battle;
    });
    if (bound != (battle && !killed ? 1 : 0)) return false;
    if (defeated) *defeated = killed != 0;
    records.swap(staged);
    return true;
}

bool save_records(const std::filesystem::path& path, int dimension, const std::vector<Record>& records, bool defeated) {
    if (path.empty() || records.size() > kCapacity) return false;
    const auto bound = std::count_if(records.begin(), records.end(), [](const Record& r) {
        return r.state.origin == Origin::end_battle;
    });
    const bool battle = defeated || bound;
    if (battle && (dimension != 2 || bound != (defeated ? 0 : 1))) return false;
    if (!battle && records.empty() && dimension && !std::filesystem::exists(path)) return true;
    Bytes bytes;
    bytes.reserve(20 + records.size() * 100);
    const bool traits = battle || std::any_of(records.begin(),records.end(), [](const Record& row){
        const auto& state = row.state;
        return state.cooldown || state.love_ticks || state.origin != (state.hatched ? Origin::egg : Origin::legacy);
    });
    const bool hatches = traits || std::any_of(records.begin(),records.end(),
            [](const Record& row){ return row.state.hatched != 0; });
    const bool effects = hatches || std::any_of(records.begin(),records.end(),
            [](const Record& row){ return row.state.glow_ticks > 0; });
    const char* magic = battle ? kBattle : traits ? kTraits : hatches ? kHatched : effects ? kEffects : kMagic;
    bytes.insert(bytes.end(), magic, magic + kMagicBytes);
    append(bytes, dimension);
    if (battle) append(bytes, static_cast<std::uint8_t>(defeated));
    append(bytes, static_cast<std::uint32_t>(records.size()));
    for (const auto& row : records) {
        if (!valid(row)) return false;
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
    }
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
