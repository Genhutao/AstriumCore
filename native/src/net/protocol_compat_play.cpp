#include "protocol_compat.h"
#include "protocol_compat_765.h"
#include "protocol_compat_beacon.h"
#include "protocol_compat_component.h"
#include "protocol_compat_sign.h"
#include "lp_vec3.h"
#include "../world/furnace_data.h"

#include <algorithm>
#include <array>
#include <bit>
#include <bitset>
#include <chrono>
#include <cmath>
#include <limits>
#include <set>

namespace mc::net::protocol_compat {
namespace {
constexpr auto ok = CodecError::none;

// 1.16.x multiplexes border, title and combat messages. The combat packet
// precedes the shift from a chunk-wide update (ob) to per-section updates.
struct Group754 { int id = -1; std::uint8_t action = 0; };
constexpr Group754 group754(int type, bool early) {
    const int combat = early ? 0x32 : 0x31;
    switch (type) {
    case 0x58: return {0x3d, 0};
    case 0x57: return {0x3d, 1};
    case 0x56: return {0x3d, 2};
    case 0x2a: return {0x3d, 3};
    case 0x59: return {0x3d, 4};
    case 0x5a: return {0x3d, 5};
    case 0x70: return {0x4f, 0};
    case 0x6e: return {0x4f, 1};
    case 0x55: return {0x4f, 2};
    case 0x71: return {0x4f, 3};
    case 0x0e: return {0x4f, 4};
    case 0x41: return {combat, 0};
    case 0x40: return {combat, 1};
    case 0x42: return {combat, 2};
    default: return {};
    }
}

// Reads one bounded PLAY payload and replaces registry references only.
// The original backend packet and cached world data remain immutable.
class Payload {
    const Tables& tables_;
    bool to_backend_;
    bool modern_;
    bool full_tables_;
    Reader in_;
    WriteBuffer& out_;
    std::array<std::uint8_t, 8>* settings_;
    bool omit_end_sky_;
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
        // A named recipe consumes 774's display but sends only a verified
        // recipe key. Pre-component clients have no component ID table.
        if (in_book_entry_ && type == Registry::component && !tables_.format().item_components()) {
            if (source >= 104) return false;
            if (backend_id) *backend_id = source;
            return true;
        }
        const auto mapped = to_backend_ ? tables_.backend(type, source) : tables_.client(type, source);
        if (mapped < 0 && in_book_entry_ && type == Registry::item && source > 0 && source < 1505) {
            omit_entry_ = true;
            if (backend_id) *backend_id = source;
            return true;
        }
        if (mapped < 0) return false;
        const int origin = !to_backend_ && type == Registry::effect && tables_.format().legacy_effect_ids() ? 1 : 0;
        out_.append_varint(mapped + prefix + origin);
        if (backend_id) *backend_id = to_backend_ ? mapped : source;
        return true;
    }

    bool text() {
        std::int32_t n{};
        return number(n, 131068) && bytes(static_cast<unsigned>(n));
    }

    bool tag(std::uint8_t kind, unsigned depth) {
        return nbt765::skip_tag(in_, kind, depth, tags_left_);
    }

    bool nbt() {
        const auto start = in_.position();
        const auto* p = in_.current();
        std::uint8_t type{};
        if (in_.read_u8(type) != ok || !tag(type, 0)) return false;
        if (!to_backend_ && tables_.format().named_nbt()) {
            if (type != 10) return false;
            out_.append_u8(type);
            out_.append_u16(0);
            out_.append(p + 1, in_.position() - start - 1);
        } else out_.append(p, in_.position() - start);
        return true;
    }

    bool chat_component() {
        return tables_.format().json_components() ? json764::write(in_, out_) : nbt();
    }

    bool classic_boss_event() {
        std::int32_t op{}, color{}, style{};
        std::uint8_t flags{};
        if (!bytes(16) || !number(op, 5)) return false;
        if ((op == 0 || op == 3) && !chat_component()) return false;
        if ((op == 0 || op == 2) && !bytes(4)) return false;
        if ((op == 0 || op == 4) && (!number(color, 6) || !number(style, 4))) return false;
        if ((op == 0 || op == 5) && (!byte(flags) || flags > 7)) return false;
        return in_.empty();
    }

    // 1.20.2/4 read an ExitPortal compound. Starting in 1.20.5 the
    // BlockPos codec stores an exit_portal int array. Preserve all other
    // fields, including the animation age, and never mutate the chunk.
    bool classic_gateway() {
        std::uint8_t kind{};
        if (!byte(kind) || kind != 10) return false;
        if (tables_.format().named_nbt()) out_.append_u16(0);
        bool exit_seen = false;
        while (tags_left_) {
            const auto* begin = in_.current();
            const auto pos = in_.position();
            if (in_.read_u8(kind) != ok) return false;
            if (!kind) {
                out_.append_u8(0);
                return true;
            }
            std::uint16_t n{};
            if (in_.read_u16(n) != ok || n > in_.remaining()) return false;
            const std::string_view key(reinterpret_cast<const char*>(in_.current()), n);
            if (!in_.advance(n) || key == "ExitPortal") return false;
            if (key != "exit_portal") {
                if (!tag(kind, 1)) return false;
                out_.append(begin, in_.position() - pos);
                continue;
            }
            std::int32_t count{};
            if (exit_seen || kind != 11 || in_.read_i32(count) != ok || count != 3) return false;
            exit_seen = true;
            --tags_left_;
            constexpr std::uint8_t header[]{10, 0, 10, 'E','x','i','t','P','o','r','t','a','l'};
            out_.append(header, sizeof(header));
            for (std::uint8_t axis = 'X'; axis <= 'Z'; ++axis) {
                out_.append_u8(3);
                out_.append_u16(1);
                out_.append_u8(axis);
                if (!bytes(4)) return false;
            }
            out_.append_u8(0);
        }
        return false;
    }

    bool block_entity_tag(int kind) {
        if (in_.empty()) return false;
        if (!*in_.current()) return bytes(1);
        if (kind == 7 && tables_.protocol() < 770)
            return sign_projection(in_, out_, tables_.format());
        if (kind == 15 && tables_.format().legacy_effect_ids())
            return beacon_wire::legacy_tile(tables_, in_, out_);
        if (kind == 22 && tables_.protocol() <= 765) return classic_gateway();
        return nbt();
    }

    bool block_entity(const std::array<std::int32_t, 3>* position = nullptr) {
        int kind{};
        if (tables_.format().split_chunk_light()) {
            // Through 1.17.1 an action byte selects the tile update.
            if (in_.read_varint(kind) != ok || (kind != 7 && kind != 15 && kind != 22)) return false;
            out_.append_u8(kind == 7 ? 9 : kind == 15 ? 3 : 8);
            if (position) return legacy_identity(kind, *position);
        } else if (!field(Registry::block_entity, 0, &kind)) return false;
        return block_entity_tag(kind);
    }

    bool live_block_entity() {
        if (!tables_.format().classic_world()) return bytes(8) && block_entity() && in_.empty();
        // 1.16's base tile loader also replaces its position from the
        // document. A public update without x/y/z would move it to 0,0,0.
        std::int64_t packed{};
        if (in_.read_i64(packed) != ok) return false;
        const auto bits = std::bit_cast<std::uint64_t>(packed);
        const std::array<std::int32_t, 3> position{
            static_cast<std::int32_t>(packed >> 38), static_cast<std::int32_t>(bits & 4095),
            static_cast<std::int32_t>(std::bit_cast<std::int64_t>(bits << 26) >> 38)};
        if (position[1] > 255) return false;
        out_.append_i64(packed);
        return block_entity(&position) && in_.empty();
    }

    // A 1.17 chunk carries a list of named NBT compounds. Reconstitute
    // identity for live data. Saved NBT can already contain x/y/z/id,
    // in which case those fields must agree with the section envelope.
    bool chunk_entity_117(int cx, int cz, unsigned sections) {
        std::uint8_t xz{};
        std::uint16_t y{};
        std::int32_t kind{};
        if (in_.read_u8(xz) != ok || in_.read_u16(y) != ok || in_.read_varint(kind) != ok || in_.empty())
            return false;
        const auto sy = std::bit_cast<std::int16_t>(y);
        if (sections == 24 ? sy < -64 || sy > 319 : sy < 0 || sy > 255) return false;
        return legacy_identity(kind, {cx * 16 + (xz >> 4), sy, cz * 16 + (xz & 15)});
    }

    bool legacy_identity(int kind, const std::array<std::int32_t, 3>& position) {
        const auto id = tables_.legacy_key(Registry::block_entity, kind);
        if (id.empty() || in_.empty()) return false;
        const auto start = out_.size();
        if (!*in_.current()) {
            if (!in_.advance(1)) return false;
            out_.append_i32(0x0a000000); // empty named compound
        } else if (!block_entity_tag(kind)) return false;
        if (out_.size() < start + 4 || out_.raw()[start] != 10 || out_.raw().back()) return false;
        const auto tail_input = in_;
        in_.reset(out_.data() + start + 3, out_.size() - start - 4);
        bool has_id = false;
        std::array<bool, 3> axes{};
        while (!in_.empty()) {
            std::uint8_t type{};
            std::uint16_t length{};
            if (in_.read_u8(type) != ok || !type || in_.read_u16(length) != ok || length > in_.remaining())
                return false;
            const std::string_view key(reinterpret_cast<const char*>(in_.current()), length);
            if (!in_.advance(length)) return false;
            if (key == "id") {
                if (has_id || type != 8 || in_.read_u16(length) != ok || length > in_.remaining()) return false;
                const std::string_view saved(reinterpret_cast<const char*>(in_.current()), length);
                if ((saved != id && saved != id.substr(10)) || !in_.advance(length)) return false;
                has_id = true;
            } else if (key.size() == 1 && key[0] >= 'x' && key[0] <= 'z') {
                const auto axis = static_cast<unsigned>(key[0] - 'x');
                std::int32_t value{};
                if (axes[axis] || type != 3 || in_.read_i32(value) != ok || value != position[axis]) return false;
                axes[axis] = true;
            } else if (!tag(type, 1)) return false;
        }
        in_ = tail_input;
        out_.raw().pop_back();
        if (!has_id) {
            out_.append_u8(8);
            out_.append_u16(2);
            out_.append_u16(0x6964); // id
            out_.append_u16(static_cast<std::uint16_t>(id.size()));
            out_.append(reinterpret_cast<const std::uint8_t*>(id.data()), id.size());
        }
        for (unsigned axis = 0; axis < 3; ++axis) {
            if (axes[axis]) continue;
            out_.append_u8(3);
            out_.append_u16(1);
            out_.append_u8(static_cast<std::uint8_t>('x' + axis));
            out_.append_i32(position[axis]);
        }
        out_.append_u8(0);
        return out_.size() < kMaxPacketLength;
    }

    // Before 1.21.5 several components carried an individual tooltip flag.
    // The older hidden state cannot be discarded on a creative write.
    bool tooltip() {
        if (tables_.protocol() >= 770) return true;
        std::uint8_t visible{};
        if (to_backend_) return in_.read_u8(visible) == ok && visible == 1;
        out_.append_u8(1);
        return true;
    }

    bool shulker_data() {
        const bool legacy = tables_.protocol() < 773;
        std::int32_t id{};
        if ((!legacy || !to_backend_) && in_.read_varint(id) != ok) return false;
        if (!legacy && full_tables_ && to_backend_) id = tables_.backend(Registry::block_entity, id);
        if ((!legacy || !to_backend_) && id != nbt765::box_type) return false;
        std::string_view values;
        if (!nbt765::read_box_data(in_, legacy && to_backend_, values)) return false;
        if (!legacy || to_backend_) {
            id = full_tables_ && !to_backend_ ? tables_.client(Registry::block_entity, nbt765::box_type)
                                              : nbt765::box_type;
            if (id < 0) return false;
            out_.append_varint(id);
        }
        nbt765::write_box_data(out_, legacy && !to_backend_, values);
        return true;
    }

    bool shulker_lock() {
        if (tables_.protocol() >= 770) return !in_.empty() && *in_.current() == 10 && nbt();
        if (!tables_.format().pre_1_21_2()) return nbt765::json_key_lock(in_, out_, to_backend_);
        std::string_view key;
        if (to_backend_) {
            std::uint8_t kind{};
            if (in_.read_u8(kind) != ok || kind != 8 || !nbt765::read_string(in_, key)) return false;
            nbt765::write_key_lock(out_, key);
        } else {
            if (!nbt765::read_key_lock(in_, key)) return false;
            out_.append_u8(8);
            nbt765::name(out_, key);
        }
        return true;
    }

    bool component(int backend_id, unsigned depth, int item) {
        std::int32_t n{};
        std::uint8_t present{};
        switch (backend_id) {
        case 0: case 6: case 9: return nbt();  // custom data, custom name, item name
        case 1: case 2: case 3: case 12: case 19: case 31: case 44: case 46: case 61: case 71:
            return value();
        case 4: return tooltip();
        case 20: case 34: return true;
        case 22: // intangible_projectile has a Codec.unit fallback, encoded as empty anonymous NBT.
            return in_.remaining() >= 2 && in_.current()[0] == 10 && in_.current()[1] == 0 && bytes(2);
        case 10: case 35: case 69: return text();
        case 11:  // Lore
            if (!number(n, 256)) return false;
            for (int i = 0; i < n; ++i) if (!nbt()) return false;
            return true;
        case 13: case 41:  // Applied or stored enchantments
            if (!number(n, 43)) return false;
            for (int i = 0; i < n; ++i) if (!field(Registry::enchantment) || !value()) return false;
            return tooltip();
        case 17:  // Custom model data lists: floats, booleans, strings, colors
            // Earlier custom model data is just a single integer. Never
            // misinterpret that integer as a list length on creative writes.
            if (tables_.protocol() <= 768) return false;
            if (!number(n, 4096) || !bytes(4U * n) || !number(n, 4096) ||
                !bytes(static_cast<unsigned>(n)) || !number(n, 4096)) return false;
            for (int i = 0; i < n; ++i) if (!text()) return false;
            return number(n, 4096) && bytes(4U * n);
        case 18:  // Tooltip display: hide all and the hidden component ID set
            if (!boolean(present) || !number(n, 104)) return false;
            for (int i = 0; i < n; ++i) if (!field(Registry::component)) return false;
            return true;
        case 21: return boolean(present);
        case 25: return stack(depth + 1, true);
        case 42: return bytes(4) && tooltip();
        case 43: case 50: return bytes(4);
        case 47: case 48:
            if (!number(n, 256)) return false;
            for (int i = 0; i < n; ++i) if (!stack(depth + 1, true)) return false;
            return true;
        case 58: return !depth && nbt765::shulker(item) && shulker_data();
        case 76: return !depth && nbt765::shulker(item) && shulker_lock();
        case 67:  // Plain firework rocket. Flight and explosion count are both VarInts.
            return item == 1242 && number(n, 3) && n > 0 && number(n, 0);
        case 73: {
            // The generic component allows 256 entries, but a shulker has
            // only 27 slots. The backend prohibits containers in containers.
            if (depth || !number(n, nbt765::shulker(item) ? nbt765::box_slots : 256)) return false;
            for (int i = 0; i < n; ++i) if (!stack(depth + 1, false, false, true)) return false;
            return true;
        }
        case 49:  // Ordinary potion with no custom effects
            if (!boolean(present) || (present && !value()) ||
                !boolean(present) || (present && !bytes(4)) || !number(n, 0)) return false;
            if (tables_.protocol() < 768) {
                if (to_backend_) out_.append_u8(0);  // no custom potion suffix
                else if (in_.read_u8(present) != ok || present) return false;
                return true;
            }
            return boolean(present) && (!present || text());
        case 51:  // suspicious stew: effect holder and duration per entry
            if (!number(n, 256)) return false;
            for (int i = 0; i < n; ++i) if (!field(Registry::effect) || !value()) return false;
            return true;
        case 54:
            // Before 1.21.4 the material list ends at redstone. The 766
            // vanilla pack also lacks bolt and flow (holder indices 1, 5).
            if (tables_.protocol() == 766) {
                if (!number(n, 10) || n == 0 || in_.read_varint(n) != ok || n <= 0) return false;
                if (to_backend_) {
                    if (n > 16) return false;
                    out_.append_varint(n < 4 ? n + 1 : n + 2);
                } else {
                    if (n > 18 || n == 1 || n == 5) return false;
                    out_.append_varint(n < 5 ? n - 1 : n - 2);
                }
                return tooltip();
            }
            if (tables_.protocol() <= 768)
                return number(n, 10) && n > 0 && number(n, 18) && n > 0 && tooltip();
            return value() && value() && tooltip();
        case 74:  // Block state properties
            if (!number(n, 64)) return false;
            for (int i = 0; i < n; ++i) if (!text() || !text()) return false;
            return true;
        default: return false;  // No speculative pass-through of a component's unknown payload.
        }
    }

    bool stack(unsigned depth = 0, bool template_entry = false, bool required = false,
               bool contained = false, bool creative = false) {
        if (!tables_.format().item_components() && !in_book_entry_) {
            return to_backend_ ? nbt765::read_item(tables_, in_, out_, false)
                               : nbt765::write_item(tables_, in_, out_);
        }
        if (depth > 8) return false;
        // 26.x uses ItemStackTemplate (item, count, patch) in displays,
        // charged projectiles, bundles and use remainders. Container slots
        // wrap that template in a presence byte. Outer inventory stacks
        // still use the ordinary count-first codec with zero for empty slots.
        const bool as_template = modern_ && (template_entry || contained);
        std::int32_t count{}, added{}, removed{};
        int id{};
        if (as_template && to_backend_) {
            if (contained) {
                std::uint8_t present{};
                if (in_.read_u8(present) != ok || present > 1) return false;
                if (!present) {
                    out_.append_varint(0);
                    return true;
                }
            }
            std::int32_t wire_id{};
            if (in_.read_varint(wire_id) != ok || wire_id <= 0 ||
                (id = tables_.backend(Registry::item, wire_id)) <= 0 ||
                !number(count, 127) || !count) return false;
            out_.append_varint(id);
        } else {
            if (in_.read_varint(count) != ok || count < 0 || count > 127) return false;
            if (!as_template) out_.append_varint(count);
            else if (contained) out_.append_u8(count != 0 ? 1 : 0);
            if (!count) return !required && (!as_template || contained);
            if (!field(Registry::item, 0, &id) || !id) return false;
            if (as_template) out_.append_varint(count);
        }
        if (contained && (count > 99 || nbt765::shulker(id))) return false;
        if (!number(added, 104) || !number(removed, 104 - added)) return false;
        std::bitset<104> seen;
        for (int i = 0; i < added + removed; ++i) {
            int type{};
            if (!field(Registry::component, 0, &type) || seen[static_cast<unsigned>(type)]) return false;
            seen.set(static_cast<unsigned>(type));
            if (i < added && type == 73 && nbt765::shulker(id) && count != 1) return false;
            if (i < added) {
                // The top-level creative patch is delimited from 1.21.5 on.
                // Nested stacks remain ordinary. The converted component may
                // change length when registry numbers or stack formats differ.
                const bool delimited = creative && tables_.protocol() >= 770;
                std::int32_t length{};
                if (delimited && (in_.read_varint(length) != ok || length < 0 ||
                                  static_cast<std::size_t>(length) > in_.remaining())) return false;
                const auto available = in_.remaining(), begin = out_.size();
                if (!component(type, depth, id)) return false;
                if (delimited && available - in_.remaining() != static_cast<std::size_t>(length)) return false;
                if (creative) {
                    const auto end = out_.size();
                    if (end - begin > 32768) return false;
                    out_.append_varint(static_cast<int>(end - begin));
                    auto* start = out_.raw().data();
                    std::rotate(start + begin, start + end, start + out_.size());
                }
            }
        }
        return true;
    }

    bool trade_item(bool cost) {
        if (!tables_.format().item_components()) {
            using Form = nbt765::ItemForm;
            return nbt765::write_item(tables_, in_, out_, cost ? Form::trade_cost : Form::trade_result);
        }
        if (!cost) return stack(0, false, true);
        // The exact ItemCost predicate has no removals. Apply the same
        // registry and component translation as the eventual inventory item.
        int id{};
        std::int32_t count{}, added{};
        if (!field(Registry::item, 0, &id) || !id || !number(count, 127) || !count ||
            !number(added, 104)) return false;
        std::bitset<104> seen;
        for (int i = 0; i < added; ++i) {
            int type{};
            if (!field(Registry::component, 0, &type) || type < 0 || type >= 104 ||
                seen[static_cast<unsigned>(type)] || !component(type, 0, id)) return false;
            seen.set(static_cast<unsigned>(type));
        }
        return true;
    }

    bool merchant_offers() {
        std::int32_t menu{}, size{}, detail{};
        // MerchantOffers uses a VarInt window id even on 1.16. Through 1.18.2
        // the list size is an unsigned byte and cost B has a separate flag.
        if (!number(menu, 127) || menu == 0 || in_.read_varint(size) != ok ||
            size < 0 || size > 255) return false;
        const auto format = tables_.format();
        if (format.pre_1_19()) out_.append_u8(static_cast<std::uint8_t>(size));
        else out_.append_varint(size);
        std::uint8_t flag{};
        for (int i = 0; i < size; ++i) {
            if (!trade_item(true) || !trade_item(false) ||
                in_.read_u8(flag) != ok || flag > 1) return false;
            if (format.pre_1_19() || format.item_components() || !flag) out_.append_u8(flag);
            if (flag && !trade_item(true)) return false;
            // Preserve stock, XP, the signed special price and demand exactly.
            std::int32_t multiplier{};
            if (!boolean(flag) || !bytes(16) || in_.read_i32(multiplier) != ok ||
                !std::isfinite(std::bit_cast<float>(multiplier))) return false;
            out_.append_i32(multiplier);
            if (!bytes(4)) return false;
        }
        return number(detail) && number(detail) && boolean(flag) && boolean(flag) && in_.empty();
    }

    bool predicted_shots(std::int32_t size) {
        if (size != 0 && size != 1 && size != 3) return false;
        for (int i = 0; i < size; ++i) {
            std::int32_t count{}, id{}, added{}, removed{}, marker{};
            if (in_.read_varint(count) != ok || count != 1 || in_.read_varint(id) != ok ||
                in_.read_varint(added) != ok || added < 0 || added > 1 ||
                in_.read_varint(removed) != ok || removed) return false;
            const auto arrow = tables_.backend(Registry::item, id);
            if (arrow != 895 && arrow != 1292) return false;
            if (added && (in_.read_varint(marker) != ok || tables_.backend(Registry::component, marker) != 22 ||
                in_.remaining() < 2 || in_.current()[0] != 10 || in_.current()[1] || !in_.advance(2))) return false;
        }
        return true;
    }

    // 1.20.5 through 1.21.4 predict actual stacks instead of component
    // hashes. Only the inventory code may choose the result of the click.
    bool predicted_stack(bool contained = false) {
        std::int32_t count{}, source{}, added{}, removed{};
        if (in_.read_varint(count) != ok || count < 0 || count > (contained ? 99 : 127)) return false;
        if (!count) {
            if (!contained) out_.append_u8(0);
            return true;
        }
        if (in_.read_varint(source) != ok || source <= 0 ||
            in_.read_varint(added) != ok || added < 0 || added > 5 ||
            in_.read_varint(removed) != ok || removed != 0) return false;
        const int item = tables_.backend(Registry::item, source);
        if (item <= 0 || (contained && nbt765::shulker(item))) return false;
        if (!added) {
            if (contained) return true;
            out_.append_u8(1);
            out_.append_varint(item);
            out_.append_varint(count);
            out_.append_varint(0);
            out_.append_varint(0);
            return true;
        }
        if (count != 1 && item != 1293) return false;
        const bool durable = furnace_item_in_tag("enchantable/durability", furnace_item_name_by_id(item)) != 0;
        std::bitset<104> seen;
        for (int i = 0; i < added; ++i) {
            std::int32_t type{}, n{};
            if (in_.read_varint(type) != ok || type < 0) return false;
            const int key = tables_.backend(Registry::component, type);
            if (key < 0 || key >= 104 || seen[static_cast<unsigned>(key)]) return false;
            seen.set(static_cast<unsigned>(key));
            if (key == 0 || key == 6 || (!contained && nbt765::shulker(item) && (key == 58 || key == 76))) {
                const auto size = out_.size();
                if (!component(key, contained ? 1U : 0U, item)) return false;
                out_.raw().resize(size); // a prediction must not change the authoritative patch
                continue;
            }
            if (key == 4 && durable) {
                if (!tooltip()) return false;
                continue;
            }
            if (key == 49 && nbt765::potion(item)) {
                std::uint8_t present{};
                if (in_.read_u8(present) != ok || present > 1 ||
                    (present && (in_.read_varint(n) != ok || n < 0 || n >= 46)) ||
                    in_.read_u8(present) != ok || present || in_.read_varint(n) != ok || n ||
                    (tables_.protocol() >= 768 && (in_.read_u8(present) != ok || present))) return false;
                continue;
            }
            if (in_.read_varint(n) != ok || n < 0) return false;
            if ((key == 3 || key == 19) && durable) continue;
            if (key == 47 && item == 1339) {
                if (!predicted_shots(n)) return false;
                continue;
            }
            if (key == 73 && !contained && nbt765::shulker(item)) {
                if (n > nbt765::box_slots) return false;
                for (int j = 0; j < n; ++j) if (!predicted_stack(true)) return false;
                continue;
            }
            if (n == 0 || n > 43 || !((key == 13 && durable) || (key == 41 && item == 1244))) return false;
            std::bitset<43> enchants;
            for (int j = 0; j < n; ++j) {
                std::int32_t id{}, level{};
                if (in_.read_varint(id) != ok || id < 0 || in_.read_varint(level) != ok ||
                    level <= 0 || level > 255) return false;
                const int mapped = tables_.backend(Registry::enchantment, id);
                if (mapped < 0 || mapped >= 43 || enchants[static_cast<unsigned>(mapped)]) return false;
                enchants.set(static_cast<unsigned>(mapped));
            }
            if (!tooltip()) return false;
        }
        // A validated, populated prediction has no equivalent patch hash.
        // Report it as absent. Never forward its values into a write path.
        if (!contained) out_.append_u8(0);
        return true;
    }

    bool hashed() {
        if (!tables_.format().item_components()) return nbt765::read_item(tables_, in_, out_, true);
        if (!tables_.format().hashed_clicks()) return predicted_stack();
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

    bool window() {
        if (!tables_.format().pre_1_21_2()) return value();
        // Old menus use one byte. In particular, -1 and -2 are reserved
        // Set Slot channels, never a valid click/close target.
        std::uint8_t id{};
        return byte(id) && id <= 127;
    }

    bool classic_cooldown() {
        // Through 1.21.1 the cooldown payload starts with an item ID.
        // Resolve the group against 774 before remapping that item.
        std::string group;
        std::int32_t ticks{};
        if (in_.read_string(group, 32767) != ok ||
            in_.read_varint(ticks) != ok || ticks < 0 || !in_.empty()) return false;
        const auto colon = group.find(':');
        constexpr std::string_view alphabet = "abcdefghijklmnopqrstuvwxyz0123456789_.-";
        if (!colon || colon == std::string::npos || colon + 1 == group.size() ||
            group.find_first_not_of(alphabet) != colon ||
            group.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789_.-/", colon + 1)
                != std::string::npos) return false;
        // A plugin can set a valid group unrelated to any item. The
        // server still enforces its timer. Such groups have no overlay
        // on this wire, so an empty result suppresses just this packet.
        const int source = furnace_item_id_by_name(group.c_str());
        if (source <= 0) return true;
        const auto item = tables_.client(Registry::item, source);
        if (item <= 0) return true;
        out_.append_varint(item);
        out_.append_varint(ticks);
        return true;
    }

    bool click() {
        std::int32_t n{};
        if (!window() || (tables_.format().menu_state() && !value()) ||
            !bytes(3) || !value() || !number(n, 128)) return false;
        for (int i = 0; i < n; ++i) if (!bytes(2) || !hashed()) return false;
        return hashed();
    }

    // DragonBreathParticleOption first carries a power float in 1.21.9.
    // Both a level particle and an AreaEffectCloud use the same codec.
    bool breath_power() {
        std::int32_t raw{};
        if (in_.read_i32(raw) != ok || !std::isfinite(std::bit_cast<float>(raw))) return false;
        if (tables_.protocol() >= 773) out_.append_i32(raw);
        return true;
    }

    bool particle_options(int particle, bool allow_raw) {
        if (particle == 8) return breath_power() && in_.empty();
        if (particle == 22 || particle == 23 || particle == 58) return in_.empty();
        if (full_tables_ && (particle == 1 || particle == 2 || particle == 29 ||
                             particle == 109 || particle == 113))
            return field(Registry::state) && in_.empty();
        if (particle == 47) return stack() && in_.empty();
        return allow_raw ? tail() : in_.empty();
    }

    bool level_particles() {
        const auto* header = in_.current();
        if (!in_.advance(46) || header[0] > 1 || header[1] > 1) return false;
        const auto protocol = tables_.protocol();
        int particle{};
        if (protocol >= 777) {
            // 26.3+ moves the complete option to the front, expands a
            // scalar maximum speed to xyz and uses a VarInt count. The
            // stock scalar constructor selects RandomizationType.DEFAULT.
            if (!field(Registry::particle, 0, &particle) || !particle_options(particle, true)) return false;
            Reader tail_fields(header + 38, 8);
            std::int32_t speed{}, count{};
            if (tail_fields.read_i32(speed) != ok || !std::isfinite(std::bit_cast<float>(speed)) ||
                tail_fields.read_i32(count) != ok || count < 0) return false;
            out_.append(header, 38);
            for (int i = 0; i < 3; ++i) out_.append_i32(speed);
            out_.append_varint(count);
            out_.append_varint(0);
            return true;
        }
        if (protocol <= 758) {
            if (in_.read_varint(particle) != ok || particle < 0) return false;
            const int mapped = tables_.client(Registry::particle, particle);
            if (mapped < 0) return false;
            out_.append_i32(mapped);
        } else if (protocol <= 765) {
            // 1.19–1.20.4 place only the particle type ahead of the flags.
            if (!field(Registry::particle, 0, &particle)) return false;
        }
        out_.append_u8(header[0]);
        if (protocol >= 769) out_.append_u8(header[1]);  // alwaysShow
        out_.append(header + 2, 44);
        if (protocol > 765 &&
            !(full_tables_ ? field(Registry::particle, 0, &particle) : number(particle, 114))) return false;
        return particle_options(particle, protocol > 765);
    }

    bool metadata(int tracked) {
        if (!value()) return false;
        for (int i = 0; i <= 255; ++i) {
            std::uint8_t index{};
            if (in_.read_u8(index) != ok) return false;
            if (index == 0xff) {
                out_.append_u8(index);
                return true;
            }
            std::int32_t serializer{};
            std::uint8_t present{};
            if (in_.read_varint(serializer) != ok || serializer < 0 || serializer > 64) return false;
            if (serializer == 27) {
                // The pinned CONFIG tables agree on cold, temperate, warm.
                // Serializer IDs follow registration order, not field order.
                std::int32_t variant{};
                if (index != 17 || in_.read_varint(variant) != ok || variant < 0 || variant > 2) return false;
                if (tables_.protocol() < 770) {
                    if (tracked != 26) return false;
                    continue;  // Older chickens have no variant. Keep the baby flag.
                }
                out_.append_u8(index);
                out_.append_varint(modern_ ? 30 : tables_.protocol() < 773 ? 28 : 27);
                out_.append_varint(variant);
                continue;
            }
            if (tracked == 39 && index == 8) {
                // A thrown blue/brown egg may use the old projectile's
                // default appearance. A real inventory item never takes
                // this branch, nor can such a stack travel back to 774.
                Reader probe = in_;
                std::int32_t count{}, item{}, added{}, removed{};
                if (serializer != 7 || probe.read_varint(count) != ok) return false;
                if (count == 1 && probe.read_varint(item) == ok && (item == 1032 || item == 1033)) {
                    if (probe.read_varint(added) != ok || added ||
                        probe.read_varint(removed) != ok || removed) return false;
                    in_ = probe;
                    continue;
                }
            }
            if ((tracked == 6 || tracked == 123 || tracked == 135) && index >= 8) {
                // 767 AbstractArrow has only the shared flags and piercing
                // bytes. Its subclasses start at 10, not 11. An in-ground
                // boolean sent as a colour would corrupt the old data map.
                if (index == 10) {
                    if (serializer != 8 || in_.read_u8(present) != ok || present > 1) return false;
                    continue;  // The old simulation uses the position and velocity updates.
                }
                if (index < 10) {
                    if (serializer != 0) return false;
                } else {
                    const bool colour = tracked == 6 && index == 11 && serializer == 1;
                    const bool trident = tracked == 135 && ((index == 11 && serializer == 0) ||
                                                              (index == 12 && serializer == 8));
                    if (!colour && !trident) return false;
                    --index;
                }
            }
            if (tracked == 3 && index >= 8) {
                // 1.20.2/4 retain a separate cloud colour at slot 9.
                if (index == 9 && serializer == 8) index = 10;
                else if (index == 10 && serializer == 16) index = 11;
                else if (index != 8 || serializer != 3) return false;
            }
            // 1.17 introduced frozen ticks at base entity index 7.
            if (tables_.format().classic_world() && index == 7) {
                std::int32_t frozen{};
                if (serializer != 1 || in_.read_varint(frozen) != ok || frozen < 0) return false;
                continue;
            }
            out_.append_u8(tables_.format().classic_world() && index > 7
                ? static_cast<std::uint8_t>(index - 1) : index);
            // Registry order, independent of metadata slot numbers. 761
            // has one optional state at 14 (0 = absent), then NBT at 15,
            // particle at 16, optional integer at 18 and pose at 19.
            int wire_type = serializer;
            if (tables_.format().pre_1_19_4()) {
                if (serializer == 14 || serializer == 15) return false;
                if (serializer >= 18 && serializer <= 20) --wire_type;
                // 1.19.1/2 registers no LONG after the integer serializer.
                if (tables_.format().pre_1_19_3() && serializer > 2) --wire_type;
            } else if (tables_.protocol() < 773 && (serializer == 16 ||
                       (serializer >= 18 && serializer <= 20 && tables_.protocol() >= 766))) {
                ++wire_type;
            }
            out_.append_varint(wire_type);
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
            case 5: if (!chat_component()) return false; break;
            case 6: if (!boolean(present) || (present && !chat_component())) return false; break;
            case 7: if (!stack()) return false; break;
            case 9: if (!bytes(12)) return false; break;
            case 10: if (!bytes(8)) return false; break;
            case 11: if (!boolean(present) || (present && !bytes(8))) return false; break;
            case 13: if (!boolean(present) || (present && !bytes(16))) return false; break;
            case 16: {
                int particle{};
                if (tables_.protocol() <= 765 && tracked != 3) return false;
                if (!(full_tables_ ? field(Registry::particle, 0, &particle) : number(particle)) ||
                    particle != 8 || !breath_power()) return false;
                break;
            }
            case 18: {
                // Villager type, profession and level are plain VarInts.
                std::int32_t type{}, profession{}, level{};
                if (index != 18 || !number(type, 6) || !number(profession, 14) ||
                    !number(level, 5) || level == 0) return false;
                break;
            }
            default: return false;
            }
        }
        return false;
    }

    bool resin_cut() {
        // 1.21.2/3 lack the entire resin input group. Only skip the four
        // single-input displays, never a partial list for a usable input:
        // menu buttons are numbered within the selected input's group.
        auto probe = in_;
        std::int32_t size{}, input{}, kind{}, count{}, item{}, added{}, removed{};
        if (probe.read_varint(size) != ok || size != 2 ||
            probe.read_varint(input) != ok || input != 414 ||
            probe.read_varint(kind) != ok || kind != 3 ||
            probe.read_varint(count) != ok || probe.read_varint(item) != ok ||
            item < 415 || item > 418 || count != (item == 416 ? 2 : 1) ||
            probe.read_varint(added) != ok || added != 0 ||
            probe.read_varint(removed) != ok || removed != 0) return false;
        return in_.advance(probe.position() - in_.position());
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
        if (in_.read_varint(recipes) != ok || recipes < 0 || recipes > 8192) return false;
        const bool filter = tables_.protocol() <= 768;
        const auto start = out_.size();
        if (!filter) out_.append_varint(recipes);
        std::int32_t accepted = 0;
        for (int i = 0; i < recipes; ++i) {
            if (filter && resin_cut()) continue;
            if (!ingredient() || !slot_display()) return false;
            ++accepted;
        }
        if (filter) {
            WriteBuffer size;
            size.append_varint(accepted);
            out_.raw().insert(out_.raw().begin() + static_cast<std::ptrdiff_t>(start),
                              size.raw().begin(), size.raw().end());
        }
        return true;
    }

    bool item_tag() {
        if (tables_.protocol() >= 770) return text();
        std::int32_t n{};
        if (in_.read_varint(n) != ok || n < 1 || n > 32767 ||
            static_cast<unsigned>(n) > in_.remaining()) return false;
        const std::string_view key(reinterpret_cast<const char*>(in_.current()), static_cast<unsigned>(n));
        if (tables_.protocol() <= 768 && key == "minecraft:pale_oak_logs") {
            // A winter-drop experiment in 1.21.2/3. The vanilla pack
            // has no such item tag to bind in a recipe display.
            if (!in_book_entry_) return false;
            omit_entry_ = true;
        }
        if (key == "minecraft:eggs") {
            // Vanilla cake and pumpkin pie used one ordinary egg until
            // 1.21.5 introduced blue/brown eggs and the eggs item tag.
            // Both TagSlotDisplay -> ItemSlotDisplay and a singleton
            // ingredient use the one-byte discriminator 2 followed by ID.
            const int egg = tables_.client(Registry::item, 1031);
            if (egg < 1 || out_.empty()) return false;
            out_.raw().back() = 2;
            out_.append_varint(egg);
            return in_.advance(key.size());
        }
        out_.append_varint(n);
        return bytes(key.size());
    }

    bool ingredient() {
        std::int32_t n{};
        if (!number(n, 4097)) return false;
        if (!n) return item_tag();  // tag key, otherwise the size is encoded as n+1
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
            return item_tag();
        case 5: { // SmithingTrim
            if (!slot_display(depth + 1) || !slot_display(depth + 1)) return false;
            if (tables_.format().named_recipes() || tables_.protocol() >= 770) return value();
            // The 1.21.4 third field is a SlotDisplay of the template
            // item. Later versions send a trim-pattern holder (id + 1).
            // Indexed by pinned 774 pattern order, verified by the exporter.
            constexpr std::array templates{
                1444,1429,1428,1432,1443,1442,1441,1436,1427,
                1439,1440,1435,1437,1434,1433,1431,1438,1430};
            if (in_.read_varint(n) != ok || n <= 0 || static_cast<unsigned>(n) > templates.size()) return false;
            const int item = tables_.client(Registry::item, templates[static_cast<unsigned>(n - 1)]);
            if (item <= 0) return false;
            out_.append_varint(2);
            out_.append_varint(item);
            return true;
        }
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

    void named_header(int action, int count) {
        // 767 INIT(0), ADD(1) and REMOVE(2) all carry the recipe settings.
        out_.append_varint(action);
        // pl in 1.16/1.16.1 exposes only crafting and furnace settings.
        out_.append(settings_->data(), tables_.format().early_1_16() ? 4 : settings_->size());
        out_.append_varint(count);
    }

    bool named_settings() {
        if (!settings_ || in_.remaining() != settings_->size()) return false;
        for (auto& setting : *settings_)
            if (in_.read_u8(setting) != ok || setting > 1) return false;
        // An empty ADD applies all settings and leaves the book intact.
        named_header(1, 0);
        return true;
    }

    bool named_remove() {
        std::int32_t count{}, accepted{};
        if (!settings_ || in_.read_varint(count) != ok || count < 0 || count > 8192) return false;
        WriteBuffer keys;
        for (int i = 0; i < count; ++i) {
            std::int32_t display{};
            if (in_.read_varint(display) != ok || display < 0) return false;
            const auto& name = tables_.recipe_name(display);
            if (name.empty()) continue;
            keys.append_string(name);
            ++accepted;
        }
        if (!in_.empty()) return false;
        named_header(2, accepted);
        if (!keys.empty()) out_.append(keys.data(), keys.size());
        return true;
    }

    bool named_action(bool placement) {
        std::string key;
        if ((placement && !window()) || in_.read_string(key, 192) != ok) return false;
        const int display = tables_.recipe_display(key);
        if (display < 0) return false;
        out_.append_varint(display);
        std::uint8_t all{};
        return (!placement || boolean(all)) && in_.empty();
    }

    bool book() {
        std::int32_t count{}, accepted{};
        if (in_.read_varint(count) != ok || count < 0 || count > 8192) return false;
        const bool named = tables_.format().named_recipes();
        WriteBuffer entries, highlights;
        int highlighted = 0;
        for (int i = 0; i < count; ++i) {
            std::uint8_t has_requirements{}, flags{};
            std::int32_t display{};
            in_book_entry_ = true;
            omit_entry_ = false;
            if (!number(display) || !recipe_display() || !value() || !value() || !boolean(has_requirements))
                return false;
            if (has_requirements) {
                std::int32_t n{};
                if (!number(n, 81)) return false;
                for (int j = 0; j < n; ++j) if (!ingredient()) return false;
            }
            if (!byte(flags)) return false;
            in_book_entry_ = false;
            if (named) {
                // The old client already has the actual stock recipe. It
                // needs only a verified key, not our 774 display data.
                const auto& name = tables_.recipe_name(display);
                if (!name.empty()) {
                    entries.append_string(name);
                    ++accepted;
                    if (flags & 2U) {
                        highlights.append_string(name);
                        ++highlighted;
                    }
                }
            } else if (!omit_entry_) {
                entries.append(out_.data(), out_.size());
                ++accepted;
            }
            out_.clear();
        }
        std::uint8_t replace{};
        if (in_.read_u8(replace) != ok || replace > 1) return false;
        if (named) {
            if (!settings_) return false;
            named_header(replace ? 0 : 1, accepted);
        } else out_.append_varint(accepted);
        if (!entries.empty()) out_.append(entries.data(), entries.size());
        if (!named) out_.append_u8(replace);
        else if (replace) {
            out_.append_varint(highlighted);
            if (!highlights.empty()) out_.append(highlights.data(), highlights.size());
        }
        return true;
    }

    bool classic_criteria() {
        // 1.20/1.20.1 transmit a criteria map before the requirements.
        // Each value is a zero-byte placeholder. Rebuild its unique keys
        // without consuming or flattening the original AND/OR groups.
        Reader scan = in_;
        std::set<std::string> names;
        std::int32_t groups{};
        if (scan.read_varint(groups) != ok || groups < 0 || groups > 8192) return false;
        for (int i = 0; i < groups; ++i) {
            std::int32_t count{};
            if (scan.read_varint(count) != ok || count < 0 || count > 8192) return false;
            for (int j = 0; j < count; ++j) {
                std::string key;
                if (scan.read_string(key, 131068) != ok) return false;
                names.emplace(std::move(key));
                if (names.size() > 8192) return false;
            }
        }
        out_.append_varint(static_cast<std::int32_t>(names.size()));
        for (const auto& key : names) out_.append_string(key);
        return true;
    }

    bool advancements() {
        // Only display icons are ItemStacks. Preserve identifiers,
        // criteria and times, even if the client has no notification flag.
        std::uint8_t flag{};
        std::int32_t count{};
        if (!boolean(flag) || !number(count, 8192)) return false;
        for (int i = 0; i < count; ++i) {
            if (!text() || !boolean(flag) || (flag && !text()) || !boolean(flag)) return false;
            std::int64_t coordinates{};
            if (flag) {
                std::int32_t flags{};
                if (!chat_component() || !chat_component() || !stack(0, true) ||
                    !value() || in_.read_i32(flags) != ok) return false;
                out_.append_i32(flags);
                if (((flags & 1) && !text()) || in_.read_i64(coordinates) != ok) return false;
                if (!tables_.format().since_26_3()) out_.append_i64(coordinates);
            }
            if (tables_.protocol() < 764 && !classic_criteria()) return false;
            std::int32_t groups{};
            if (!number(groups, 8192)) return false;
            for (int j = 0; j < groups; ++j) {
                std::int32_t n{};
                if (!number(n, 8192)) return false;
                for (int k = 0; k < n; ++k) if (!text()) return false;
            }
            // Advancement telemetry was introduced in 1.20. The earlier
            // decoder starts the next definition immediately after groups.
            if (in_.read_u8(flag) != ok || flag > 1) return false;
            if (tables_.protocol() >= 763) out_.append_u8(flag);
            // 26.3 moved coordinates outside the optional display
            // and onto PositionedAdvancement, even for hidden recipe nodes.
            if (tables_.format().since_26_3()) out_.append_i64(coordinates);
        }
        if (tables_.protocol() < 770) {
            if (!number(count, 8192)) return false;
            for (int i = 0; i < count; ++i) if (!text()) return false;
            if (!number(count, 8192)) return false;
            for (int i = 0; i < count; ++i) {
                std::int32_t criteria{};
                if (!text() || !number(criteria, 8192)) return false;
                for (int j = 0; j < criteria; ++j)
                    if (!text() || !boolean(flag) || (flag && !bytes(8))) return false;
            }
            return in_.read_u8(flag) == ok && flag <= 1 && in_.empty();
        }
        return tail();
    }

    bool attribute_modifier(int attribute) {
        if (tables_.protocol() >= 767) return text() && bytes(9);
        // 1.20.5/6 ServerPlayer uses stable modifier UUIDs in the network
        // codec. An unknown resource key cannot be converted to a UUID.
        std::string id;
        if (in_.read_string(id, 256) != ok) return false;
        if (attribute == 10 && id == "minecraft:creative_mode_entity_range") {
            out_.append_i64(std::bit_cast<std::int64_t>(0x98491ef697b14584ULL));
            out_.append_i64(std::bit_cast<std::int64_t>(0xae8271a8cc85cf73ULL));
        } else if (attribute == 6 && id == "minecraft:creative_mode_block_range") {
            out_.append_i64(std::bit_cast<std::int64_t>(0x736565d2e1a7403dULL));
            out_.append_i64(std::bit_cast<std::int64_t>(0xa3f81aeb3e302542ULL));
        } else return false;
        std::uint8_t operation{};
        return bytes(8) && byte(operation) && operation <= 2;
    }

    bool attributes() {
        if (!tables_.format().item_components()) return nbt765::attributes(tables_, in_, out_);
        std::int32_t count{};
        if (!value() || !number(count, 1024)) return false;
        for (int i = 0; i < count; ++i) {
            std::int32_t modifiers{};
            int attribute{};
            if (!field(Registry::attribute, 0, &attribute) || !bytes(8) || !number(modifiers, 4096)) return false;
            for (int j = 0; j < modifiers; ++j) if (!attribute_modifier(attribute)) return false;
        }
        return in_.empty();
    }

    // Before 1.20.2 the dimension codec is carried by PLAY Login, not a
    // separate configuration packet. The game modes precede the level set
    // and Respawn puts the keep-data mask *before* the last death location.
    bool embedded_registry(bool respawn) {
        const bool early = tables_.format().early_1_16();
        std::int32_t n{}, dimension{}, cooldown{}, sea{}, limit{}, distance{};
        std::uint8_t mode{}, previous{}, debug{}, flat{}, death{}, keep{}, hardcore{};
        std::int64_t seed{}, death_point{};
        std::string level, death_level;
        const std::uint8_t *keys = nullptr, *options = nullptr;
        std::size_t key_bytes{}, option_bytes{}, view_bytes{};
        if (!respawn) {
            if (!bytes(4) || in_.read_u8(hardcore) != ok || hardcore > 1) return false;
            if (!early) out_.append_u8(hardcore);
            keys = in_.current();
            if (in_.read_varint(n) != ok || n <= 0 || n > 1024) return false;
            std::string name;
            for (int i = 0; i < n; ++i) if (in_.read_string(name, 32767) != ok) return false;
            options = in_.current();
            key_bytes = static_cast<std::size_t>(options - keys);
            if (in_.read_varint(limit) != ok || limit < 0 ||
                in_.read_varint(distance) != ok || distance < 0) return false;
            view_bytes = static_cast<std::size_t>(in_.current() - options);
            if (in_.read_varint(n) != ok || n < 0) return false;
            std::uint8_t a{}, b{}, limited{};
            if (in_.read_u8(a) != ok || a > 1 || in_.read_u8(b) != ok || b > 1) return false;
            option_bytes = static_cast<std::size_t>(in_.current() - options);
            if (in_.read_u8(limited) != ok || limited) return false;
        }
        constexpr std::array keys_by_id{"minecraft:overworld", "minecraft:overworld_caves",
                                        "minecraft:the_end", "minecraft:the_nether"};
        if (in_.read_varint(dimension) != ok || dimension < 0 ||
            static_cast<unsigned>(dimension) >= keys_by_id.size() || in_.read_string(level, 32767) != ok ||
            in_.read_i64(seed) != ok || in_.read_u8(mode) != ok || mode > 3 ||
            in_.read_u8(previous) != ok || (previous != 255 && previous > 3) ||
            in_.read_u8(debug) != ok || debug > 1 || in_.read_u8(flat) != ok || flat > 1 ||
            in_.read_u8(death) != ok || death > 1 ||
            (death && (in_.read_string(death_level, 32767) != ok || in_.read_i64(death_point) != ok)) ||
            in_.read_varint(cooldown) != ok || cooldown < 0 || in_.read_varint(sea) != ok ||
            in_.read_u8(keep) != ok || keep > (respawn ? 3 : 0) || !in_.empty()) return false;
        // ox and pp in 1.16/1.16.1 read an unsigned byte and map 255
        // (no previous mode) to survival. Write their canonical value.
        if (early && previous == 255) previous = 0;
        if (!respawn) {
            const auto registry = tables_.join_registry();
            if (registry.empty()) return false;
            // Until 1.16.2 hardcore is the fourth bit of the game mode.
            out_.append_u8(static_cast<std::uint8_t>(mode | (early && hardcore ? 8 : 0)));
            out_.append_u8(previous);
            out_.append(keys, key_bytes);
            out_.append(registry.data(), registry.size());
        }
        if (tables_.format().pre_1_19() && !early) {
            const auto holder = tables_.dimension_holder(dimension);
            if (holder.empty()) return false;
            out_.append(holder.data(), holder.size());
        } else out_.append_string(keys_by_id[static_cast<unsigned>(dimension)]);
        out_.append_string(level);
        out_.append_i64(seed);
        if (respawn) {
            out_.append_u8(mode);
            out_.append_u8(previous);
        } else if (early) {
            // Unsigned byte display hint only. The host still enforces its actual limit.
            out_.append_u8(static_cast<std::uint8_t>(std::min(limit, 255)));
            out_.append_varint(distance);
            out_.append(options + option_bytes - 2, 2);
        } else if (tables_.format().split_chunk_light()) {
            out_.append(options, view_bytes);  // no distinct simulation distance
            out_.append(options + option_bytes - 2, 2);
        } else out_.append(options, option_bytes);
        out_.append_u8(debug);
        out_.append_u8(flat);
        // Before 1.19.3 Respawn has a keep-attributes boolean, not the
        // attributes/entity-data bit mask. A dimension change uses mask 3.
        if (respawn) out_.append_u8(tables_.format().pre_1_19_3() ?
            static_cast<std::uint8_t>(keep & 1U) : keep);
        if (!tables_.format().pre_1_19()) out_.append_u8(death);
        if (death && !tables_.format().pre_1_19()) {
            out_.append_string(death_level);
            out_.append_i64(death_point);
        }
        if (tables_.format().portal_cooldown()) out_.append_varint(cooldown);
        omit_end_sky_ = dimension == 2;
        return true;
    }

    bool play_login(bool respawn) {
        if (!tables_.format().configuration()) return embedded_registry(respawn);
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
        std::int32_t index{};
        if (!tables_.format().known_packs()) {
            // The combined registry refers to dimension types by resource
            // key. The four holder indices are pinned by the generator.
            constexpr std::array dimensions{"minecraft:overworld", "minecraft:overworld_caves",
                                            "minecraft:the_end", "minecraft:the_nether"};
            if (in_.read_varint(index) != ok || index < 0 ||
                static_cast<unsigned>(index) >= dimensions.size()) return false;
            out_.append_string(dimensions[static_cast<unsigned>(index)]);
        } else if (!number(index, 3)) return false;
        omit_end_sky_ = tables_.protocol() < 773 && index == 2;
        if (!text() || !(keep_world_flags ? bytes(8) : in_.advance(8)) ||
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
        if (!boolean(flag) || !boolean(flag) || (flag && (!text() || !bytes(8))) || !value()) return false;
        // Sea level was added to CommonPlayerSpawnInfo in 1.21.2.
        if (tables_.format().pre_1_21_2()) {
            std::int32_t sea_level{};
            if (in_.read_varint(sea_level) != ok) return false;
        } else if (!value()) return false;
        if (!respawn && tables_.format().session_id()) out_.append_u8(0); // offline mode since 26.2
        if (!respawn && !tables_.format().known_packs())
            return in_.read_u8(flag) == ok && flag == 0 && in_.empty(); // no secure chat flag
        return bytes(1) && in_.empty();
    }

    bool legacy_player_info(bool remove) {
        // 1.19–1.19.2 uses one action for the whole list. The offline server
        // only publishes listed profiles and separate game-mode updates.
        // Never claim a profile key or a custom display name it lacks.
        std::uint8_t mask{};
        if (!remove && in_.read_u8(mask) != ok) return false;
        const int action = remove ? 4 : mask == 0x1d ? 0 : mask == 4 ? 1 : mask == 0x10 ? 2 : -1;
        if (action < 0) return false;
        out_.append_varint(action);
        std::int32_t count{}, n{};
        if (!number(count, 4096)) return false;
        for (int i = 0; i < count; ++i) {
            if (!bytes(16)) return false;
            if (remove) continue;
            if (action == 1 || action == 2) {
                if (!number(n) || (action == 1 && n > 3)) return false;
                continue;
            }
            std::uint8_t listed{};
            if (!number(n, 16) || !n || !bytes(static_cast<unsigned>(n)) ||
                !number(n, 0) || !number(n, 3) || in_.read_u8(listed) != ok || listed != 1 ||
                !number(n)) return false;
            out_.append_u8(0);
            if (!tables_.format().pre_1_19()) out_.append_u8(0); // optional chat public key
        }
        return in_.empty();
    }

    bool legacy_chat_request() {
        // Both old formats use an empty signature list and no preview.
        // Only 760 includes the previous/last-received history.
        // No signatures or acknowledgements are synthesized on this route.
        std::int32_t n{};
        std::uint8_t preview{}, received{};
        if (!number(n, 1024) || !bytes(static_cast<unsigned>(n)) || !bytes(16) ||
            !number(n, 0) || in_.read_u8(preview) != ok || preview) return false;
        if (tables_.protocol() == 760 &&
            (in_.read_varint(n) != ok || n || in_.read_u8(received) != ok || received)) return false;
        if (!in_.empty()) return false;
        out_.append_varint(0);      // offset
        for (int i = 0; i < 4; ++i) out_.append_u8(0); // bitmap and checksum
        return true;
    }

    bool player_chat_119() {
        // The very first 1.19 packet begins with a literal Component. Its
        // sender and timestamp follow the chat type, not the message text.
        std::int32_t n{}, channel{};
        std::uint8_t flag{};
        const std::uint8_t *uuid{}, *time_and_salt{};
        std::string message;
        if (in_.read_varint(n) != ok || n < 0 || in_.read_bytes(16, uuid) != ok ||
            in_.read_varint(n) != ok || n || in_.read_u8(flag) != ok || flag ||
            in_.read_string(message, 1024) != ok || in_.read_bytes(16, time_and_salt) != ok ||
            in_.read_varint(n) != ok || n) return false;
        std::string json = "{\"text\":\"";
        for (const unsigned char c : message) {
            if (c < 32) {
                json += "\\u00";
                json += "0123456789abcdef"[c >> 4];
                json += "0123456789abcdef"[c & 15];
            } else {
                if (c == '"' || c == '\\') json += '\\';
                json += static_cast<char>(c);
            }
        }
        json += "\"}";
        if (tables_.format().pre_1_19()) {
            // 1.18 has one CHAT packet. Preserve the claimed player UUID
            // separately from the displayed sender and message components.
            auto read_component = [this](std::string& text) {
                std::uint8_t type{};
                unsigned budget = 4096;
                text.clear();
                return in_.read_u8(type) == ok && json764::component(in_, text, type, 0, budget) &&
                    text.size() <= json764::max_json;
            };
            std::string sender;
            if (in_.read_u8(flag) != ok || flag > 1 || (flag && !read_component(json)) ||
                in_.read_varint(n) != ok || n || in_.read_varint(channel) != ok ||
                !read_component(sender) || in_.read_u8(flag) != ok || flag || !in_.empty()) return false;
            if (channel != 1 && channel != 2 && channel != 5) return false;
            std::string decorated = R"({"translate":")";
            decorated += channel == 1 ? "chat.type.text" : channel == 2 ? "chat.type.emote" : "chat.type.announcement";
            decorated += R"(","with":[)" + sender + "," + json + "]}";
            if (decorated.size() > json764::max_json) return false;
            out_.append_string(decorated);
            out_.append_u8(0);
            out_.append(uuid, 16);
            return true;
        }
        out_.append_string(json);
        if (!boolean(flag) || (flag && !chat_component()) || in_.read_varint(n) != ok || n ||
            in_.read_varint(channel) != ok) return false;
        // The separate incoming and outgoing whisper and team channels
        // introduced in 1.19.1 cannot be collapsed into a single 759 ID.
        if (channel != 1 && channel != 2 && channel != 5) return false;
        out_.append_varint(channel == 1 ? 0 : channel == 2 ? 6 : 3);
        out_.append(uuid, 16);
        if (!chat_component() || !boolean(flag) || (flag && !chat_component()) || !in_.empty()) return false;
        out_.append(time_and_salt, 16);
        out_.append_varint(0); // empty signature byte array
        return true;
    }

    bool legacy_player_chat() {
        std::int32_t index{}, channel{};
        std::uint8_t flag{};
        out_.append_u8(0);  // no previous signature
        if (in_.read_varint(index) != ok || index < 0 || !bytes(16) ||
            in_.read_varint(index) != ok || index || in_.read_u8(flag) != ok || flag) return false;
        out_.append_varint(0); // unsigned signature byte array
        if (!text()) return false;
        out_.append_u8(0);     // plain content, no signed preview
        if (!bytes(16) || !number(index, 0) || !boolean(flag) || (flag && !chat_component()) ||
            !number(index, 0) || in_.read_varint(channel) != ok || channel < 1 || channel > 7)
            return false;
        // Verified by stock_source_760's bootstrap-order chat_type table.
        constexpr std::array channels{0,6,2,3,1,4,5};
        out_.append_varint(channels[static_cast<unsigned>(channel - 1)]);
        return chat_component() && boolean(flag) && (!flag || chat_component()) && in_.empty();
    }

    bool classic_chat() {
        // On the offline listener the 774 chat packet has no signature or
        // history. 765 uses a direct chat type ID, not the holder's ID+1.
        std::int32_t index{}, channel{};
        std::uint8_t optional{};
        if (in_.read_varint(index) != ok || index < 0 || !bytes(16) || !number(index, 0) ||
            !boolean(optional) || optional || !text() || !bytes(16) || !number(index, 0) ||
            !boolean(optional) || (optional && !chat_component()) || !number(index, 0) ||
            in_.read_varint(channel) != ok || channel < 1 || channel > 7) return false;
        out_.append_varint(channel - 1);
        return chat_component() && boolean(optional) && (!optional || chat_component()) && in_.empty();
    }

    bool classic_effect(bool remove) {
        std::int32_t entity{}, effect{}, level{}, duration{};
        std::uint8_t flags{};
        if (in_.read_varint(entity) != ok || entity < 0 || in_.read_varint(effect) != ok || effect < 0)
            return false;
        if (!remove && (in_.read_varint(level) != ok || level < 0 || level > 255 ||
                        in_.read_varint(duration) != ok || duration < -1 ||
                        in_.read_u8(flags) != ok || (flags & 0xf0))) return false;
        if (!in_.empty()) return false;

        const int version = tables_.protocol();
        const int mapped = tables_.client(Registry::effect, effect);
        if (mapped < 0) {
            // No matching visual indicator: darkness (1.19), trial/raid
            // omens and four potion effects (1.20.5), nautilus (1.21.11).
            // Omit only these validated entity notifications, including
            // their removals. Never use a substitute effect in a stack.
            return (effect == 32 && version <= 758) ||
                   (effect >= 33 && effect <= 38 && version <= 765) ||
                   (effect == 39 && version < 774);
        }
        out_.append_varint(entity);
        const int key = mapped + (version < 764 ? 1 : 0);
        if (version <= 757) out_.append_u8(static_cast<std::uint8_t>(key));
        else out_.append_varint(key);
        if (remove) return true;

        // 1.18 capped long displays at 32,767. From 1.19.4 clients
        // understand -1 as infinite. The server always owns expiry.
        if (version <= 758 && (duration < 0 || duration > 32767)) duration = 32767;
        else if (version < 762 && duration < 0) duration = std::numeric_limits<std::int32_t>::max();
        if (version <= 765) {
            // Stock writes (amplifier & 255) into one signed byte.
            out_.append_u8(static_cast<std::uint8_t>(level));
            flags &= 7; // no blend bit
        } else out_.append_varint(level);
        out_.append_varint(duration);
        out_.append_u8(flags);
        if (version >= 759 && version <= 765) out_.append_u8(0); // no optional factor compound
        return true;
    }

    bool legacy_server_data() {
        // 1.19–1.19.3 encode both the description and the data-URL icon as
        // optional values. Later clients receive the original PNG bytes.
        out_.append_u8(1);
        std::uint8_t icon{};
        if (!chat_component() || !boolean(icon)) return false;
        if (icon) {
            constexpr char alphabet[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
            std::string encoded("data:image/png;base64,");
            std::int32_t size{};
            if (in_.read_varint(size) != ok || size <= 0 || size > 24558 ||
                in_.remaining() != static_cast<std::size_t>(size)) return false;
            const auto* raw = in_.current();
            encoded.reserve(encoded.size() + 4U * ((static_cast<unsigned>(size) + 2U) / 3U));
            for (int i = 0; i < size; i += 3) {
                const auto bits = (raw[i] << 16) | (i + 1 < size ? raw[i+1] << 8 : 0) |
                                  (i + 2 < size ? raw[i+2] : 0);
                encoded.push_back(alphabet[bits >> 18]);
                encoded.push_back(alphabet[(bits >> 12) & 63]);
                encoded.push_back(i + 1 < size ? alphabet[(bits >> 6) & 63] : '=');
                encoded.push_back(i + 2 < size ? alphabet[bits & 63] : '=');
            }
            out_.append_string(encoded);
            if (!in_.advance(static_cast<std::size_t>(size))) return false;
        }
        if (tables_.format().pre_1_19_3()) out_.append_u8(0); // previews disabled
        if (tables_.protocol() >= 760) out_.append_u8(0); // offline, no secure chat requirement
        return in_.empty();
    }

    bool legacy_damage() {
        // Entity Event carried the damage feedback through 1.19.3. The
        // earlier wire cannot identify an attacker or an impact position.
        std::int32_t entity{}, type{}, cause{}, direct{};
        std::uint8_t located{};
        if (in_.read_varint(entity) != ok || entity <= 0 ||
            in_.read_varint(type) != ok || type < 0 || type >= 50 ||
            in_.read_varint(cause) != ok || cause < 0 || in_.read_varint(direct) != ok || direct < 0 ||
            in_.read_u8(located) != ok || located > 1) return false;
        if (located) {
            for (int i = 0; i < 3; ++i) {
                std::int64_t coordinate{};
                if (in_.read_i64(coordinate) != ok || !std::isfinite(std::bit_cast<double>(coordinate))) return false;
            }
        }
        if (!in_.empty()) return false;
        out_.append_i32(entity);
        switch (type) {
        case 43: out_.append_u8(33); break;  // thorns
        case 6:  out_.append_u8(36); break;  // drown
        case 31: out_.append_u8(37); break;  // on_fire
        case 42: out_.append_u8(44); break;  // sweet_berry_bush
        case 17: out_.append_u8(57); break;  // freeze
        default: out_.append_u8(2); break;
        }
        return true;
    }

    bool legacy_hurt_animation() {
        std::int32_t entity{}, angle{};
        if (!number(entity) || !entity || in_.read_i32(angle) != ok ||
            !std::isfinite(std::bit_cast<float>(angle)) || !in_.empty()) return false;
        out_.append_u8(1);  // ClientboundAnimatePacket.HURT, no yaw field
        return true;
    }

    bool classic_time() {
        std::int64_t day{};
        std::uint8_t running{};
        if (!bytes(8) || in_.read_i64(day) != ok || day < 0 || in_.read_u8(running) != ok ||
            running > 1 || !in_.empty()) return false;
        // Older ClientboundSetTimePacket encodes frozen time by negating
        // the day count. Frozen zero has the special representation -1.
        out_.append_i64(running ? day : day ? -day : -1);
        return true;
    }

    bool classic_position() {
        std::int32_t teleport{}, flags{};
        if (in_.read_varint(teleport) != ok || teleport < 0 || !bytes(24)) return false;
        // Only a zero velocity can be carried by the old player pose.
        for (unsigned axis = 0; axis < 3; ++axis) {
            std::int64_t speed{};
            if (in_.read_i64(speed) != ok || std::bit_cast<double>(speed) != 0.0) return false;
        }
        if (!bytes(8) || in_.read_i32(flags) != ok || (flags & ~255) || !in_.empty()) return false;
        out_.append_u8(static_cast<std::uint8_t>(flags & 31));
        out_.append_varint(teleport);
        if (tables_.format().pre_1_19_4() && !tables_.format().classic_world()) out_.append_u8(0);
        return true;
    }

    bool classic_slot(bool cursor) {
        std::int32_t slot = -1;
        if (!cursor && (in_.read_varint(slot) != ok || slot < 0 || slot > 40)) return false;
        out_.append_u8(cursor ? 0xff : 0xfe);  // cursor or player inventory
        if (tables_.format().menu_state()) out_.append_varint(0);
        out_.append_u16(static_cast<std::uint16_t>(slot));
        return stack() && in_.empty();
    }

    bool classic_input() {
        std::int32_t x{}, z{};
        std::uint8_t flags{};
        if (in_.read_i32(x) != ok || in_.read_i32(z) != ok || in_.read_u8(flags) != ok ||
            flags > 3 || !in_.empty()) return false;
        const auto left = std::bit_cast<float>(x);
        const auto forward = std::bit_cast<float>(z);
        if (!std::isfinite(left) || !std::isfinite(forward) ||
            std::abs(left) > 1.0f || std::abs(forward) > 1.0f) return false;
        out_.append_u8(static_cast<std::uint8_t>((flags << 4U) |
                      (left > 0 ? 4 : left < 0 ? 8 : 0) | (forward > 0 ? 1 : forward < 0 ? 2 : 0)));
        return true;
    }

    bool classic_use_on() {
        std::int32_t hand{}, face{}, sequence{};
        std::uint8_t inside{};
        if (!number(hand, 1) || !bytes(8) || !number(face, 5) || !bytes(12) || !boolean(inside)) return false;
        out_.append_u8(0);  // worldBorderHit was added in 1.21.2
        if (tables_.format().pre_1_19()) {
            out_.append_varint(0);
            return in_.empty();
        }
        return number(sequence) && in_.empty();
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
        // 1.19.4 carries trustEdges on both bundled and standalone light.
        // No verified neighbour guarantee is present in the 774 stream.
        if (tables_.format().legacy_light_flags()) out_.append_u8(0);
        // 1.21.11 writes the BitSet as big-endian longs. 26.3+ uses
        // BitSet.toByteArray(), little-endian and trimmed at the high end.
        // Our dimensions have at most 24 sections plus two light edges.
        std::array<unsigned, 4> masks{};
        for (unsigned pos = 0; pos < masks.size(); ++pos) {
            std::int32_t words{};
            std::int64_t bits{};
            if (in_.read_varint(words) != ok || words < 0 || words > 1 ||
                (words && in_.read_i64(bits) != ok) || bits < 0 || bits >= (1LL << 26)) return false;
            const auto mask = masks[pos] = static_cast<unsigned>(bits);
            if (tables_.format().classic_world()) {
                if (mask >> 18) return false;
                out_.append_varint(omit_end_sky_ && (pos == 0 || pos == 2) ? 0 : static_cast<int>(mask));
                continue;
            }
            // data/minecraft/dimension_type/the_end.json changed from
            // has_skylight=false to true at 1.21.9. Strip only sky and
            // empty-sky on an older End wire. Validate all source masks.
            if (omit_end_sky_ && (pos == 0 || pos == 2)) {
                out_.append_varint(0);
                continue;
            }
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
            const bool omit = omit_end_sky_ && !band;
            if (in_.read_varint(count) != ok || count != std::popcount(masks[band])) return false;
            if (!tables_.format().classic_world()) out_.append_varint(omit ? 0 : count);
            for (int i = 0; i < count; ++i) {
                if (in_.read_varint(size) != ok || size != 2048) return false;
                if (omit) {
                    if (!in_.advance(2048)) return false;
                } else {
                    out_.append_varint(size);
                    if (!bytes(2048)) return false;
                }
            }
        }
        return in_.empty();
    }

    bool chunks() {
        std::int32_t count{};
        if (!tables_.append_chunk_sections(in_, out_) || !number(count, 65536)) return false;
        for (int i = 0; i < count; ++i) {
            if (!bytes(3) || !block_entity()) return false;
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
        if (tables_.format().classic_world()) return bytes(8) && in_.advance(8) && in_.empty();
        return bytes(12) && in_.advance(4) && in_.empty();
    }

    bool section_updates() {
        std::int32_t count{};
        const bool early = tables_.format().early_1_16();
        unsigned section_y{};
        if (early) {
            // Section coordinates are packed as signed X:22, Z:22, Y:20.
            // Older clients take two full chunk coordinates and absolute
            // unsigned byte heights. Never fold an out-of-range section.
            std::int64_t position{};
            if (in_.read_i64(position) != ok) return false;
            const auto bits = static_cast<std::uint64_t>(position);
            section_y = static_cast<unsigned>(bits & 0xfffffU);
            if (section_y >= 16) return false;
            const auto coord = [](std::uint64_t value) {
                return static_cast<int>((value & 0x3fffffU) ^ 0x200000U) - 0x200000;
            };
            out_.append_i32(coord(bits >> 42));
            out_.append_i32(coord(bits >> 20));
        } else {
            if (!bytes(8)) return false;
            if (tables_.format().legacy_light_flags()) out_.append_u8(0); // do not suppress edge updates
        }
        if (!number(count, 4096)) return false;
        for (int i = 0; i < count; ++i) {
            std::int64_t packed{};
            if (in_.read_varlong(packed) != ok || packed < 0 || packed >= (29671LL << 12)) return false;
            const int id = tables_.client(Registry::state, static_cast<int>(packed >> 12));
            if (id < 0) return false;
            if (early) {
                const auto local = static_cast<unsigned>(packed & 4095);
                out_.append_u16(static_cast<std::uint16_t>(((local & 0xff0U) << 4) |
                                                           (section_y << 4) | (local & 15U)));
                out_.append_varint(id);
            } else out_.append_varlong((static_cast<std::int64_t>(id) << 12) | (packed & 4095));
        }
        return in_.empty();
    }

    // This host sends the generic explosion effect, with no weighted
    // debris or implicit block edits. Never invent relative block offsets
    // from a count, or interpret another particle's arguments as a sound.
    bool explosion() {
        const int version = tables_.protocol();
        for (int i = 0; i < 3; ++i) {
            std::int64_t raw{};
            if (in_.read_i64(raw) != ok || !std::isfinite(std::bit_cast<double>(raw))) return false;
            if (tables_.format().pre_1_19_3()) {
                // The 1.19–1.19.2 packet stores its centre as three floats.
                const auto position = std::bit_cast<double>(raw);
                if (std::abs(position) > std::numeric_limits<float>::max()) return false;
                out_.append_i32(std::bit_cast<std::int32_t>(static_cast<float>(position)));
            } else out_.append_i64(raw);
        }
        std::int32_t radius{}, blocks{}, particle{}, sound{}, debris{};
        std::uint8_t push{};
        if (in_.read_i32(radius) != ok || !std::isfinite(std::bit_cast<float>(radius)) ||
            std::bit_cast<float>(radius) < 0 || in_.read_i32(blocks) != ok || blocks < 0 || blocks > 65536 ||
            in_.read_u8(push) != ok || push > 1 || (version == 778 && push)) return false;
        std::array<std::int64_t, 3> velocity{};
        if (push) {
            for (auto& raw : velocity) {
                if (in_.read_i64(raw) != ok || !std::isfinite(std::bit_cast<double>(raw))) return false;
            }
        }
        if (in_.read_varint(particle) != ok || (particle != 22 && particle != 23) ||
            in_.read_varint(sound) != ok || sound != 669 ||
            in_.read_varint(debris) != ok || debris != 0 || !in_.empty()) return false;
        if (version < 768) {
            // Through 1.21.1 the block list precedes three float impulses.
            // Actual block deltas travel separately. A 774 count gives no
            // coordinates, so retain an empty list and KEEP on this wire.
            out_.append_i32(radius);
            out_.append_varint(0);
            for (const auto raw : velocity) {
                const double impulse = std::bit_cast<double>(raw);
                if (std::abs(impulse) > std::numeric_limits<float>::max()) return false;
                out_.append_i32(std::bit_cast<std::int32_t>(static_cast<float>(impulse)));
            }
            if (version <= 764) return true;
            const int small = tables_.client(Registry::particle, 23);
            const int large = tables_.client(Registry::particle, 22);
            if (small < 0 || large < 0) return false;
            out_.append_varint(0);  // KEEP
            out_.append_varint(small);
            out_.append_varint(large);
            if (version == 765) {
                out_.append_string("minecraft:entity.generic.explode");
                out_.append_u8(0);  // direct SoundEvent without a fixed range
                return true;
            }
        } else {
            // 1.21.2–1.21.8 omit radius, block count and weighted debris.
            if (version >= 773) {
                out_.append_i32(radius);
                out_.append_i32(blocks);
            }
            if (version == 778) {
                out_.append_u8(1);  // optional explosion particle, no impulse field
            } else {
                out_.append_u8(push);
                if (push) for (const auto raw : velocity) out_.append_i64(raw);
            }
            const int effect = full_tables_ ? tables_.client(Registry::particle, particle) : particle;
            if (effect < 0) return false;
            out_.append_varint(effect);
            if (version == 778) out_.append_u8(1);  // optional sound
        }
        const int mapped = tables_.client(Registry::sound, sound - 1);
        if (mapped < 0) return false;
        out_.append_varint(mapped + 1);
        if (version >= 773) out_.append_varint(0);
        if (version == 777) out_.append_u8(1);  // playSound
        return true;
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

    bool argument_type(int parser) {
        if (tables_.format().pre_1_19()) {
            const auto argument = tables_.legacy_key(Registry::argument, parser);
            if (argument.empty()) return false;
            out_.append_string(std::string(argument));
        } else {
            const int mapped = tables_.client(Registry::argument, parser);
            if (mapped < 0) return false;
            out_.append_varint(mapped);
        }
        return true;
    }

    bool argument(bool& ask_server) {
        std::int32_t parser{};
        if (in_.read_varint(parser) != ok || parser < 0) return false;
        if (tables_.format().pre_1_19_3() && (parser == 42 || parser == 47)) {
            // 1.19.1/2 knows neither GameModeArgument nor ResourceKeyArgument.
            // Read mode as one word and advancement as a namespaced identifier.
            // Validation and completion for both remain on the server.
            if (!argument_type(parser == 42 ? 5 : 36)) return false;
            if (parser == 42) {
                out_.append_varint(0);  // SINGLE_WORD
            } else {
                std::string key;
                if (in_.read_string(key, 128) != ok || key != "minecraft:advancement") return false;
            }
            ask_server = true;
            return true;
        }
        if (parser == 5 && tables_.protocol() == 778) {
            // Brigadier's string mode is represented by separate registered
            // argument types in 26.4: word, quoted string and greedy string.
            constexpr std::array types{62, 42, 20};
            std::int32_t mode{};
            if (in_.read_varint(mode) != ok || mode < 0 || mode > 2) return false;
            out_.append_varint(types[mode]);
            return true;
        }
        if (parser == 47 && tables_.protocol() == 778) {
            // 26.4 AdvancementCommands uses ResourceArgument.resource
            // (REGISTRY_STREAM_CODEC), replacing ResourceKeyArgument.key.
            // The server-side advancement registry still asks the server
            // for suggestions. Do not guess a parser for other keys.
            const int resource = tables_.client(Registry::argument, 46);
            std::string key;
            if (resource < 0 || in_.read_string(key, 128) != ok || key != "minecraft:advancement") return false;
            out_.append_varint(resource);
            out_.append_string(key);
            return true;
        }
        if (!argument_type(parser)) return false;
        if (parser >= 1 && parser <= 4) {
            std::uint8_t flags{};
            if (!byte(flags) || (flags & ~3U)) return false;
            const unsigned width = parser == 1 || parser == 3 ? 4U : 8U;
            return (!(flags & 1U) || bytes(width)) && (!(flags & 2U) || bytes(width));
        }
        if (parser == 5) return number(parser, 2);
        if (parser == 6 || parser == 31) return bytes(1);
        if (parser == 10 && tables_.protocol() == 778) {
            // TeleportCommand uses Vec3Argument.vec3(), whose newly
            // serialized centerCorrect flag defaults to true.
            out_.append_u8(1);
            return true;
        }
        if (parser == 43) {
            // 1.19.1–1.19.3 have a singleton TimeArgument with an implicit zero
            // minimum. Reject any request that would change its bounds.
            if (tables_.format().pre_1_19_4()) {
                std::int32_t minimum{};
                return in_.read_i32(minimum) == ok && minimum == 0;
            }
            // TimeArgument's 26.4 MinMaxBounds uses a bit mask plus optional
            // signed 32-bit bounds. The 774 wire value is the minimum.
            if (tables_.protocol() == 778) out_.append_u8(1);
            return bytes(4);
        }
        if (parser >= 44 && parser <= 48) return text();
        return true;
    }

    bool commands() {
        std::int32_t count{};
        if (!number(count, 131072)) return false;
        for (int i = 0; i < count; ++i) {
            std::uint8_t flags{};
            const auto offset = out_.size();
            bool ask_server = false;
            std::int32_t children{};
            if (!byte(flags) || !number(children, count)) return false;
            for (int j = 0; j < children; ++j) if (!value()) return false;
            if ((flags & 8U) && !value()) return false;
            switch (flags & 3U) {
            case 0: break;
            case 1: if (!text()) return false; break;
            case 2: if (!text() || !argument(ask_server)) return false; break;
            default: return false;
            }
            if (flags & 16U) {
                if ((flags & 3U) != 2U) return false;
                if (tables_.protocol() == 778) {
                    // SerializableCustomSuggestion now uses a registry
                    // entry. 26.4 command_suggestion_type/ask_server is 0.
                    std::string provider;
                    if (in_.read_string(provider, 128) != ok || provider != "minecraft:ask_server")
                        return false;
                    out_.append_varint(0);
                } else if (!text()) return false;
            } else if (ask_server) {
                out_.raw()[offset] |= 16U;
                out_.append_string("minecraft:ask_server");
            }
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
    Payload(const Tables& tables, PacketView packet, WriteBuffer& output, bool to_backend,
            std::array<std::uint8_t, 8>* settings = nullptr, bool omit_end_sky = false)
        : tables_(tables), to_backend_(to_backend), modern_(tables.format().modern()),
          full_tables_(tables.format().full_tables()), in_(packet.payload, packet.length), out_(output),
          settings_(settings), omit_end_sky_(omit_end_sky) {
        out_.clear();
    }

    bool omit_end_sky() const noexcept { return omit_end_sky_; }

    bool early_recipe(int& id) {
        // 1.16/1.16.1 have a single RecipeBook packet. A settings update
        // carries four pairs of flags even though pl sends just two pairs.
        std::int32_t action{};
        if (in_.read_varint(action) != ok) return false;
        if (action == 0) {
            id = 0x2e;
            return named_action(false);
        }
        if (action != 1 || in_.remaining() != 8) return false;
        id = kInternalClassicRecipeSettings;
        std::uint8_t flag{};
        for (int i = 0; i < 8; ++i) if (!boolean(flag)) return false;
        return in_.empty();
    }

    bool classic_click(std::uint16_t& action) {
        std::int32_t mode{};
        WriteBuffer predicted;
        if (!window() || !bytes(3) || in_.read_u16(action) != ok || !number(mode, 6) ||
            !nbt765::read_item(tables_, in_, predicted, true) || !in_.empty()) return false;
        // 1.16 carries one predicted return value, not the later changed
        // slots and carried stack. Never import a prediction as inventory.
        out_.append_varint(0);
        out_.append_u8(0);
        return true;
    }

    bool menu_117(bool content, WriteBuffer& frames, std::array<int, 2>& revisions) {
        const int slot_id = tables_.client(Registry::clientbound, 0x14);
        const int content_id = tables_.client(Registry::clientbound, 0x12);
        std::int32_t id{}, state{}, count{};
        if (slot_id < 0 || content_id < 0 || !number(id, 127) ||
            in_.read_varint(state) != ok || state < 0 || state > 32767) return false;
        revisions[id != 0] = (id << 16) | state;
        if (content) {
            if (in_.read_varint(count) != ok || count < 0 || count > 4096) return false;
            out_.append_u16(static_cast<std::uint16_t>(count));
            for (int i = 0; i < count; ++i) if (!stack()) return false;
            if (out_.size() + 1 > kMaxPacketLength) return false;
            packet_append(frames, content_id, out_.raw());
            // SetContent predates the carried stack. Send its value,
            // including an empty result, on the dedicated cursor channel.
            out_.clear();
            out_.append_u8(0xff);
            out_.append_u16(0xffff);
        } else if (!bytes(2)) return false;
        if (!stack() || !in_.empty() || out_.size() + 1 > kMaxPacketLength) return false;
        packet_append(frames, slot_id, out_.raw());
        return true;
    }

    bool remove_117(WriteBuffer& frames) {
        // rs in 1.17 contains a single VarInt. 1.17.1 switched to an
        // array, including when exactly one entity is being retired.
        const int id = tables_.client(Registry::clientbound, 0x4b);
        std::int32_t count{};
        if (id < 0 || in_.read_varint(count) != ok || count < 0 || count > 65536) return false;
        for (int i = 0; i < count; ++i) {
            out_.clear();
            if (!value()) return false;
            packet_append(frames, id, out_.raw());
        }
        return in_.empty();
    }

    bool split_chunk(WriteBuffer& frames) {
        auto coords = in_;
        std::int32_t x{}, z{}, entities{};
        unsigned sections{};
        if (coords.read_i32(x) != ok || coords.read_i32(z) != ok ||
            x < -1875000 || x >= 1875000 || z < -1875000 || z >= 1875000 ||
            !tables_.append_chunk_sections(in_, out_, &sections) || !number(entities, 65536)) return false;
        for (int i = 0; i < entities; ++i) if (!chunk_entity_117(x, z, sections)) return false;
        const int light = tables_.client(Registry::clientbound, 0x2f);
        if (light < 0 || out_.size() + 1 > kMaxPacketLength) return false;
        packet_append(frames, tables_.format().chunk_packet, out_.raw());
        out_.clear();
        out_.append_varint(x);
        out_.append_varint(z);
        if (!lighting()) return false;
        packet_append(frames, light, out_.raw());
        return true;
    }

    // Old absolute teleports and 26.3+ PositionPath both require a separate
    // velocity frame. Keep it adjacent, including a zero when motion stops.
    bool split_entity_pose(bool has_flags, WriteBuffer& frames) {
        const bool path = tables_.format().since_26_3();
        const auto position_id = tables_.client(Registry::clientbound, path ? 0x23 : 0x7b);
        const auto motion_id = tables_.client(Registry::clientbound, 0x63);
        std::int32_t entity{}, flags{};
        if (position_id < 0 || motion_id < 0 || !number(entity)) return false;
        if (path) out_.append_varint(0);  // PositionPath.Type.LINEAR
        for (int i = 0; i < 3; ++i) {
            std::int64_t raw{};
            if (in_.read_i64(raw) != ok || !std::isfinite(std::bit_cast<double>(raw))) return false;
            out_.append_i64(raw);
        }
        std::array<double, 3> speed{};
        for (auto& axis : speed) {
            std::int64_t bits{};
            if (in_.read_i64(bits) != ok || !std::isfinite(axis = std::bit_cast<double>(bits))) return false;
        }
        std::int32_t yaw{};
        for (int i = 0; i < 2; ++i) {
            std::int32_t bits{};
            if (in_.read_i32(bits) != ok) return false;
            const auto angle = std::bit_cast<float>(bits);
            if (!std::isfinite(angle)) return false;
            if (path) {
                if (!i) yaw = bits;
                out_.append_i32(bits);
                continue;
            }
            const double turns = std::fmod(static_cast<double>(angle), 360.0) * (256.0 / 360.0);
            out_.append_u8(static_cast<std::uint8_t>(static_cast<int>(std::floor(turns))));
        }
        // 26.4 adds yHeadRot. The old absolute pose has no independent
        // head field. A subsequent head-rotation packet can still refine it.
        if (tables_.protocol() == 778) out_.append_i32(yaw);
        std::uint8_t ground{};
        if ((has_flags && (in_.read_i32(flags) != ok || flags)) || !boolean(ground) || !in_.empty()) return false;
        packet_append(frames, position_id, out_.raw());
        out_.clear();
        out_.append_varint(entity);
        if (path) write_lp_vec3(out_, speed[0], speed[1], speed[2]);
        else if (!fixed_velocity(speed)) return false;
        packet_append(frames, motion_id, out_.raw());
        return true;
    }

    bool chat_118(int& id) {
        std::string text;
        if (in_.read_string(text, 1024) != ok || !in_.empty() || text.empty()) return false;
        if (text[0] == '/') {
            if (text.size() == 1) return false;
            id = 0x06;  // unsigned command
            out_.append_string(text.substr(1));
            return true;
        }
        // No timestamp exists on this wire. Use receipt time, an empty
        // last-seen set and no signature for the ordinary offline backend.
        out_.append_string(text);
        out_.append_i64(std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::system_clock::now().time_since_epoch()).count());
        out_.append_i64(0);
        out_.append_u8(0);
        out_.append_varint(0);
        out_.append_i32(0);
        return true;
    }

    bool classic_use_item(float yaw, float pitch) {
        // Before 1.21 only hand and sequence are sent. Use the current,
        // server-accepted rotation, including any intervening teleport.
        std::int32_t n{};
        if (!number(n, 1) || (!tables_.format().pre_1_19() && !number(n)) || !in_.empty() ||
            !std::isfinite(yaw) || !std::isfinite(pitch)) return false;
        if (tables_.format().pre_1_19()) out_.append_varint(0);
        out_.append_i32(std::bit_cast<std::int32_t>(yaw));
        out_.append_i32(std::bit_cast<std::int32_t>(pitch));
        return true;
    }

    // The pre-1.20.2 player-specific spawn carries yaw before pitch and
    // has no velocity, head yaw or data. Only accept the backend's exact
    // stationary player template when projecting to this packet.
    bool classic_player(WriteBuffer& result) {
        std::int32_t type{}, data{};
        std::uint8_t stationary{}, pitch{}, yaw{}, head{};
        if (!value() || !bytes(16) || in_.read_varint(type) != ok || type != 155 || !bytes(24) ||
            in_.read_u8(stationary) != ok || stationary || in_.read_u8(pitch) != ok ||
            in_.read_u8(yaw) != ok || in_.read_u8(head) != ok || head != yaw ||
            in_.read_varint(data) != ok || data != 0 || !in_.empty()) return false;
        out_.append_u8(yaw);
        out_.append_u8(pitch);
        packet_append(result, tables_.format().pre_1_19() ? 0x04 :
                      tables_.format().pre_1_19_4() ? 0x02 : 0x03, out_.raw());
        return true;
    }

    bool spawn_118(WriteBuffer& frames) {
        std::int32_t entity{}, kind{}, data{};
        std::uint8_t pitch{}, yaw{}, head{};
        std::array<double, 3> velocity{};
        if (!number(entity) || !bytes(16) || in_.read_varint(kind) != ok || kind < 0) return false;
        const int mapped = tables_.client(Registry::entity, kind);
        if (mapped < 0 || mapped == 60) return false; // Paintings use their own hanging-entity packet.
        out_.append_varint(mapped);
        if (!bytes(24) || !lp_vector(velocity) || in_.read_u8(pitch) != ok || in_.read_u8(yaw) != ok ||
            in_.read_u8(head) != ok || in_.read_varint(data) != ok || !in_.empty()) return false;
        const bool living = tables_.living_spawn(mapped);
        if (living) {
            if (data != 0) return false;
            out_.append_u8(yaw);
            out_.append_u8(pitch);
            out_.append_u8(head);
        } else {
            if (kind == 51 && (data = tables_.client(Registry::state, data)) < 0) return false;
            out_.append_u8(pitch);
            out_.append_u8(yaw);
            out_.append_i32(data);
        }
        if (!fixed_velocity(velocity)) return false;
        packet_append(frames, living ? 2 : 0, out_.raw());
        return true;
    }

    bool classic_orb(bool spawn, Reader& batch, WriteBuffer& result) {
        // The regular server emits Add Entity + DATA_VALUE in one ordered
        // batch, followed by a normal velocity packet. Older clients need
        // one dedicated spawn; there is no metadata field for value updates.
        std::int32_t entity{}, value{}, serializer{};
        std::uint8_t index{}, end{};
        if (in_.read_varint(entity) != ok || entity <= 0) return false;
        if (spawn) {
            std::int32_t kind{}, data{};
            std::array<double, 3> velocity{};
            out_.append_varint(entity);
            if (!in_.advance(16) || in_.read_varint(kind) != ok || kind != 49 ||
                !bytes(24) || !lp_vector(velocity) || velocity != std::array<double, 3>{} ||
                !in_.advance(3) || in_.read_varint(data) != ok || data != 0 || !in_.empty()) return false;
            PacketView metadata;
            if (packet_next(batch, metadata) != FrameStatus::ok || metadata.id != 0x61) return false;
            in_.reset(metadata.payload, metadata.length);
            if (in_.read_varint(data) != ok || data != entity) return false;
        }
        if (in_.read_u8(index) != ok || index != 8 || in_.read_varint(serializer) != ok || serializer != 1 ||
            in_.read_varint(value) != ok || value <= 0 || in_.read_u8(end) != ok || end != 255 ||
            !in_.empty()) return false;
        if (spawn) {
            // The display count is a signed short. The server's actual
            // reward stays intact and is applied on authoritative pickup.
            out_.append_u16(static_cast<std::uint16_t>(std::min(value, 32767)));
            packet_append(result, tables_.format().pre_1_19_4() ? 0x01 : 0x02, out_.raw());
        }
        return true;
    }

    bool classic_command(int own_entity, std::uint8_t previous, int& kind) {
        std::int32_t entity{}, action{}, argument{};
        if (in_.read_varint(entity) != ok || entity < 0 || entity != own_entity ||
            in_.read_varint(action) != ok || action < 0 || action > 8 ||
            in_.read_varint(argument) != ok || argument < 0 || !in_.empty()) return false;
        if (action < 2) {
            if (argument) return false;
            // PRESS_SHIFT_KEY and RELEASE_SHIFT_KEY precede STOP_SLEEPING
            // on the older wire. 774 receives them as PlayerInput.
            kind = 0x2a;
            out_.append_u8(static_cast<std::uint8_t>(action ? previous & ~32U : previous | 32U));
            return true;
        }
        out_.append_varint(entity);
        out_.append_varint(action - 2);
        out_.append_varint(argument);
        return true;
    }

    bool rewrite(int id, bool& changed, int source = -1, int tracked = 0, int* beacon_window = nullptr) {
        changed = true;
        if (to_backend_) {
            if (tables_.format().pre_1_21_2()) {
                switch (id) {
                case 0x0d:  // Client Information, no particle setting
                    if (in_.remaining() > 95 || !tail()) return false;
                    if (tables_.format().classic_world()) out_.append_u8(0); // no text filtering setting
                    if (tables_.format().split_chunk_light()) out_.append_u8(1); // 1.17 has no listing field
                    out_.append_u8(0);
                    return true;
                case 0x12: return window() && in_.empty();
                case 0x26: return named_action(true);
                case 0x28:
                    if (!tables_.format().pre_1_19()) break;
                    {
                        std::int32_t action{};
                        if (!number(action, 6) || !bytes(9) || !in_.empty()) return false;
                        out_.append_varint(0);
                        return true;
                    }
                case 0x2a: return classic_input();
                case 0x2e: return named_action(false);
                case 0x3b:  // A 1.19.4 sign has only its front face.
                    if (tables_.protocol() >= 763) break;
                    if (!bytes(8)) return false;
                    out_.append_u8(1);
                    for (int i = 0; i < 4; ++i) if (!text()) return false;
                    return in_.empty();
                case 0x3f: return classic_use_on();
                default: break;
                }
            }
            if (modern_) {
                if (id == 0x00) return acknowledgement();
                if (id == 0x3b && tables_.format().since_26_3()) {
                    // SignTextSlot is the final VarInt in 26.3+, after a
                    // fixed-size list of four lines. 774 puts a boolean first.
                    if (!bytes(8)) return false;
                    const auto front = out_.size();
                    out_.append_u8(0);
                    for (int i = 0; i < 4; ++i) if (!text()) return false;
                    std::int32_t slot{};
                    if (in_.read_varint(slot) != ok || slot < 0 || slot > 1 || !in_.empty()) return false;
                    out_.raw()[front] = static_cast<std::uint8_t>(slot);
                    return true;
                }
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
            if (id == 0x32) return value() && in_.empty(); // invalid indices are resynced by the server
            if (id == 0x33) return beacon_wire::select(tables_, in_, out_);
            if (id == 0x37) return bytes(2) && stack(0, false, false, false, true) && in_.empty();
            if (id == 0x11) return click() && in_.empty();
            if (tables_.protocol() < 770 && (id == 0x08 || id == 0x07)) {
                if (tables_.format().pre_1_19_3()) return legacy_chat_request();
                // The old last-seen list ends with its 20-bit bitmap. The
                // offline 774 decoder also expects an optional checksum.
                if (!tail()) return false;
                out_.append_u8(0);
                return true;
            }
            changed = false;
            return id >= 0 && id <= 0x41;
        }
        std::int32_t n{};
        if (tables_.format().legacy_effect_ids() && beacon_window) {
            if (id == 0x39) {
                int menu{};
                if (!number(n, 127) || !field(Registry::menu, 0, &menu) ||
                    !chat_component() || !in_.empty()) return false;
                *beacon_window = menu == 9 ? n : 0;
                return true;
            }
            if (id == 0x30 || id == 0x50 || (id == 0x11 && !in_.empty() && *in_.current() == *beacon_window))
                *beacon_window = 0;
            if (id == 0x13 && *beacon_window && !in_.empty() && *in_.current() == *beacon_window)
                return beacon_wire::property(tables_, in_, out_);
        }
        if (tables_.format().pre_1_19() && id == kInternalBreakResult) {
            std::uint8_t accepted{};
            return bytes(8) && field(Registry::state) && number(n, 2) && boolean(accepted) && in_.empty();
        }
        if (tables_.format().pre_1_19_3()) {
            switch (id) {
            case 0x3f: return tables_.protocol() <= 759 ? player_chat_119() : legacy_player_chat();
            case 0x43: case 0x44: return legacy_player_info(id == 0x43);
            case 0x72: case 0x73: {
                // Before holders were introduced, registered sounds used
                // a zero-based ID. Custom sounds had their own packet.
                if (in_.read_varint(n) != ok || n < 1) return false;
                const int sound = tables_.client(Registry::sound, n - 1);
                if (sound < 0) return false;
                out_.append_varint(sound);
                if (tables_.format().pre_1_19()) {
                    // 1.18 has no seed field on positional or entity sounds.
                    return number(n) && (id == 0x73 ? bytes(12) : value()) &&
                           bytes(8) && in_.advance(8) && in_.empty();
                }
                return tail();
            }
            default: break;
            }
        }
        if (tables_.format().pre_1_21_2()) {
            switch (id) {
            case 0x11: return window() && in_.empty();
            case 0x13: return window() && bytes(4) && in_.empty();
            case 0x16: return classic_cooldown();
            case 0x3d: return false;  // no named ghost recipe without an unambiguous resource key
            case 0x44: return !in_.empty() &&
                !(*in_.current() & (tables_.format().json_components() ? 0xe0U : 0xc0U)) && tail();
            case 0x46: return classic_position();
            case 0x49: return named_remove();
            case 0x4a: return named_settings();
            case 0x5e: return classic_slot(true);
            case 0x67: return number(n, 8) && in_.empty();
            case 0x6a: return classic_slot(false);
            case 0x6f: return classic_time();
            case 0x83: {
                const auto catalog = tables_.recipe_catalog();
                if (catalog.empty() || in_.empty()) return false;
                out_.append(catalog.data(), catalog.size());
                return true;
            }
            default: break;
            }
        }
        if (tables_.format().json_components()) {
            std::uint8_t flag{};
            switch (id) {
            case 0x20: case 0x55: case 0x6e: case 0x70:
                return chat_component() && in_.empty();
            case 0x39: return value() && field(Registry::menu) && chat_component() && in_.empty();
            case 0x3a: // Open Sign Editor. Do not turn a back-side edit into a front-side edit.
                if (tables_.protocol() >= 763) break;
                return bytes(8) && in_.read_u8(flag) == ok && flag == 1 && in_.empty();
            case 0x40: // 1.19.4 additionally requires the last known attacker or -1.
                if (tables_.protocol() >= 763) break;
                if (!number(n) || !in_.empty()) return false;
                out_.append_i32(-1);
                return true;
            case 0x42:
                if (!value()) return false;
                if (tables_.protocol() < 763) out_.append_i32(-1);
                return chat_component() && in_.empty();
            case 0x77:
                if (!chat_component() || in_.read_u8(flag) != ok || flag > 1 || !in_.empty()) return false;
                // 759 uses a chat_type VarInt (1 system, 2 game_info).
                if (tables_.format().pre_1_19()) {
                    out_.append_u8(flag ? 2 : 1);
                    out_.append_i64(0);
                    out_.append_i64(0);
                } else if (tables_.protocol() == 759) out_.append_varint(flag ? 2 : 1);
                else out_.append_u8(flag);
                return true;
            case 0x78: return chat_component() && chat_component() && in_.empty();
            // Unknown layouts with optional components cannot be passed
            // through as network NBT to a JSON client.
            case 0x09: return classic_boss_event();
            case 0x21: case 0x31: case 0x68: case 0x6b: case 0x6c: return false;
            default: break;
            }
        }
        if (full_tables_) {
            switch (id) {
            case 0x06: return live_block_entity();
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
            case 0x3f: // Pre-1.21.5 Player Chat starts directly with the sender UUID.
                if (tables_.protocol() <= 765) return classic_chat();
                if (tables_.protocol() < 770)
                    return in_.read_varint(n) == ok && n >= 0 && in_.remaining() >= 16 && tail();
                break;
            case 0x50: return play_login(true);
            case 0x52: return section_updates();
            case 0x54:
                if (tables_.format().pre_1_19_4()) return legacy_server_data();
                if (tables_.protocol() <= 765) {
                    // Before 1.20.5 the secure-chat bit was part of Server
                    // Data. Compatibility sessions are offline loopback only.
                    std::uint8_t icon{};
                    if (!chat_component() || !boolean(icon) ||
                        (icon && (!number(n, 1048576) || !bytes(static_cast<std::size_t>(n)))) ||
                        !in_.empty()) return false;
                    out_.append_u8(0);
                    return true;
                }
                break;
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
            if (!window() || !value() || !number(n, 4096)) return false;
            for (int i = 0; i <= n; ++i) if (!stack()) return false;  // plus carried item
            return in_.empty();
        case 0x14: return window() && value() && bytes(2) && stack() && in_.empty();
        case 0x19:
            if (tables_.format().pre_1_19_4()) return legacy_damage();
            return value() && field(Registry::damage) && tail();
        case 0x29:
            if (tables_.format().pre_1_19_4()) return legacy_hurt_animation();
            changed = false;
            return true;
        case 0x24: return explosion();
        case 0x2e: return level_particles();
        case 0x32: return merchant_offers();
        case 0x3d: return value() && recipe_display() && in_.empty();
        case 0x48: return book() && in_.empty();
        case 0x4c: case 0x82:
            if (tables_.protocol() < 774) return classic_effect(id == 0x4c);
            return value() && field(Registry::effect) && tail();
        case 0x5e: return stack() && in_.empty();
        case 0x61: return metadata(tracked) && in_.empty();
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
        case 0x28: case 0x84: return false;
        default:
            // The pinned packet tables have matching IDs. All 29,671
            // state IDs and all biome and block-entity IDs are identical.
            changed = false;
            return id >= 0 && id <= 0x8a;
        }
    }
};
}  // namespace

bool Client::incoming(PacketView& packet, std::string& why, int own_entity, float yaw, float pitch,
                      bool* rejected_creative) {
    if (rejected_creative) *rejected_creative = false;
    if (classic_world() && packet.id == 0x07) {
        Reader ack(packet.payload, packet.length);
        std::uint8_t window{}, accepted{};
        std::uint16_t action{};
        if (ack.read_u8(window) != ok || ack.read_u16(action) != ok ||
            ack.read_u8(accepted) != ok || accepted != 1 || !ack.empty() ||
            rejected_754_ != ((window << 16) | action)) {
            why = "unexpected 1.16 container rejection receipt";
            return false;
        }
        rejected_754_ = -1;
        packet.id = kInternalContainerAck;
        return true;
    }
    bool changed{};
    int id = packet.id;
    if (tables_->format().fixed_velocity()) id = tables_->backend(Registry::serverbound, packet.id);
    if (tables_->format().modern()) {
        // 0x2e carried recipe-book settings until 26.3 introduced Punch.
        id = packet.id == 0x01 ? 0x19 : packet.id == 0x2e && tables_->format().since_26_3() ? 0x3c :
             tables_->backend(Registry::serverbound, packet.id);
    }
    Payload payload(*tables_, packet, incoming_, true);
    const bool legacy_click = !tables_->format().menu_state() && id == 0x11 && packet.length;
    const unsigned menu = legacy_click && packet.payload[0] != 0 ? 1U : 0U;
    int snapshot = legacy_click ? menu_117_[menu].load() : -1;
    bool valid;
    if (tables_->format().early_1_16() && packet.id == 0x1e) {
        changed = true;
        valid = payload.early_recipe(id);
    } else if (legacy_click && classic_world()) {
        std::uint16_t action{};
        changed = true;
        valid = payload.classic_click(action);
        if (valid) {
            action_754_ = (packet.payload[0] << 16) | action;
            const int last = previous_754_[menu];
            if (rejected_754_ >= 0 || ((last >> 16) == packet.payload[0] &&
                static_cast<std::uint16_t>(last + 1) != action)) snapshot = -1;
            else previous_754_[menu] = action_754_;
        }
    } else if (tables_->format().pre_1_19() && id == 0x08) {
        changed = true;
        valid = payload.chat_118(id);
    } else if (protocol() < 767 && id == 0x40) {
        changed = true;
        valid = payload.classic_use_item(yaw, pitch);
    } else if (protocol() < 771 && id == 0x29) {
        changed = true;
        valid = payload.classic_command(own_entity, input_flags_, id);
    } else {
        valid = id >= 0 && payload.rewrite(id, changed, packet.id);
    }
    if (valid && protocol() < 771 && id == 0x2a) {
        const auto* flags = changed ? incoming_.data() : packet.payload;
        valid = (changed ? incoming_.size() : packet.length) == 1 && flags && *flags <= 0x7f;
        if (valid) input_flags_ = *flags;
    }
    if (!valid) {
        if (rejected_creative) *rejected_creative = id == 0x37;
        why = "unsupported or malformed " + std::to_string(protocol()) +
              " serverbound PLAY packet " + std::to_string(packet.id);
        return false;
    }
    if (legacy_click) {
        // Do not invent a current revision for an unknown window, race,
        // or second click sent before the first authoritative response.
        // -1 cannot match a server state and forces the normal correction.
        int revision = -1;
        if (snapshot >= 0 && (snapshot >> 16) == packet.payload[0] &&
            menu_117_[menu].compare_exchange_strong(snapshot, -1)) revision = snapshot & 0x7fff;
        WriteBuffer encoded;
        encoded.append_varint(revision);
        auto& bytes = incoming_.raw();
        bytes.insert(bytes.begin() + 1, encoded.raw().begin(), encoded.raw().end());
    } else if (!tables_->format().menu_state() && id == 0x12) {
        menu_117_[1].store(-1);
        previous_754_[1] = -1;
        if (rejected_754_ >= 65536) rejected_754_ = -1;
    }
    packet.id = id;
    if (changed) {
        packet.payload = incoming_.data();
        packet.length = incoming_.size();
    }
    return true;
}

bool Client::classic_entity(const PacketView& frame, int& tracked) {
    // Called only by the ordered writer for the old entity layout. Track
    // only affected types, and retire them on id reuse, removal or respawn.
    Reader input(frame.payload, frame.length);
    std::int32_t entity{}, type{}, count{};
    switch (frame.id) {
    case 0x01:
        if (input.read_varint(entity) != ok || !input.advance(16) || input.read_varint(type) != ok) return false;
        classic_entities_.erase(entity);
        if (type == 155 && !tables_->format().configuration()) tracked = type;
        if (type == 26 || type == 39 || type == 49 || (type == 3 && protocol() <= 765) ||
            (tables_->format().pre_1_21_2() && (type == 6 || type == 123 || type == 135))) {
            if (classic_entities_.size() >= 16384) return false;
            classic_entities_.emplace(entity, type);
            if (type == 49) tracked = type;
        }
        break;
    case 0x4b:
        if (input.read_varint(count) != ok || count < 0 || count > 65536) return false;
        for (int i = 0; i < count; ++i) {
            if (input.read_varint(entity) != ok) return false;
            classic_entities_.erase(entity);
        }
        return input.empty();
    case 0x50:
        classic_entities_.clear();
        break;
    case 0x61:
        if (input.read_varint(entity) != ok) return false;
        if (auto it = classic_entities_.find(entity); it != classic_entities_.end())
            tracked = it->second;
        break;
    default: break;
    }
    return true;
}

void Client::confirm_classic_click(WriteBuffer& frames, bool committed) {
    if (!classic_world() || action_754_ < 0) return;
    WriteBuffer body;
    body.append_u8(static_cast<std::uint8_t>(action_754_ >> 16));
    body.append_u16(static_cast<std::uint16_t>(action_754_));
    body.append_u8(committed ? 1 : 0);
    packet_append(frames, kInternalContainerAck, body.raw());
    if (!committed) rejected_754_ = action_754_;
    action_754_ = -1;
}

bool Client::outgoing(const std::uint8_t*& data, std::size_t& length, std::string& why) {
    Reader input(data, length);
    bool omit_end_sky = omit_end_sky_;
    int beacon_window = legacy_beacon_window_;
    std::array<int, 2> revisions{-2, -2};
    outgoing_.clear();
    std::size_t copied = 0;
    while (!input.empty()) {
        const auto offset = input.position();
        PacketView frame;
        if (packet_next(input, frame) != FrameStatus::ok) {
            why = "invalid internal PLAY frame before protocol conversion";
            return false;
        }
        if (classic_world() && frame.id == kInternalContainerAck) {
            if (frame.length != 4 || frame.payload[0] > 127 || frame.payload[3] > 1) {
                why = "invalid internal 1.16 transaction response";
                return false;
            }
            if (offset != copied) outgoing_.append(data + copied, offset - copied);
            packet_append(outgoing_, tables_->format().early_1_16() ? 0x12 : 0x11, frame.payload, frame.length);
            copied = input.position();
            continue;
        }
        bool changed{};
        int type = frame.id;
        int tracked = 0;
        Payload payload(*tables_, frame, payload_, false, &book_settings_, omit_end_sky);
        if (tables_->format().separate_orb_spawn()) {
            if (!classic_entity(frame, tracked)) {
                why = "invalid entity lifecycle for " + std::to_string(protocol());
                return false;
            }
            if (tracked == 155) {
                if (offset != copied) outgoing_.append(data + copied, offset - copied);
                if (!payload.classic_player(outgoing_)) {
                    why = "invalid player spawn on player-specific entity wire";
                    return false;
                }
                copied = input.position();
                continue;
            }
            if (tracked == 49) {
                if (offset != copied) outgoing_.append(data + copied, offset - copied);
                if (!payload.classic_orb(frame.id == 0x01, input, outgoing_)) {
                    why = "invalid experience-orb spawn or value for " + std::to_string(protocol());
                    return false;
                }
                copied = input.position();
                continue;
            }
        }
        if (tables_->format().pre_1_19()) {
            if (!tables_->format().menu_state()) {
                if (frame.id == 0x11 || frame.id == 0x39 || frame.id == 0x50) revisions[1] = -1;
                if (frame.id == 0x12 || frame.id == 0x14 || (frame.id == 0x4b && protocol() == 755)) {
                    if (offset != copied) outgoing_.append(data + copied, offset - copied);
                    if (frame.id == 0x4b ? !payload.remove_117(outgoing_) :
                        !payload.menu_117(frame.id == 0x12, outgoing_, revisions)) {
                        why = "invalid 1.17 window or entity removal";
                        return false;
                    }
                    copied = input.position();
                    continue;
                }
            }
            if (frame.id == 0x6d && tables_->format().split_chunk_light()) {
                // No independent simulation-distance notification until 1.18.
                Reader setting(frame.payload, frame.length);
                std::int32_t radius{};
                if (setting.read_varint(radius) != ok || radius < 0 || !setting.empty()) {
                    why = "malformed simulation distance";
                    return false;
                }
                if (offset != copied) outgoing_.append(data + copied, offset - copied);
                copied = input.position();
                continue;
            }
            if (frame.id == 0x2c && tables_->format().split_chunk_light()) {
                if (offset != copied) outgoing_.append(data + copied, offset - copied);
                if (!payload.split_chunk(outgoing_)) {
                    why = "invalid or unrepresentable 1.17 chunk, block entity or light";
                    return false;
                }
                copied = input.position();
                continue;
            }
            if (frame.id == 1) {
                if (offset != copied) outgoing_.append(data + copied, offset - copied);
                if (!payload.spawn_118(outgoing_)) {
                    why = "unrepresentable 1.18 entity spawn";
                    return false;
                }
                copied = input.position();
                continue;
            }
            if (frame.id == 0x04 || frame.id == 0x54) {
                // No block prediction sequence or server data packet existed.
                // A break has a separate, authoritative result on this wire.
                Reader check(frame.payload, frame.length);
                std::int32_t sequence{};
                if (frame.id == 0x04 ? check.read_varint(sequence) != ok || sequence < 0 || !check.empty()
                                     : !payload.rewrite(frame.id, changed, -1, tracked)) {
                    why = "malformed prediction or server data on 1.18";
                    return false;
                }
                if (offset != copied) outgoing_.append(data + copied, offset - copied);
                copied = input.position();
                continue;
            }
        }
        if (tables_->format().pre_1_19_4()) {
            if (tables_->format().pre_1_19_3() && frame.id == 0x43) type = 0x44;
            if (frame.id == 0x19) type = 0x22;  // Entity Event
            if (frame.id == 0x29) type = 0x02;  // Animate
            if (frame.id == 0) {
                // Bundles did not exist. Translate the enclosed frames in order.
                if (frame.length) {
                    why = "invalid bundle delimiter";
                    return false;
                }
                if (offset != copied) outgoing_.append(data + copied, offset - copied);
                copied = input.position();
                continue;
            }
        }
        if (!tables_->format().configuration() && (frame.id == 0x0b || frame.id == 0x0c)) {
            // There is no chunk batch envelope or acknowledgement on this
            // wire. The actual chunk frames still pass through the mapper.
            Reader envelope(frame.payload, frame.length);
            std::int32_t count{};
            if ((frame.id == 0x0b && (envelope.read_varint(count) != ok || count < 0)) || !envelope.empty()) {
                why = "invalid chunk batch envelope";
                return false;
            }
            if (offset != copied) outgoing_.append(data + copied, offset - copied);
            copied = input.position();
            continue;
        }
        if ((tables_->format().pre_1_21_2() && (frame.id == 0x23 || frame.id == 0x7b)) ||
            (tables_->format().since_26_3() && frame.id == 0x23)) {
            if (offset != copied) outgoing_.append(data + copied, offset - copied);
            if (!payload.split_entity_pose(frame.id == 0x7b, outgoing_)) {
                why = "invalid or relative entity synchronization for " + std::to_string(protocol());
                return false;
            }
            copied = input.position();
            continue;
        }
        if (tables_->format().pre_1_21_2()) {
            if (frame.id == 0x5e || frame.id == 0x6a) type = 0x14;
            if (frame.id == 0x49 || frame.id == 0x4a) type = 0x48;
        }
        const auto group = classic_world() ? group754(type, tables_->format().early_1_16()) : Group754{};
        const int id = group.id >= 0 ? group.id :
                       tables_->format().pre_1_19() && (type == 0x3f || type == 0x77) ? (classic_world() ? 0x0e : 0x0f) :
                       tables_->format().pre_1_19() && type == kInternalBreakResult ? (classic_world() ? 0x07 : 0x08) :
                       tables_->format().full_tables() ? tables_->client(Registry::clientbound, type) : type;
        if (tables_->format().json_components()) {
            // A thrown pearl was silent on arrival in 1.20.2. Only the
            // 1.20.3+ positional player teleport sound at unit volume and
            // pitch has no 764 counterpart. Keep the teleport and damage;
            // an unknown holder or malformed payload still fails below.
            if (frame.id == 0x73 && frame.length == 31) {
                Reader sound(frame.payload, frame.length);
                std::int32_t event{}, category{}, volume{}, pitch{};
                constexpr auto one = std::bit_cast<std::int32_t>(1.f);
                if (sound.read_varint(event) == ok && event == 1261 + 1 &&
                    sound.read_varint(category) == ok && category == 7 && sound.advance(12) &&
                    sound.read_i32(volume) == ok && volume == one &&
                    sound.read_i32(pitch) == ok && pitch == one && sound.remaining() == 8) {
                    if (offset != copied) outgoing_.append(data + copied, offset - copied);
                    copied = input.position();
                    continue;
                }
            }
            // 1.20.2 has no ticking-state or ticking-step packet. Its
            // built-in simulation matches only the normal 20 Hz defaults.
            // It also starts receiving chunks without Game Event 13.
            constexpr std::uint8_t normal[] = {0x41, 0xa0, 0, 0, 0};
            constexpr std::uint8_t start[] = {13, 0, 0, 0, 0};
            const bool waiting = frame.id == 0x26 && frame.length == sizeof(start) &&
                                 std::equal(start, start + sizeof(start), frame.payload);
            if (frame.id == 0x26 && !waiting && (frame.length != 5 || frame.payload[0] > 12)) {
                why = "unsupported game event on protocol " + std::to_string(protocol());
                return false;
            }
            if (waiting || frame.id == 0x7d || frame.id == 0x7e) {
                if (!waiting && !(frame.id == 0x7d ?
                    frame.length == sizeof(normal) && std::equal(normal, normal + sizeof(normal), frame.payload) :
                    frame.length == 1 && frame.payload[0] == 0)) {
                    why = "non-default tick state cannot be represented on protocol " + std::to_string(protocol());
                    return false;
                }
                if (offset != copied) outgoing_.append(data + copied, offset - copied);
                copied = input.position();
                continue;
            }
        }
        if (id < 0 || !payload.rewrite(frame.id, changed, -1, tracked, &beacon_window) ||
            (changed && payload_.size() + varint_size(id) > kMaxPacketLength)) {
            why = "unsupported 774 clientbound PLAY packet or value for " + std::to_string(protocol()) +
                  ": " + std::to_string(frame.id);
            return false;
        }
        if (group.id >= 0) {
            if (type == 0x0e) {
                if (frame.length != 1 || frame.payload[0] > 1) {
                    why = "invalid 1.16 title reset flag";
                    return false;
                }
                payload_.append_varint(group.action + frame.payload[0]);
            } else {
                if (!changed && frame.length) payload_.append(frame.payload, frame.length);
                if (payload_.size() + 2 > kMaxPacketLength) {
                    why = "oversized 1.16 grouped packet";
                    return false;
                }
                payload_.raw().insert(payload_.raw().begin(), group.action);
            }
            changed = true;
        }
        omit_end_sky = payload.omit_end_sky();
        if (changed && payload_.empty() &&
            ((frame.id == 0x16 && tables_->format().pre_1_21_2()) ||
             ((frame.id == 0x4c || frame.id == 0x82) && protocol() < 774))) {
            if (offset != copied) outgoing_.append(data + copied, offset - copied);
            copied = input.position();
            continue;
        }
        if (!changed && frame.id == id) continue;
        if (offset != copied) outgoing_.append(data + copied, offset - copied);
        if (changed) packet_append(outgoing_, id, payload_.raw());
        else packet_append(outgoing_, id, frame.payload, frame.length);
        if (tables_->format().pre_1_19_4() && frame.id == 0x19 && !input.empty()) {
            // The survival path also appends a generic hurt status in
            // the same batch. DamageEvent has already become that status
            // (or its more specific version) for the 1.19.3 client.
            Reader next = input;
            PacketView status;
            if (packet_next(next, status) == FrameStatus::ok &&
                status.id == 0x22 && status.length == 5 && status.payload[4] == 2 &&
                payload_.size() == 5 && std::equal(status.payload, status.payload + 4, payload_.data())) {
                input = next;
            }
        }
        if (frame.id == 0x30) tables_->append_join_features(outgoing_);
        copied = input.position();
    }
    if (copied) {
        if (copied != length) outgoing_.append(data + copied, length - copied);
        data = outgoing_.data();
        length = outgoing_.size();
    }
    omit_end_sky_ = omit_end_sky;
    legacy_beacon_window_ = beacon_window;
    if (!tables_->format().menu_state()) {
        for (unsigned i = 0; i < revisions.size(); ++i)
            if (revisions[i] != -2) menu_117_[i].store(revisions[i]);
    }
    return true;
}

}  // namespace mc::net::protocol_compat
