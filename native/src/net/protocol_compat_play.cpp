#include "protocol_compat.h"

#include <algorithm>
#include <array>
#include <bit>
#include <bitset>
#include <cmath>
#include <limits>

namespace mc::net::protocol_compat {
namespace {
constexpr auto ok = CodecError::none;

// Reads one bounded PLAY payload and replaces registry references only.
// The original backend packet and cached world data remain immutable.
class Payload {
    const Tables& tables_;
    bool to_backend_;
    bool modern_;
    bool full_tables_;
    Reader in_;
    WriteBuffer& out_;
    unsigned tags_left_ = 32768;
    // Only a recipe-book suggestion can be omitted. Actual inventory
    // contents and world entities must never be dropped or substituted.
    bool in_book_entry_ = false;
    bool omit_entry_ = false;

    bool bytes(std::size_t n) {
        const auto* p = in_.current();
        if (!in_.advance(n)) return false;
        if (n) out_.append(p, n);
        return true;
    }

    bool tail() { return bytes(in_.remaining()); }

    bool byte(std::uint8_t& n) {
        if (in_.read_u8(n) != ok) return false;
        out_.append_u8(n);
        return true;
    }

    bool number(std::int32_t& n, std::int32_t maximum = std::numeric_limits<std::int32_t>::max()) {
        if (in_.read_varint(n) != ok || n < 0 || n > maximum) return false;
        out_.append_varint(n);
        return true;
    }

    bool value() {
        std::int32_t n{};
        if (in_.read_varint(n) != ok) return false;
        out_.append_varint(n);
        return true;
    }

    bool boolean(std::uint8_t& n) { return byte(n) && n <= 1; }

    bool field(Registry type, int prefix = 0, int* backend_id = nullptr) {
        std::int32_t input{};
        if (in_.read_varint(input) != ok || input < 0) return false;
        if (input < prefix) {
            out_.append_varint(input);
            return true;
        }
        const auto source = input - prefix;
        const auto mapped = to_backend_ ? tables_.backend(type, source) : tables_.client(type, source);
        if (mapped < 0 && in_book_entry_ && type == Registry::item && source > 0 && source < 1505) {
            omit_entry_ = true;
            if (backend_id) *backend_id = source;
            return true;
        }
        if (mapped < 0) return false;
        out_.append_varint(mapped + prefix);
        if (backend_id) *backend_id = to_backend_ ? mapped : source;
        return true;
    }

    bool text() {
        std::int32_t n{};
        return number(n, 131068) && bytes(static_cast<unsigned>(n));
    }

    bool nbt_string() {
        std::uint16_t n{};
        return in_.read_u16(n) == ok && in_.advance(n);
    }

    bool tag(std::uint8_t kind, unsigned depth) {
        if (depth > 32 || !tags_left_) return false;
        --tags_left_;
        switch (kind) {
        case 1: return in_.advance(1);
        case 2: return in_.advance(2);
        case 3: case 5: return in_.advance(4);
        case 4: case 6: return in_.advance(8);
        case 8: return nbt_string();
        case 7: case 11: case 12: {
            const unsigned width = kind == 7 ? 1 : kind == 11 ? 4 : 8;
            std::int32_t n{};
            return in_.read_i32(n) == ok && n >= 0 && static_cast<unsigned>(n) <= in_.remaining() / width &&
                   in_.advance(static_cast<unsigned>(n) * width);
        }
        case 9: {
            std::uint8_t type{};
            std::int32_t n{};
            if (in_.read_u8(type) != ok || type > 12 || in_.read_i32(n) != ok ||
                n < 0 || static_cast<unsigned>(n) > tags_left_) return false;
            for (int i = 0; i < n; ++i) if (!tag(type, depth + 1)) return false;
            return true;
        }
        case 10:
            for (;;) {
                std::uint8_t type{};
                if (in_.read_u8(type) != ok) return false;
                if (!type) return true;
                if (!nbt_string() || !tag(type, depth + 1)) return false;
            }
        default: return false;
        }
    }

    bool nbt() {
        const auto start = in_.position();
        const auto* p = in_.current();
        std::uint8_t type{};
        if (in_.read_u8(type) != ok || !tag(type, 0)) return false;
        out_.append(p, in_.position() - start);
        return true;
    }

    bool component(int backend_id, unsigned depth) {
        std::int32_t n{};
        std::uint8_t present{};
        switch (backend_id) {
        case 0: case 6: case 9: return nbt();  // custom data, custom name, item name
        case 1: case 2: case 3: case 12: case 19: case 31: case 44: case 46: case 61: case 71:
            return value();
        case 4: case 20: case 34: return true;
        case 10: case 35: case 69: return text();
        case 11:  // Lore
            if (!number(n, 256)) return false;
            for (int i = 0; i < n; ++i) if (!nbt()) return false;
            return true;
        case 13: case 41:  // Applied or stored enchantments
            if (!number(n, 43)) return false;
            for (int i = 0; i < n; ++i) if (!field(Registry::enchantment) || !value()) return false;
            return true;
        case 17:  // Custom model data lists: floats, booleans, strings, colors
            if (!number(n, 4096) || !bytes(4U * n) || !number(n, 4096) ||
                !bytes(static_cast<unsigned>(n)) || !number(n, 4096)) return false;
            for (int i = 0; i < n; ++i) if (!text()) return false;
            return number(n, 4096) && bytes(4U * n);
        case 18:  // Tooltip display: hide all and the hidden component ID set
            if (!boolean(present) || !number(n, 104)) return false;
            for (int i = 0; i < n; ++i) if (!field(Registry::component)) return false;
            return true;
        case 21: return boolean(present);
        case 25: return stack(depth + 1);
        case 42: case 43: case 50: return bytes(4);
        case 47: case 48: case 73:
            if (!number(n, 256)) return false;
            for (int i = 0; i < n; ++i) if (!stack(depth + 1)) return false;
            return true;
        case 49:  // Ordinary potion with no custom effects
            return boolean(present) && (!present || value()) &&
                   boolean(present) && (!present || bytes(4)) && number(n, 0) &&
                   boolean(present) && (!present || text());
        case 51:  // suspicious stew: effect holder and duration per entry
            if (!number(n, 256)) return false;
            for (int i = 0; i < n; ++i) if (!field(Registry::effect) || !value()) return false;
            return true;
        case 54: return value() && value();  // synchronized trim registries have identical IDs
        case 74:  // Block state properties
            if (!number(n, 64)) return false;
            for (int i = 0; i < n; ++i) if (!text() || !text()) return false;
            return true;
        default: return false;  // No speculative pass-through of a component's unknown payload.
        }
    }

    bool stack(unsigned depth = 0, bool display_template = false) {
        std::int32_t count{}, added{}, removed{};
        if (depth > 8 || in_.read_varint(count) != ok || count < 0 || count > 127) return false;
        // ItemStackTemplate was introduced in the display codecs. Its
        // order is item, count, patch. A normal inventory stack retains
        // count, item, patch and permits a zero count for empty slots.
        const bool as_template = modern_ && display_template;
        if (!as_template) out_.append_varint(count);
        if (!count) return !as_template;
        int id{};
        if (!field(Registry::item, 0, &id) || !id) return false;
        if (as_template) out_.append_varint(count);
        if (!number(added, 104) || !number(removed, 104 - added)) return false;
        std::bitset<104> seen;
        for (int i = 0; i < added + removed; ++i) {
            int type{};
            if (!field(Registry::component, 0, &type) || seen[static_cast<unsigned>(type)]) return false;
            seen.set(static_cast<unsigned>(type));
            if (i < added && !component(type, depth)) return false;
        }
        return true;
    }

    bool hashed() {
        std::uint8_t present{};
        if (!boolean(present)) return false;
        if (!present) return true;
        std::int32_t n{};
        int item{};
        if (!field(Registry::item, 0, &item) || !item || !number(n, 127) || !n || !number(n, 96)) return false;
        for (int i = 0; i < n; ++i) if (!field(Registry::component) || !bytes(4)) return false;
        if (!number(n, 96)) return false;
        for (int i = 0; i < n; ++i) if (!field(Registry::component)) return false;
        return true;
    }

    bool click() {
        std::int32_t n{};
        if (!value() || !value() || !bytes(3) || !value() || !number(n, 128)) return false;
        for (int i = 0; i < n; ++i) if (!bytes(2) || !hashed()) return false;
        return hashed();
    }

    bool metadata() {
        if (!value()) return false;
        for (int i = 0; i <= 255; ++i) {
            std::uint8_t index{};
            if (!byte(index)) return false;
            if (index == 0xff) return true;
            std::int32_t serializer{};
            std::uint8_t present{};
            if (!number(serializer, 64)) return false;
            switch (serializer) {
            case 0: case 8: if (!bytes(1)) return false; break;
            case 1: case 12: case 19: case 20:
                if (!value()) return false;
                break;
            case 14: case 15:
                if (!(full_tables_ ? field(Registry::state) : value())) return false;
                break;
            case 3: if (!bytes(4)) return false; break;
            case 4: if (!text()) return false; break;
            case 5: if (!nbt()) return false; break;
            case 6: if (!boolean(present) || (present && !nbt())) return false; break;
            case 7: if (!stack()) return false; break;
            case 9: if (!bytes(12)) return false; break;
            case 10: if (!bytes(8)) return false; break;
            case 11: if (!boolean(present) || (present && !bytes(8))) return false; break;
            case 13: if (!boolean(present) || (present && !bytes(16))) return false; break;
            default: return false;
            }
        }
        return false;
    }

    bool recipes() {
        std::int32_t properties{}, recipes{};
        if (!number(properties, 128)) return false;
        for (int i = 0; i < properties; ++i) {
            std::int32_t length{}, count = 0;
            if (!text() || in_.read_varint(length) != ok || length < 0 || length > 4096) return false;
            WriteBuffer items;
            for (int j = 0; j < length; ++j) {
                std::int32_t id{};
                if (in_.read_varint(id) != ok || id <= 0 || id >= 1505) return false;
                const auto mapped = tables_.client(Registry::item, id);
                if (mapped < 0) continue;  // smithing suggestion list only, never a held item
                items.append_varint(mapped);
                ++count;
            }
            out_.append_varint(count);
            if (!items.empty()) out_.append(items.data(), items.size());
        }
        if (!number(recipes, 8192)) return false;
        for (int i = 0; i < recipes; ++i) {
            if (!ingredient() || !slot_display()) return false;
        }
        return true;
    }

    bool ingredient() {
        std::int32_t n{};
        if (!number(n, 4097)) return false;
        if (!n) return text();  // tag key, otherwise the size is encoded as n+1
        for (int i = 1; i < n; ++i) if (!field(Registry::item)) return false;
        return true;
    }

    bool slot_display(unsigned depth = 0) {
        std::int32_t n{};
        if (depth > 12) return false;
        if (modern_) {
            if (!field(Registry::slot_display, 0, &n)) return false;
        } else if (!number(n, 7)) return false;
        switch (n) {
        case 0: case 1: return true;  // empty, any fuel
        case 2: return field(Registry::item);
        case 3: return stack(0, true);
        case 4:
            // TagSlotDisplay now carries a HolderSet<Item>. Zero selects
            // its named-tag form before the original item tag identifier.
            if (tables_.format().since_26_3()) out_.append_varint(0);
            return text();
        case 5: return slot_display(depth + 1) && slot_display(depth + 1) && value();  // trim
        case 6: return slot_display(depth + 1) && slot_display(depth + 1);  // remainder
        case 7:  // composite
            if (!number(n, 4096)) return false;
            for (int i = 0; i < n; ++i) if (!slot_display(depth + 1)) return false;
            return true;
        default: return false;
        }
    }

    bool recipe_display() {
        std::int32_t type{}, n{};
        if (!number(type, 4)) return false;
        if (type == 0 || type == 1) {
            if (type == 1 && (!number(n, 9) || !number(n, 9))) return false;
            if (!number(n, 81)) return false;
        } else {
            n = type == 2 ? 2 : type == 3 ? 1 : 3;  // furnace, stonecutter, smithing
        }
        for (int i = 0; i < n + 2; ++i) if (!slot_display()) return false;  // result and station
        return type != 2 || (value() && bytes(4));
    }

    bool book() {
        std::int32_t count{}, accepted{};
        if (in_.read_varint(count) != ok || count < 0 || count > 8192) return false;
        WriteBuffer entries;
        for (int i = 0; i < count; ++i) {
            std::uint8_t has_requirements{};
            in_book_entry_ = true;
            omit_entry_ = false;
            if (!value() || !recipe_display() || !value() || !value() || !boolean(has_requirements))
                return false;
            if (has_requirements) {
                std::int32_t n{};
                if (!number(n, 81)) return false;
                for (int j = 0; j < n; ++j) if (!ingredient()) return false;
            }
            if (!bytes(1)) return false;  // notification/highlight flags
            in_book_entry_ = false;
            if (!omit_entry_) {
                entries.append(out_.data(), out_.size());
                ++accepted;
            }
            out_.clear();
        }
        out_.append_varint(accepted);
        if (!entries.empty()) out_.append(entries.data(), entries.size());
        std::uint8_t replace{};
        return boolean(replace);
    }

    bool advancements() {
        // Only display icons are ItemStacks. Identifiers, criteria, times
        // and the final notification flag have the same wire representation.
        std::uint8_t flag{};
        std::int32_t count{};
        if (!boolean(flag) || !number(count, 8192)) return false;
        for (int i = 0; i < count; ++i) {
            if (!text() || !boolean(flag) || (flag && !text()) || !boolean(flag)) return false;
            std::int64_t coordinates{};
            if (flag) {
                std::int32_t flags{};
                if (!nbt() || !nbt() || !stack(0, true) || !value() || in_.read_i32(flags) != ok) return false;
                out_.append_i32(flags);
                if (((flags & 1) && !text()) || in_.read_i64(coordinates) != ok) return false;
                if (!tables_.format().since_26_3()) out_.append_i64(coordinates);
            }
            std::int32_t groups{};
            if (!number(groups, 8192)) return false;
            for (int j = 0; j < groups; ++j) {
                std::int32_t n{};
                if (!number(n, 8192)) return false;
                for (int k = 0; k < n; ++k) if (!text()) return false;
            }
            if (!boolean(flag)) return false;
            // 26.3 moved coordinates outside the optional display
            // and onto PositionedAdvancement, even for hidden recipe nodes.
            if (tables_.format().since_26_3()) out_.append_i64(coordinates);
        }
        return tail();
    }

    bool attributes() {
        std::int32_t count{};
        if (!value() || !number(count, 1024)) return false;
        for (int i = 0; i < count; ++i) {
            std::int32_t modifiers{};
            if (!field(Registry::attribute) || !bytes(8) || !number(modifiers, 4096)) return false;
            for (int j = 0; j < modifiers; ++j) if (!text() || !bytes(9)) return false;
        }
        return in_.empty();
    }

    bool play_login(bool respawn) {
        std::int32_t levels{};
        if (!respawn) {
            if (!bytes(5) || !number(levels, 1024)) return false;
            for (int i = 0; i < levels; ++i) if (!text()) return false;
            if (!value() || !value() || !value() || !bytes(3)) return false;
        }
        // Dimension type keys are identical. 26.4 does not carry the
        // 774 biome zoom seed or debug-world flag. Avoid claiming support
        // for a debug generator that cannot be represented.
        std::uint8_t mode{}, previous{}, debug{}, flag{};
        const bool keep_world_flags = tables_.protocol() < 778;
        if (!value() || !text() || !(keep_world_flags ? bytes(8) : in_.advance(8)) ||
            in_.read_u8(mode) != ok || mode > 3 ||
            in_.read_u8(previous) != ok || (previous != 255 && previous > 3) ||
            in_.read_u8(debug) != ok || debug > (keep_world_flags ? 1 : 0)) return false;
        if (tables_.format().since_26_3()) {
            out_.append_varint(mode);
            out_.append_varint(previous == 255 ? 0 : 1 + previous);
        } else {
            out_.append_u8(mode);
            out_.append_u8(previous);
        }
        if (keep_world_flags) out_.append_u8(debug);
        if (!boolean(flag) || !boolean(flag) || (flag && (!text() || !bytes(8))) ||
            !value() || !value()) return false;
        if (!respawn && tables_.format().session_id()) out_.append_u8(0); // offline mode since 26.2
        return bytes(1) && in_.empty();
    }

    bool clocks() {
        std::int64_t day{};
        std::uint8_t running{};
        if (!bytes(8) || in_.read_i64(day) != ok || in_.read_u8(running) != ok ||
            running > 1 || !in_.empty()) return false;
        // The ordinary backend uses one authoritative day-time and tick
        // policy. The two synchronized clocks in the 26.x packs see it too.
        out_.append_varint(2);
        for (int clock : {0, 1}) {
            out_.append_varint(clock);
            out_.append_varlong(day);
            out_.append_i32(0);
            out_.append_i32(std::bit_cast<std::int32_t>(running ? 1.0f : 0.0f));
        }
        return true;
    }

    bool lighting() {
        // 1.21.11 writes the BitSet as big-endian longs. 26.3+ uses
        // BitSet.toByteArray(), little-endian and trimmed at the high end.
        // Our dimensions have at most 24 sections plus two light edges.
        std::array<unsigned, 4> masks{};
        for (auto& mask : masks) {
            std::int32_t words{};
            std::int64_t bits{};
            if (in_.read_varint(words) != ok || words < 0 || words > 1 ||
                (words && in_.read_i64(bits) != ok) || bits < 0 || bits >= (1LL << 26)) return false;
            mask = static_cast<unsigned>(bits);
            if (!tables_.format().since_26_3()) {
                out_.append_varint(words);
                if (words) out_.append_i64(bits);
                continue;
            }
            const auto length = (std::bit_width(mask) + 7U) / 8U;
            out_.append_varint(static_cast<int>(length));
            for (unsigned i = 0; i < length; ++i) out_.append_u8(static_cast<std::uint8_t>(mask >> (8U * i)));
        }
        if ((masks[0] & masks[2]) || (masks[1] & masks[3])) return false;
        for (unsigned band = 0; band < 2; ++band) {
            std::int32_t count{}, size{};
            if (!number(count, 26) || count != std::popcount(masks[band])) return false;
            for (int i = 0; i < count; ++i)
                if (!number(size, 2048) || size != 2048 || !bytes(2048)) return false;
        }
        return in_.empty();
    }

    bool chunks() {
        std::int32_t count{};
        if (!tables_.append_chunk_sections(in_, out_) || !number(count, 65536)) return false;
        for (int i = 0; i < count; ++i) {
            if (!bytes(3) || !field(Registry::block_entity) || in_.empty()) return false;
            if (!(*in_.current() ? nbt() : bytes(1))) return false;
        }
        return lighting();
    }

    bool entity_move(unsigned bytes_after_ground) {
        // VecDelta.Linear has zero extra steps. 26.3+ stores the step count
        // and onGround bit before the three shorts (or rotation alone).
        // The old packet puts onGround last. Delta units remain 1/4096.
        std::int32_t entity{};
        if (!number(entity) || in_.remaining() != bytes_after_ground + 1U) return false;
        const auto ground = in_.current()[bytes_after_ground];
        if (ground > 1) return false;
        if (!tables_.format().since_26_3()) return tail();
        out_.append_u8(ground);
        return bytes(bytes_after_ground) && in_.advance(1);
    }

    bool default_spawn() {
        // Older clients store only the dimension-local position and yaw.
        // This is a view of RespawnData, never a write to the world spawn.
        std::string dimension;
        if (in_.read_string(dimension, 64) != ok ||
            (dimension != "minecraft:overworld" && dimension != "minecraft:the_nether" &&
             dimension != "minecraft:the_end")) return false;
        return bytes(12) && in_.advance(4) && in_.empty();
    }

    bool section_updates() {
        std::int32_t count{};
        if (!bytes(8) || !number(count, 4096)) return false;
        for (int i = 0; i < count; ++i) {
            std::int64_t packed{};
            if (in_.read_varlong(packed) != ok || packed < 0 || packed >= (29671LL << 12)) return false;
            const int id = tables_.client(Registry::state, static_cast<int>(packed >> 12));
            if (id < 0) return false;
            out_.append_varlong((static_cast<std::int64_t>(id) << 12) | (packed & 4095));
        }
        return in_.empty();
    }

    bool level_event() {
        std::int32_t event{}, data{};
        if (in_.read_i32(event) != ok) return false;
        out_.append_i32(event);
        if (!bytes(8) || in_.read_i32(data) != ok) return false;
        if (event == 2001) {
            data = tables_.client(Registry::state, data);
            if (data < 0) return false;
        }
        out_.append_i32(data);
        return bytes(1) && in_.empty();
    }

    bool add_entity() {
        int type{};
        if (!value() || !bytes(16) || !field(Registry::entity, 0, &type)) return false;
        if (tables_.format().fixed_velocity()) {
            // Through 1.21.8 the three signed velocity shorts were at the
            // end, after rotation and entity data. Falling blocks carry a
            // state, whereas other types use a constant or runtime ID.
            std::array<double, 3> motion{};
            if (!bytes(24) || !lp_vector(motion) || !bytes(3) ||
                !(type == 51 ? field(Registry::state) : value())) return false;
            return fixed_velocity(motion);
        }
        if (!modern_ || type != 51) return tail();
        // Falling-block entity data contains a block state. Preserve the
        // LP-encoded initial velocity and the three rotation bytes.
        std::uint8_t first{};
        return bytes(24) && byte(first) && (!first || (bytes(5) && (!(first & 4) || value()))) &&
               bytes(3) && field(Registry::state) && in_.empty();
    }

    bool argument() {
        std::int32_t parser{};
        if (in_.read_varint(parser) != ok || parser < 0) return false;
        if (parser == 5 && tables_.protocol() == 778) {
            // Brigadier's string mode is represented by separate registered
            // argument types in 26.4: word, quoted string and greedy string.
            constexpr std::array types{62, 42, 20};
            std::int32_t mode{};
            if (in_.read_varint(mode) != ok || mode < 0 || mode > 2) return false;
            out_.append_varint(types[mode]);
            return true;
        }
        const int mapped = tables_.client(Registry::argument, parser);
        if (mapped < 0) return false;
        out_.append_varint(mapped);
        if (parser >= 1 && parser <= 4) {
            std::uint8_t flags{};
            if (!byte(flags) || (flags & ~3U)) return false;
            const unsigned width = parser == 1 || parser == 3 ? 4U : 8U;
            return (!(flags & 1U) || bytes(width)) && (!(flags & 2U) || bytes(width));
        }
        if (parser == 5) return number(parser, 2);
        if (parser == 6 || parser == 31) return bytes(1);
        if (parser == 43) return bytes(4);
        if (parser >= 44 && parser <= 48) return text();
        return true;
    }

    bool commands() {
        std::int32_t count{};
        if (!number(count, 131072)) return false;
        for (int i = 0; i < count; ++i) {
            std::uint8_t flags{};
            std::int32_t children{};
            if (!byte(flags) || !number(children, count)) return false;
            for (int j = 0; j < children; ++j) if (!value()) return false;
            if ((flags & 8U) && !value()) return false;
            switch (flags & 3U) {
            case 0: break;
            case 1: if (!text()) return false; break;
            case 2: if (!text() || !argument()) return false; break;
            default: return false;
            }
            if ((flags & 16U) && !text()) return false;
        }
        return value() && in_.empty();
    }

    bool acknowledgement() {
        // 26.3+ confirms the applied pose as well as the teleport ID. Only
        // the ID belongs to 774. No coordinate here can move a player.
        std::int32_t id{};
        if (!number(id) || !id) return false;
        if (!tables_.format().since_26_3()) return in_.empty();
        for (int i = 0; i < 3; ++i) {
            std::int64_t raw{};
            if (in_.read_i64(raw) != ok || !std::isfinite(std::bit_cast<double>(raw))) return false;
        }
        for (int i = 0; i < 2; ++i) {
            std::int32_t raw{};
            if (in_.read_i32(raw) != ok || !std::isfinite(std::bit_cast<float>(raw))) return false;
        }
        return in_.empty();
    }

    bool lp_vector(std::array<double, 3>& position) {
        std::uint8_t lo{}, hi{};
        if (in_.read_u8(lo) != ok) return false;
        if (lo) {
            std::int32_t high{}, scale{};
            if (in_.read_u8(hi) != ok || in_.read_i32(high) != ok) return false;
            if ((lo & 4U) && (in_.read_varint(scale) != ok || scale < 0 || scale > 8192)) return false;
            const double extent = static_cast<double>(scale) * 4.0 + (lo & 3U);
            if (extent <= 0.0) return false;
            auto packed = static_cast<std::uint64_t>(lo) | (static_cast<std::uint64_t>(hi) << 8U) |
                          (static_cast<std::uint64_t>(static_cast<std::uint32_t>(high)) << 16U);
            packed >>= 3U;
            for (auto& value : position) {
                const auto fixed = packed & 32767U;
                if (fixed == 32767) return false;
                value = (static_cast<double>(fixed) / 16383.0 - 1.0) * extent;
                packed >>= 15U;
            }
        }
        return true;
    }

    bool fixed_velocity(const std::array<double, 3>& motion) {
        if (!in_.empty()) return false;
        for (double speed : motion) {
            auto quantized = static_cast<std::int16_t>(std::clamp(speed, -3.9, 3.9) * 8000.0);
            out_.append_u16(static_cast<std::uint16_t>(quantized));
        }
        return true;
    }

    bool interact() {
        std::int32_t entity{}, hand{};
        std::uint8_t secondary{};
        std::array<double, 3> position{};
        if (!number(entity) || in_.read_varint(hand) != ok || (hand != 0 && hand != 1) ||
            !lp_vector(position)) return false;
        out_.append_varint(2);  // INTERACT_AT
        for (double coordinate : position) out_.append_i32(std::bit_cast<std::int32_t>(static_cast<float>(coordinate)));
        out_.append_varint(hand);
        return boolean(secondary) && in_.empty();
    }

    bool stats() {
        std::int32_t total{};
        if (!number(total, 65536)) return false;
        for (int i = 0; i < total; ++i) {
            std::int32_t type{};
            if (!number(type, 8)) return false;
            if (type == 0) {
                if (!(full_tables_ ? field(Registry::block) : value())) return false;
            } else if (!field(type <= 5 ? Registry::item : type <= 7 ? Registry::entity : Registry::stat)) {
                return false;
            }
            if (!value()) return false;
        }
        return true;
    }

public:
    Payload(const Tables& tables, PacketView packet, WriteBuffer& output, bool to_backend)
        : tables_(tables), to_backend_(to_backend), modern_(tables.format().modern()),
          full_tables_(tables.format().full_tables()), in_(packet.payload, packet.length), out_(output) {
        out_.clear();
    }

    bool rewrite(int id, bool& changed, int source = -1) {
        changed = true;
        if (to_backend_) {
            if (modern_) {
                if (id == 0x00) return acknowledgement();
                if (source == 0x01) {  // 26.x Attack -> 774 Interact(ATTACK)
                    std::int32_t target{};
                    if (!number(target) || !in_.empty()) return false;
                    out_.append_varint(1);
                    out_.append_u8(0);
                    return true;
                }
                if (source == 0x2e && tables_.format().since_26_3()) {  // Punch -> 774 Swing(MAIN_HAND)
                    out_.append_varint(0);
                    return in_.empty();
                }
                if (id == 0x19) return interact();
            }
            if (id == 0x37) return bytes(2) && stack() && in_.empty();
            if (id == 0x11) return click() && in_.empty();
            changed = false;
            return id >= 0 && id <= 0x41;
        }
        std::int32_t n{};
        if (full_tables_) {
            switch (id) {
            case 0x06: return bytes(8) && field(Registry::block_entity) && tail();
            case 0x07: return bytes(10) && field(Registry::block) && in_.empty();
            case 0x08: return bytes(8) && field(Registry::state) && in_.empty();
            case 0x0d: return tables_.append_biomes(in_, out_);
            case 0x10: return commands();
            case 0x2c: return chunks();
            case 0x2d: return level_event();
            case 0x2f: return value() && value() && lighting();  // Light Update
            case 0x30: return play_login(false);
            case 0x33: return entity_move(6);  // position
            case 0x34: return entity_move(8);  // position + rotation
            case 0x36: return entity_move(2);  // rotation
            case 0x39: return value() && field(Registry::menu) && tail();
            case 0x50: return play_login(true);
            case 0x52: return section_updates();
            case 0x5f:
                if (tables_.format().fixed_velocity()) return default_spawn();
                break;
            case 0x63:
                if (tables_.format().fixed_velocity()) {
                    std::array<double, 3> motion{};
                    return value() && lp_vector(motion) && fixed_velocity(motion);
                }
                break;
            case 0x6f: if (modern_) return clocks(); break;
            case 0x81: return attributes();
            default: break;
            }
        }
        switch (id) {
        case 0x01: return add_entity();
        case 0x03: return stats() && in_.empty();
        case 0x12:  // Set Content
            if (!value() || !value() || !number(n, 4096)) return false;
            for (int i = 0; i <= n; ++i) if (!stack()) return false;  // plus carried item
            return in_.empty();
        case 0x14: return value() && value() && bytes(2) && stack() && in_.empty();
        case 0x19: return value() && field(Registry::damage) && tail();
        case 0x2e:  // LevelParticles: ITEM and block-state options carry registry references
            if (!bytes(46)) return false;
            if (full_tables_) {
                if (!field(Registry::particle, 0, &n)) return false;
                if (n == 1 || n == 2 || n == 29 || n == 109 || n == 113)
                    return field(Registry::state) && in_.empty();
            } else if (!number(n, 114)) return false;
            return n == 47 ? stack() && in_.empty() : tail();
        case 0x3d: return value() && recipe_display() && in_.empty();
        case 0x48: return book() && in_.empty();
        case 0x4c: case 0x82: return value() && field(Registry::effect) && tail();
        case 0x5e: return stack() && in_.empty();
        case 0x61: return metadata() && in_.empty();
        case 0x64: {  // Set Equipment
            if (!value()) return false;
            for (int index = 0; index < 16; ++index) {
                std::uint8_t slot{};
                if (!byte(slot) || !stack()) return false;
                if (!(slot & 0x80)) return in_.empty();
            }
            return false;
        }
        case 0x6a: return value() && stack() && in_.empty();
        case 0x72: case 0x73: return field(Registry::sound, 1) && tail();
        case 0x80: return advancements();
        case 0x83: return recipes() && in_.empty();
        // These payloads can embed items, sounds or changed registry
        // types. A typed codec is required before exposing them to 773.
        case 0x24: case 0x28: case 0x32: case 0x84: return false;
        default:
            // The pinned packet tables have matching IDs. All 29,671
            // state IDs and all biome and block-entity IDs are identical.
            changed = false;
            return id >= 0 && id <= 0x8a;
        }
    }
};
}  // namespace

bool Client::incoming(PacketView& packet, std::string& why) {
    bool changed{};
    int id = packet.id;
    if (tables_->format().fixed_velocity()) id = tables_->backend(Registry::serverbound, packet.id);
    if (tables_->format().modern()) {
        // 0x2e carried recipe-book settings until 26.3 introduced Punch.
        id = packet.id == 0x01 ? 0x19 : packet.id == 0x2e && tables_->format().since_26_3() ? 0x3c :
             tables_->backend(Registry::serverbound, packet.id);
    }
    if (id < 0 || !Payload(*tables_, packet, incoming_, true).rewrite(id, changed, packet.id)) {
        why = "unsupported or malformed " + std::to_string(protocol()) +
              " serverbound PLAY packet " + std::to_string(packet.id);
        return false;
    }
    packet.id = id;
    if (changed) {
        packet.payload = incoming_.data();
        packet.length = incoming_.size();
    }
    return true;
}

bool Client::outgoing(const std::uint8_t*& data, std::size_t& length, std::string& why) {
    Reader input(data, length);
    outgoing_.clear();
    std::size_t copied = 0;
    while (!input.empty()) {
        const auto offset = input.position();
        PacketView frame;
        if (packet_next(input, frame) != FrameStatus::ok) {
            why = "invalid internal PLAY frame before protocol conversion";
            return false;
        }
        bool changed{};
        const int id = tables_->format().full_tables() ? tables_->client(Registry::clientbound, frame.id) : frame.id;
        if (id < 0 || !Payload(*tables_, frame, payload_, false).rewrite(frame.id, changed) ||
            (changed && payload_.size() + varint_size(id) > kMaxPacketLength)) {
            why = "unsupported 774 clientbound PLAY packet or value for " + std::to_string(protocol()) +
                  ": " + std::to_string(frame.id);
            return false;
        }
        if (!changed && frame.id == id) continue;
        if (offset != copied) outgoing_.append(data + copied, offset - copied);
        if (changed) packet_append(outgoing_, id, payload_.raw());
        else packet_append(outgoing_, id, frame.payload, frame.length);
        copied = input.position();
    }
    if (copied) {
        if (copied != length) outgoing_.append(data + copied, length - copied);
        data = outgoing_.data();
        length = outgoing_.size();
    }
    return true;
}

}  // namespace mc::net::protocol_compat
