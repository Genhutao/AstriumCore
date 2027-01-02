#include "protocol_compat.h"

#include <algorithm>
#include <fstream>
#include <string_view>

#include "sha256_bytes.h"

namespace mc::net::protocol_compat {
namespace {
struct Profile {
    int protocol;
    std::size_t size;
    std::string_view digest, magic;
    std::array<int, static_cast<unsigned>(Registry::count)> counts;
};
constexpr decltype(Profile::counts) early_counts{
    975, 107, 985, 0, 74, 32, 0, 38, 763, 17104, 33, 24, 13, 72, 0, 43, 174, 92, 47};
constexpr decltype(Profile::counts) classic_counts{
    976, 108, 992, 0, 74, 32, 0, 38, 763, 17112, 33, 24, 13, 72, 0, 44, 174, 92, 48};
constexpr std::array profiles{
    Profile{735, 220802, "9fe38a77d9f8a6428e8d6476d13c57c417ecb4d706c651dd3d7e5a73bfd9e81d", "ASTR735\x01", early_counts},
    Profile{736, 220802, "0151c023e762ad842614fd413622cd441e77b5b25d1f3444cf556aa7e492a821", "ASTR736\x01", early_counts},
    Profile{751, 251265, "77f5a0e0b8acec748e22670b2c6db510211f7bdaf90fc2e287621098030fbd2c", "ASTR751\x01", classic_counts},
    Profile{753, 251265, "6ac4f85834d97da972d956b29c176fa46714b10a9a8834faf05ade27ff7c930b", "ASTR753\x01", classic_counts},
    Profile{754, 251265, "ad5c4818b8d52fa6ed854c39306e881deea6a558e61ed9e37c3dda93f363e6f3", "ASTR754\x01", classic_counts},
    Profile{755, 291001, "e42852d45037f4bab06d2f94929623bde7da8dc794e71532e8d2cd3a7961d165", "ASTR755\x01",
        {1100, 113, 1190, 0, 75, 32, 0, 38, 898, 20342, 34, 24, 13, 89, 0, 44, 176, 103, 48}},
    Profile{756, 291041, "531d2b616fc00b7ec6c4c0d6e20838fd59f9764a340c596540a5ae375794fbee", "ASTR756\x01",
        {1100, 113, 1190, 0, 75, 32, 0, 38, 898, 20342, 34, 24, 13, 89, 0, 44, 176, 103, 48}},
    Profile{757, 283605, "c7570b358e8fa569b8e2ed755b50c6ceb1e5333650feafa3b76c3cdfa76fa8f0", "ASTR757\x01",
        {1101, 113, 1203, 0, 75, 32, 0, 38, 898, 20342, 34, 24, 13, 88, 0, 44, 61, 104, 48}},
    Profile{758, 285475, "942b4f2c9973a2cdcd9ca4335fdedc58819c547775ec744276d54b3a4f8bb4ed", "ASTR758\x01",
        {1101, 113, 1203, 0, 75, 32, 0, 38, 898, 20342, 34, 24, 13, 88, 0, 46, 61, 104, 48}},
    Profile{759, 296545, "a5d14e4b04cf77580d67ed468d68a16e8a91f03518f3c923ccfa626ef84557d8", "ASTR759\x01",
        {1152, 118, 1321, 0, 75, 33, 0, 39, 933, 21448, 36, 24, 13, 93, 0, 48, 63, 105, 50}},
    Profile{760, 296539, "3f934a847008bfbf1aa0e84064bb2e9ec2c69fb064bbf7407be8c05f5ad4bc58", "ASTR760\x01",
        {1152, 118, 1321, 0, 75, 33, 0, 39, 933, 21448, 36, 24, 13, 93, 0, 48, 63, 108, 51}},
    Profile{761, 299716, "ae94a191ebed801f737b7a01f5e16b48c1c300041a5a4cd61900b640d8f348e2", "ASTR761\x01",
        {1186, 119, 1392, 0, 75, 33, 0, 39, 972, 23232, 38, 24, 13, 93, 0, 48, 63, 107, 51}},
    Profile{762, 307788, "9f54ee30d3e8a892dfdb9de40fb6e4c1911746e437eabd9bbbfaf098cda66574", "ASTR762\x01",
        {1228, 124, 1454, 0, 75, 33, 42, 39, 998, 23725, 40, 25, 13, 96, 0, 49, 63, 111, 51}},
    Profile{763, 344228, "965eb1fcb0d8284833559dc566c6f95ec8fac052a0f7ba637c4923dd09c70990", "ASTR763\x01",
        {1255, 124, 1474, 0, 75, 33, 44, 39, 1003, 24135, 41, 24, 13, 95, 0, 49, 64, 111, 51}},
    Profile{764, 343607, "4ee65735a609949cc848d7d399250e271d03648cfdbc9dd8477fc60f77e2931a", "ASTR764\x01",
        {1255, 124, 1485, 0, 75, 33, 44, 39, 1003, 24276, 41, 24, 14, 95, 0, 49, 64, 113, 54}},
    Profile{765, 345937, "7f9eec0857e5ca4cc54a55959f302e454642316f0bc117ac44e6f1e7d7fdc3d0", "ASTR765\x01",
        {1312, 126, 1539, 0, 75, 33, 44, 39, 1058, 26644, 43, 25, 14, 101, 0, 50, 64, 117, 55}},
    Profile{766, 283324, "1967b22800031a42c0c322eca990c5e52f0c4b081d1db6821695db5a4e9a2efa", "ASTR766\x01",
        {1330, 130, 1607, 56, 75, 39, 45, 42, 1060, 26684, 44, 25, 22, 109, 0, 54, 64, 122, 58}},
    Profile{767, 340262, "053e3bb0344d3e093fca98a4d19a9b465777f929a83c836422db312a0ef68d5b", "ASTR767\x01",
        {1333, 130, 1611, 57, 75, 39, 47, 42, 1060, 26684, 44, 25, 31, 109, 0, 54, 64, 124, 58}},
    Profile{768, 192159, "74beb4c1883ad0dd5c26145d0478abb83378180a6b172c78dc4c681a34e6b368", "ASTR768\x01",
        {1375, 150, 1636, 67, 75, 39, 49, 42, 1084, 27318, 45, 25, 32, 111, 8, 54, 64, 131, 60}},
    Profile{769, 195030, "99601a0ebdcb7998ef711909e689a46a2de00bd00e58cbb634b431f0383c90e8", "ASTR769\x01",
        {1385, 149, 1651, 67, 75, 39, 49, 42, 1095, 27866, 45, 25, 32, 112, 8, 54, 65, 131, 62}},
    Profile{770, 198618, "768a2f7888481a792a2214566d3f449593817791d3705124be0681de87219211", "ASTR770\x01",
        {1396, 150, 1702, 96, 75, 39, 49, 42, 1104, 27914, 47, 25, 32, 114, 8, 55, 65, 131, 64}},
    Profile{771, 200270, "c64670b472960ca13ad7ca57434570c00aef3797801a7772d5589789456cabb6", "ASTR771\x01",
        {1415, 151, 1727, 96, 76, 39, 49, 42, 1105, 27946, 47, 25, 35, 114, 8, 57, 65, 134, 66}},
    Profile{772, 200714, "bd910058a0ecea4814e7c183e9c58656a9c27e43f880572e0d49fb37855db6c4", "ASTR772\x01",
        {1416, 151, 1728, 96, 76, 39, 49, 42, 1105, 27946, 47, 25, 35, 114, 8, 57, 65, 134, 66}},
    Profile{773, 138955, "accb5feb99b4b87977848dbc4046bc86e127c18c1dd9560c883736b4336840a5", "ASTR773\x01",
        {1488, 153, 1771, 96, 76, 39, 49, 42}},
    Profile{775, 281783, "9816b547f92bb55be7e87b7a72b77a022b4456659f19688e7dbc6885a84efd85", "ASTR775\x01",
        {1506, 157, 1902, 110, 77, 40, 50, 43, 1168, 29873, 49, 25, 35, 117, 11, 57, 65, 141, 69}},
    Profile{776, 304301, "47255d31d681d3ab4ab56cac740efe89d73367623f6ee44208f15a63b03fd8d2", "ASTR776\x01",
        {1537, 158, 1968, 111, 77, 40, 51, 43, 1196, 32366, 49, 25, 40, 125, 11, 57, 66, 141, 69}},
    Profile{777, 391678, "41ec7c0dbb66d3c6911c84cdad47e9e9f7a97a871e0a5bc529bbcab9d4f174ee", "ASTR777\x01",
        {1658, 161, 1991, 122, 78, 40, 51, 43, 1286, 35723, 49, 25, 40, 128, 11, 62, 67, 144, 69}},
    Profile{778, 457972, "19ddc1c98a18ca1adcd5a9befce85a725aa66024505a33498ed28024b27c8233", "ASTR778\x01",
        {1686, 163, 2049, 123, 78, 41, 51, 43, 1311, 37840, 49, 26, 40, 128, 11, 63, 68, 145, 69}},
};
static_assert([] {
    if (profiles.size() != formats.size()) return false;
    for (std::size_t i = 0; i < profiles.size(); ++i)
        if (profiles[i].protocol != formats[i].protocol || profiles[i].digest.size() != 64 ||
            (formats[i].full_tables() &&
             profiles[i].counts[static_cast<unsigned>(Registry::biome)] > (1 << formats[i].direct_biome_bits())))
            return false;
    return true;
}());
constexpr auto ok = CodecError::none;

bool pinned(const std::vector<std::uint8_t>& bytes, std::string_view expected) {
    constexpr auto hex = "0123456789abcdef";
    const auto digest = sha256_bytes(bytes);
    for (std::size_t i = 0; i < digest.size(); ++i) {
        if (hex[digest[i] >> 4U] != expected[2 * i] || hex[digest[i] & 15U] != expected[2 * i + 1]) return false;
    }
    return true;
}

bool frames(Reader& input, std::vector<std::uint8_t>& target, int packet_id, int count, int tags = -1) {
    std::int32_t length{};
    const std::uint8_t* begin = nullptr;
    if (input.read_i32(length) != ok || length < 1 ||
        input.read_bytes(static_cast<std::size_t>(length), begin) != ok) return false;
    Reader bytes(begin, static_cast<std::size_t>(length));
    for (int i = 0; i < count; ++i) {
        PacketView view;
        if (packet_next(bytes, view) != FrameStatus::ok || view.id != packet_id) return false;
    }
    if (tags >= 0) {
        PacketView view;
        if (packet_next(bytes, view) != FrameStatus::ok || view.id != tags) return false;
    }
    if (!bytes.empty()) return false;
    target.assign(begin, begin + length);
    return true;
}
}  // namespace

std::shared_ptr<const Tables> Tables::open(int version, const std::filesystem::path& directory, std::string& why) {
    why.clear();
    const auto format = std::find_if(formats.begin(), formats.end(),
                                     [version](const Format& f) { return f.protocol == version; });
    if (format == formats.end()) {
        why = "unsupported native wire protocol";
        return {};
    }
    const auto& profile = profiles[static_cast<std::size_t>(format - formats.begin())];
    const auto code = std::to_string(version);
    const auto name = "protocol-" + code + ".bin";
    const auto path = directory / name;
    std::ifstream file(path, std::ios::binary);
    std::vector<std::uint8_t> bytes(profile.size);
    if (!file.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(bytes.size())) ||
        file.peek() != std::char_traits<char>::eof() || file.bad()) {
        why = "expected " + name + " generated by tools/minecraft-versions/" +
              (format->modern() ? "generate_native778.py" : "generate_native773.py") + " --protocol " + code;
        return {};
    }
    if (!pinned(bytes, profile.digest) || !std::equal(profile.magic.begin(), profile.magic.end(), bytes.begin())) {
        why = name + " SHA-256 mismatch";
        return {};
    }
    why = "invalid pinned protocol " + code + " table";
    auto result = std::make_shared<Tables>();
    result->format_ = *format;
    Reader input(bytes.data() + profile.magic.size(), bytes.size() - profile.magic.size());
    constexpr std::array base{1505, 157, 1838, 104, 77, 40, 50, 43, 1166, 29671, 49, 25, 35, 115, 8, 57, 65, 139, 66};
    static_assert(base.size() == static_cast<unsigned>(Registry::count));
    // The older file is oriented 773 -> 774, through enchantment only.
    const auto& source = version == 773 ? profile.counts : base;
    const auto& target = version == 773 ? base : profile.counts;
    const auto size = version == 773 ? static_cast<std::size_t>(Registry::block) : base.size();
    for (std::size_t i = 0; i < size; ++i) {
        auto& table = result->tables_[i];
        std::uint16_t from{}, to{};
        if (input.read_u16(from) != ok || input.read_u16(to) != ok ||
            from != source[i] || to != target[i]) return {};
        auto& forward = version == 773 ? table.backend : table.client;
        auto& inverse = version == 773 ? table.client : table.backend;
        inverse.assign(to, -1);
        forward.assign(from, -1);
        for (std::uint16_t id = 0; id < from; ++id) {
            std::uint16_t value{};
            if (input.read_u16(value) != ok) return {};
            if (value == 65535 && format->full_tables()) continue;
            if (value >= to || inverse[value] >= 0) return {};
            inverse[value] = id;
            forward[id] = value;
        }
    }
    if (format->full_tables() && result->client(Registry::clientbound, 0x2c) != format->chunk_packet) return {};
    if (!format->item_components()) {
        const std::uint8_t* flags = nullptr;
        const auto count = static_cast<std::size_t>(target[static_cast<unsigned>(Registry::item)]);
        if (input.read_bytes(count, flags) != ok ||
            std::any_of(flags, flags + count, [](auto flag) { return flag > 1; })) return {};
        result->damageable_.assign(flags, flags + count);
        for (auto key : {Registry::item, Registry::effect, Registry::enchantment, Registry::attribute,
                         Registry::block_entity}) {
            if (key == Registry::block_entity && !format->split_chunk_light()) break;
            auto& table = result->tables_[static_cast<unsigned>(key)];
            std::uint16_t entries{};
            if (input.read_u16(entries) != ok || entries != table.backend.size()) return {};
            table.names.resize(entries);
            for (auto& resource : table.names)
                if (input.read_string(resource, 192) != ok || !resource.starts_with("minecraft:")) return {};
            if (key == Registry::item) {
                // Legacy BlockEntityTag.Items identifies each stack by its client
                // name. Index the pinned table once, including historical renames.
                auto& order = result->legacy_item_order_;
                order.reserve(entries);
                for (int i = 1; i < entries; ++i) if (table.backend[i] > 0) order.push_back(i);
                std::sort(order.begin(), order.end(), [&](int a, int b) { return table.names[a] < table.names[b]; });
            }
        }
    }
    if (format->pre_1_19()) {
        // Arguments were transmitted by name. The extra three compounds
        // are the exact holders for overworld, Nether and End.
        auto& parsers = result->tables_[static_cast<unsigned>(Registry::argument)];
        std::uint16_t entries{};
        if (input.read_u16(entries) != ok || entries != parsers.backend.size()) return {};
        parsers.names.resize(entries);
        for (auto& key : parsers.names)
            if (input.read_string(key, 192) != ok ||
                !(key.starts_with("minecraft:") || key.starts_with("brigadier:"))) return {};
        const auto entities = static_cast<std::size_t>(target[static_cast<unsigned>(Registry::entity)]);
        const std::uint8_t* living = nullptr;
        if (input.read_bytes(entities, living) != ok ||
            std::any_of(living, living + entities, [](auto flag) { return flag > 1; })) return {};
        result->living_.assign(living, living + entities);
        // 1.16 and 1.16.1 use the dimension key in Login and Respawn.
        if (!format->early_1_16()) for (auto& holder : result->holders_) {
            const std::uint8_t* data = nullptr;
            std::uint16_t length{};
            if (input.read_u16(length) != ok || length < 4 || length >= 4096 ||
                input.read_bytes(length, data) != ok || data[0] != 10 || data[1] || data[2] || data[length - 1])
                return {};
            holder.assign(data, data + length);
        }
    }
    if (!format->configuration()) {
        std::int32_t size_nbt{};
        const std::uint8_t* data = nullptr;
        if (input.read_i32(size_nbt) != ok || size_nbt < 4 || size_nbt > 1048576 ||
            input.read_bytes(static_cast<unsigned>(size_nbt), data) != ok ||
            data[0] != 10 || data[1] || data[2] || data[size_nbt - 1] ||
            !frames(input, result->tags_, format->classic_world() ? 0x5b : version <= 756 ? 0x66 : version <= 758 ? 0x67 : version == 759 ? 0x68 : version == 760 ? 0x6b :
                    version == 761 ? 0x6a : 0x6e, 1))
            return {};
        result->full_.assign(data, data + size_nbt);
    } else if (!format->known_packs()) {
        if (!frames(input, result->full_, 5, 1) ||
            !frames(input, result->tags_, format->json_components() ? 8 : 9, 1)) return {};
    } else if (format->modern()) {
        const std::uint8_t* flags = nullptr;
        const auto count = static_cast<std::size_t>(target[static_cast<unsigned>(Registry::state)]);
        const int tags = format->since_26_3() ? 14 : 13;
        if (input.read_bytes(count, flags) != ok || !frames(input, result->full_, 7, format->registries, tags) ||
            !frames(input, result->matching_, 7, format->registries, tags)) return {};
        result->flags_.assign(flags, flags + count);
    } else if (!frames(input, result->full_, 7, format->registries) ||
               !frames(input, result->matching_, 7, format->registries) ||
               !frames(input, result->tags_, 13, 1)) return {};
    if (format->named_recipes()) {
        const std::uint8_t* start = nullptr;
        std::int32_t length{}, count{};
        if (input.read_i32(length) != ok || length < 1 || static_cast<std::size_t>(length) >= kMaxPacketLength ||
            input.read_bytes(static_cast<std::size_t>(length), start) != ok) return {};
        Reader recipe(start, static_cast<std::size_t>(length));
        const int expected = format->classic_world() ? 859 : version <= 758 ? 1058 : version <= 762 ? 1089 :
                             version <= 765 ? 1174 : version == 766 ? 1175 : 1290;
        if (recipe.read_varint(count) != ok || count != expected) return {};
        result->recipe_catalog_.assign(start, start + length);
        std::uint16_t pairs{};
        if (input.read_u16(pairs) != ok || pairs != (format->classic_world() ? 785 : version <= 762 ? expected - 58 : expected - 14)) return {};
        result->recipe_names_.resize(1459);
        result->recipe_displays_.reserve(pairs);
        for (unsigned i = 0; i < pairs; ++i) {
            std::uint16_t display{};
            if (input.read_u16(display) != ok || display >= result->recipe_names_.size() || display == 770)
                return {};
            auto& key = result->recipe_names_[display];
            if (!key.empty() || input.read_string(key, 192) != ok || !key.starts_with("minecraft:") ||
                !result->recipe_displays_.emplace(key, display).second) return {};
        }
    }
    if (!input.empty()) return {};
    why.clear();
    return result;
}

const std::string& Tables::recipe_name(int display) const noexcept {
    static const std::string missing;
    const auto index = static_cast<std::size_t>(display);
    return index < recipe_names_.size() ? recipe_names_[index] : missing;
}

int Tables::recipe_display(const std::string& name) const {
    const auto found = recipe_displays_.find(name);
    return found == recipe_displays_.end() ? -1 : found->second;
}

int Tables::client(Registry key, std::int32_t id) const {
    const auto index = static_cast<unsigned>(key);
    if (index >= tables_.size()) return -1;
    const auto& entries = tables_[index].client;
    const auto pos = static_cast<std::size_t>(id);
    return pos < entries.size() ? entries[pos] : -1;
}

int Tables::backend(Registry key, std::int32_t id) const {
    const auto index = static_cast<unsigned>(key);
    if (index >= tables_.size()) return -1;
    const auto& entries = tables_[index].backend;
    const auto pos = static_cast<std::size_t>(id);
    return pos < entries.size() ? entries[pos] : -1;
}

std::string_view Tables::legacy_key(Registry key, std::int32_t backend_id) const noexcept {
    const auto id = static_cast<std::size_t>(client(key, backend_id));
    if (id == static_cast<std::size_t>(-1)) return {};
    const auto& names = tables_[static_cast<unsigned>(key)].names;
    return id < names.size() ? std::string_view(names[id]) : std::string_view{};
}

int Tables::legacy_effect(std::string_view name) const noexcept {
    const auto& names = tables_[static_cast<unsigned>(Registry::effect)].names;
    const auto it = std::find(names.begin(), names.end(), name);
    return it == names.end() ? -1 : static_cast<int>(it - names.begin()) + 1;
}

int Tables::legacy_item(std::string_view name) const noexcept {
    const auto& names = tables_[static_cast<unsigned>(Registry::item)].names;
    const auto& order = legacy_item_order_;
    const auto found = std::lower_bound(order.begin(), order.end(), name,
        [&](int id, std::string_view key) { return names[id] < key; });
    return found != order.end() && names[*found] == name ? *found : -1;
}

void Tables::append_known_packs(WriteBuffer& frames) const {
    if (!format_.known_packs()) return;
    WriteBuffer body;
    body.append_varint(1);
    body.append_string("minecraft");
    body.append_string("core");
    body.append_string(core());
    packet_append(frames, format_.since_26_3() ? 15 : 14, body.raw());
}

void Tables::append_configuration(WriteBuffer& frames, bool matching_pack) const {
    if (!format_.configuration()) return;
    if (!format_.known_packs()) {
        WriteBuffer features;
        features.append_varint(1);
        features.append_string("minecraft:vanilla");
        packet_append(frames, format_.json_components() ? 7 : 8, features.raw());
        frames.append(full_.data(), full_.size());
        frames.append(tags_.data(), tags_.size());
        packet_append(frames, 2, nullptr, 0);
        return;
    }
    // 1.21.9 and 1.21.10 carry identical full NBT. The former declines
    // the 1.21.10 pack and receives data for every synchronized entry.
    const auto& payload = matching_pack ? matching_ : full_;
    frames.append(payload.data(), payload.size());
    if (!tags_.empty()) frames.append(tags_.data(), tags_.size());
}

void Tables::append_join_features(WriteBuffer& frames) const {
    if (format_.configuration()) return;
    if (!format_.pre_1_19_3()) {
        WriteBuffer features;
        features.append_varint(1);
        features.append_string("minecraft:vanilla");
        packet_append(frames, format_.pre_1_19_4() ? 0x67 : 0x6b, features.raw());
    }
    frames.append(tags_.data(), tags_.size());
}

void append_break_result(WriteBuffer& frames, int x, int y, int z, std::uint32_t state,
                         int action, bool accepted) {
    WriteBuffer body;
    const auto packed = ((static_cast<std::uint64_t>(x) & 0x3ffffff) << 38) |
                        ((static_cast<std::uint64_t>(z) & 0x3ffffff) << 12) |
                        (static_cast<std::uint64_t>(y) & 0xfff);
    body.append_i64(static_cast<std::int64_t>(packed));
    body.append_varint(static_cast<std::int32_t>(state));
    body.append_varint(action);
    body.append_u8(accepted ? 1 : 0);
    packet_append(frames, kInternalBreakResult, body.raw());
}

bool optional_uuid_login(PacketView& login, WriteBuffer& scratch, std::string& error, const Format& format) {
    Reader input(login.payload, login.length);
    std::string name;
    std::uint8_t present{};
    if (login.id != 0 || input.read_string(name, 64) != ok) {
        error = "malformed legacy login";
        return false;
    }
    if (!format.pre_1_19() && format.pre_1_19_3()) {
        // This offline-only adapter consumes the optional profile key
        // without trusting it as identity.
        const auto blob = [&](std::int32_t maximum) {
            std::int32_t length{};
            return input.read_varint(length) == ok && length > 0 && length <= maximum &&
                   input.advance(static_cast<std::size_t>(length));
        };
        if (input.read_u8(present) != ok || present > 1 ||
            (present && (!input.advance(8) || !blob(512) || !blob(4096)))) {
            error = "malformed legacy profile key";
            return false;
        }
    }
    present = 0;
    if ((format.protocol >= 760 && (input.read_u8(present) != ok || present > 1)) ||
        input.remaining() != (present ? 16U : 0U)) {
        error = "malformed optional profile ID";
        return false;
    }
    scratch.clear();
    scratch.append_string(name);
    if (present) scratch.append(input.current(), 16);
    login.payload = scratch.data();
    login.length = scratch.size();
    return true;
}

}  // namespace mc::net::protocol_compat
