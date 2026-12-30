#include "protocol773.h"

#include <array>
#include <bitset>
#include <limits>

namespace mc::net::protocol773 {
namespace {
constexpr auto ok = CodecError::none;

// Reads one bounded PLAY payload and replaces registry references only.
// The original backend packet and cached world data remain immutable.
class Payload {
    const Tables& tables_;
    bool to_backend_;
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

    bool stack(unsigned depth = 0) {
        std::int32_t count{}, added{}, removed{};
        if (depth > 8 || !number(count, 127)) return false;
        if (!count) return true;
        int id{};
        if (!field(Registry::item, 0, &id) || !id || !number(added, 104) || !number(removed, 104 - added))
            return false;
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
            case 1: case 12: case 14: case 15: case 19: case 20:
                if (!value()) return false;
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
            // Astrium's current stonecutter encoding: one direct ingredient
            // and an ITEM_STACK slot display. No recipe ID renumbering.
            std::int32_t type{};
            if (!number(type) || type != 2 || !field(Registry::item) ||
                !number(type) || type != 3 || !stack()) return false;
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
        if (depth > 12 || !number(n, 7)) return false;
        switch (n) {
        case 0: case 1: return true;  // empty, any fuel
        case 2: return field(Registry::item);
        case 3: return stack();
        case 4: return text();  // tag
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
            if (flag) {
                std::int32_t flags{};
                if (!nbt() || !nbt() || !stack() || !value() || in_.read_i32(flags) != ok) return false;
                out_.append_i32(flags);
                if (((flags & 1) && !text()) || !bytes(8)) return false;
            }
            std::int32_t groups{};
            if (!number(groups, 8192)) return false;
            for (int j = 0; j < groups; ++j) {
                std::int32_t n{};
                if (!number(n, 8192)) return false;
                for (int k = 0; k < n; ++k) if (!text()) return false;
            }
            if (!boolean(flag)) return false;
        }
        return tail();
    }

    bool stats() {
        std::int32_t total{};
        if (!number(total, 65536)) return false;
        for (int i = 0; i < total; ++i) {
            std::int32_t type{};
            if (!number(type, 8)) return false;
            if (type == 0) {
                if (!value()) return false;
            } else if (!field(type <= 5 ? Registry::item : type <= 7 ? Registry::entity : Registry::stat)) {
                return false;
            }
            if (!value()) return false;
        }
        return true;
    }

public:
    Payload(const Tables& tables, PacketView packet, WriteBuffer& output, bool to_backend)
        : tables_(tables), to_backend_(to_backend), in_(packet.payload, packet.length), out_(output) {
        out_.clear();
    }

    bool rewrite(int id, bool& changed) {
        changed = true;
        if (to_backend_) {
            if (id == 0x37) return bytes(2) && stack() && in_.empty();
            if (id == 0x11) return click() && in_.empty();
            changed = false;
            return id >= 0 && id <= 0x41;
        }
        std::int32_t n{};
        switch (id) {
        case 0x01: return value() && bytes(16) && field(Registry::entity) && tail();
        case 0x03: return stats() && in_.empty();
        case 0x12:  // Set Content
            if (!value() || !value() || !number(n, 4096)) return false;
            for (int i = 0; i <= n; ++i) if (!stack()) return false;  // plus carried item
            return in_.empty();
        case 0x14: return value() && value() && bytes(2) && stack() && in_.empty();
        case 0x19: return value() && field(Registry::damage) && tail();
        case 0x2e:  // LevelParticles: only the ITEM options carry a changed numeric ID
            if (!bytes(46) || !number(n, 114)) return false;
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
    if (!Payload(*tables_, packet, incoming_, true).rewrite(packet.id, changed)) {
        why = "unsupported or malformed 773 serverbound PLAY packet " + std::to_string(packet.id);
        return false;
    }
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
            why = "invalid internal PLAY frame before 773 conversion";
            return false;
        }
        bool changed{};
        if (!Payload(*tables_, frame, payload_, false).rewrite(frame.id, changed)) {
            why = "unsupported 774 clientbound PLAY packet or value for 773: " + std::to_string(frame.id);
            return false;
        }
        if (!changed) continue;
        if (offset != copied) outgoing_.append(data + copied, offset - copied);
        packet_append(outgoing_, frame.id, payload_.raw());
        copied = input.position();
    }
    if (copied) {
        if (copied != length) outgoing_.append(data + copied, length - copied);
        data = outgoing_.data();
        length = outgoing_.size();
    }
    return true;
}

}  // namespace mc::net::protocol773
