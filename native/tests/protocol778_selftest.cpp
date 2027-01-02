// Pass the pinned directory produced by generate_native778.py.
// --end <table-parent> checks every direct adapter's End effects.
// Optional: the complete 774 recipe-book payload and a new output file
// for the separate 26.4 stock codec check.
#include "protocol_compat.h"

#include <algorithm>
#include <array>
#include <bit>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <iterator>
#include <stdexcept>
#include <vector>

namespace {
using namespace mc::net;
using namespace mc::net::protocol_compat;
using Bytes = std::vector<std::uint8_t>;

void require(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}

Bytes fields(std::initializer_list<int> values) {
    WriteBuffer data;
    for (int n : values) data.append_varint(n);
    return data.raw();
}

Bytes join(Bytes a, const Bytes& b) {
    a.insert(a.end(), b.begin(), b.end());
    return a;
}

Bytes convert(Client& client, int source, const Bytes& input, int target) {
    WriteBuffer batch;
    packet_append(batch, source, input);
    auto size = batch.size();
    const auto* data = batch.data();
    std::string why;
    const auto copy = batch.raw();
    const bool pass = client.outgoing(data, size, why);
    require(copy == batch.raw(), "changed source batch");
    if (target < 0) {
        require(!pass && !why.empty() && data == batch.data() && size == batch.size(), "published invalid batch");
        return {};
    }
    if (!pass) throw std::runtime_error(why);
    Reader reader(data, size);
    PacketView view;
    require(packet_next(reader, view) == FrameStatus::ok && view.id == target && reader.empty(), "wrong frame");
    return Bytes(view.payload, view.payload + view.length);
}

void inbound(Client& client, int source, const Bytes& input, int target, const Bytes& expected = {},
             int entity = -1) {
    std::string error;
    for (std::size_t length = 0; length <= input.size(); ++length) {
        PacketView packet{source, input.data(), length};
        const bool passed = client.incoming(packet, error, entity);
        if (target < 0 || length < input.size()) {
            require(!passed && !error.empty() && packet.id == source && packet.payload == input.data() &&
                    packet.length == length, "invalid incoming frame changed identity or was accepted");
            continue;
        }
        require(passed && packet.id == target && packet.length == expected.size() &&
                Bytes(packet.payload, packet.payload + packet.length) == expected, "wrong incoming PLAY translation");
    }
}

Bytes decode_hex(std::string_view text) {
    const auto digit = [](char c) {
        if ('0' <= c && c <= '9') return c - '0';
        if ('a' <= c && c <= 'f') return c - 'a' + 10;
        throw std::runtime_error("invalid fixture nibble");
    };
    require(!(text.size() & 1), "odd fixture length");
    Bytes result;
    for (std::size_t i = 0; i < text.size(); i += 2)
        result.push_back(static_cast<std::uint8_t>(16 * digit(text[i]) + digit(text[i + 1])));
    return result;
}

Bytes entity_spawn(int entity, int kind) {
    WriteBuffer spawn;
    spawn.append_varint(entity);
    spawn.raw().insert(spawn.raw().end(), 16, 2);
    spawn.append_varint(kind);
    spawn.raw().insert(spawn.raw().end(), 29, 0);  // xyz, zero velocity, pitch/yaw/head, data
    return spawn.raw();
}

void check_path_batch(Client& client, const Tables& tables) {
    // One tagged PositionPath, one independently encoded LpVec3, and an
    // untouched following packet. Velocity zero still clears prior motion.
    const auto path = tables.client(Registry::clientbound, 0x23);
    const auto velocity = tables.client(Registry::clientbound, 0x63);
    for (bool moving : {false, true}) {
        WriteBuffer pose, batch;
        pose.append_varint(135);
        for (double value : {1., -2., 3.}) pose.append_i64(std::bit_cast<std::int64_t>(value));
        for (double value : {1., 0., -1.})
            pose.append_i64(std::bit_cast<std::int64_t>(moving ? value : 0.));
        pose.append_i32(std::bit_cast<std::int32_t>(90.f));
        pose.append_i32(std::bit_cast<std::int32_t>(-45.f));
        pose.append_u8(1);
        packet_append(batch, 0x23, pose.raw());
        packet_append(batch, 0x08, Bytes(9, 0));
        const auto original = batch.raw();
        auto size = batch.size();
        const auto* bytes = batch.data();
        std::string why;
        require(client.outgoing(bytes, size, why) && original == batch.raw(), "absolute position path");
        Reader frames(bytes, size);
        PacketView view;
        auto expected = decode_hex("8701003ff0000000000000c000000000000000400800000000000042b40000c2340000");
        if (tables.protocol() == 778) expected.insert(expected.end(), {0x42, 0xb4, 0, 0});
        expected.push_back(1);
        require(packet_next(frames, view) == FrameStatus::ok && view.id == path &&
                Bytes(view.payload, view.payload + view.length) == expected, "linear or head rotation");
        const auto motion = moving ? decode_hex("8701f1ff0000ffff") : decode_hex("870100");
        require(packet_next(frames, view) == FrameStatus::ok && view.id == velocity &&
                Bytes(view.payload, view.payload + view.length) == motion, "misordered or wrong motion");
        require(packet_next(frames, view) == FrameStatus::ok && frames.empty() &&
                view.id == tables.client(Registry::clientbound, 0x08), "lost packet after motion");
        pose.raw().back() = 2;
        convert(client, 0x23, pose.raw(), -1);
        pose.raw().back() = 0;
        pose.raw()[2] = 0x7f;
        pose.raw()[3] = 0xf0;
        convert(client, 0x23, pose.raw(), -1);
    }
}

// The pre-1.20 single-sided tag, JSON component lists and plain text lists
// must all preserve Java's surrogate pair representation in StringTag.
void check_sign(Client& client, int p, int packet, int block_entity) {
    const auto sign = [](int protocol, int entity, bool edit_front, std::string_view text) {
        WriteBuffer b;
        b.append_i64(0x04030201);
        b.append_varint(entity);
        b.append_u8(10);
        if (protocol < 764) b.append_u16(0);
        const auto string = [&](std::string_view s) {
            b.append_u16(static_cast<std::uint16_t>(s.size()));
            b.append(s.data(), s.size());
        };
        const auto tag = [&](std::uint8_t type, std::string_view key) { b.append_u8(type); string(key); };
        for (const bool front : {true, false}) {
            if (protocol >= 763) {
                tag(10, front ? "front_text" : "back_text");
                tag(1, "has_glowing_text"); b.append_u8(0);
                tag(8, "color"); string("black");
                tag(9, "messages"); b.append_u8(8); b.append_i32(4);
            }
            for (int line = 0; line < 4; ++line) {
                if (protocol < 763) tag(8, "Text" + std::to_string(line + 1));
                const std::string value = front == edit_front && line == 2 ? std::string(text) : "";
                if (protocol < 765) string("{\"text\":\"" + value + "\"}");
                else if (protocol < 770) string("\"" + value + "\"");
                else string(value);
            }
            if (protocol < 763) {
                tag(8, "Color"); string("black");
                tag(1, "GlowingText"); b.append_u8(0);
                break;
            }
            b.append_u8(0);
            if (front) { tag(1, "is_waxed"); b.append_u8(0); }
        }
        b.append_u8(0);
        return b.raw();
    };
    const std::string source = "中文\xed\xa0\xbc\xed\xbc\x8d\xc0\x80\"\\";
    const std::string escaped = "中文\xed\xa0\xbc\xed\xbc\x8d\\u0000\\\"\\\\";
    for (const bool front : {true, false}) {
        const auto input = sign(774, 7, front, source);
        const auto expected = sign(p, block_entity, front, p < 770 ? escaped : source);
        require(convert(client, 0x06, input, packet) == expected, "wrong sign text encoding");
    }
    if (p < 770) {
        for (const auto* bad : {"\xed\xa0\xbc", "\xed\xbc\x8d", "\xc1\x80", "\xf0\x9f\x8c\x8d",
                                "\xed\xa0\xbc" "x", "\xe2\x82"}) {
            convert(client, 0x06, sign(774, 7, true, bad), -1);
        }
        convert(client, 0x06, sign(774, 7, true, std::string_view("A\0B", 3)), -1);
        auto corrupt = sign(774, 7, true, "x");
        corrupt.pop_back();
        convert(client, 0x06, corrupt, -1);
        corrupt.push_back(0);
        corrupt[13] = 'x';
        convert(client, 0x06, corrupt, -1);
    }
}

void check_end_light(Client& client, int p, int update, int respawn) {
    auto lighting = [](int protocol, bool end) {
        const bool hide = end && protocol < 773;
        WriteBuffer data;
        data.append_varint(1); data.append_varint(2);
        if (protocol < 763) data.append_u8(0);
        for (int mask : {1,2,4,8}) {
            if (hide && (mask == 1 || mask == 4)) {
                data.append_varint(0);
            } else {
                data.append_varint(1);
                if (protocol >= 777) data.append_u8(static_cast<std::uint8_t>(mask));
                else data.append_i64(mask);
            }
        }
        for (int band : {0,1}) {
            if (hide && !band) {
                data.append_varint(0);
            } else {
                data.append_varint(1); data.append_varint(2048);
                data.raw().insert(data.raw().end(), 2048, static_cast<std::uint8_t>(band ? 3 : 7));
            }
        }
        return Bytes(data.raw());
    };
    auto dimension = [](bool end) {
        WriteBuffer data;
        data.append_varint(end ? 2 : 0);
        data.append_string(end ? "minecraft:the_end" : "minecraft:overworld");
        data.append_i64(0);
        data.raw().insert(data.raw().end(), {0,255,0,0,0,0,63,3});
        return Bytes(data.raw());
    };
    const auto source = lighting(774, true);
    for (const bool end : {true,false,true,false}) {
        const auto transfer = convert(client, 0x50, dimension(end), respawn);
        if (p < 764) {
            const std::size_t tail = p <= 758 ? 1U : p < 763 ? 2U : 3U;
            require(transfer.size() > tail && transfer[transfer.size() - tail] == (p <= 760 ? 1 : 3),
                    "Respawn attribute flag or keep mask");
        }
        require(convert(client, 0x2f, source, update) == lighting(p, end),
                "dimension-dependent sky mask or block light changed");
        if (p >= 773 || !end) continue;
        auto truncated = source;
        truncated.resize(1000);
        convert(client, 0x2f, truncated, -1);
        auto invalid = dimension(false);
        invalid.pop_back();
        convert(client, 0x50, invalid, -1);
        require(convert(client, 0x2f, source, update) == lighting(p, true),
                "rejected respawn changed current dimension");
    }
}

void check_bobber(Client& client, const Tables& tables, int spawn_packet, int metadata_packet) {
    // From each pinned release's minecraft:entity_type registry. The
    // owner's runtime ID and the hooked entity's ID are not registry keys.
    constexpr int wire_types[] = {
        112, 112, 112, 112, 117, 117, 118, 123, 123, 123, 125, 129, 129, 149,
        148, 149, 150, 150, 152, 156, 156, 157, 160, 162,
    };
    const int protocol = tables.protocol();
    require(protocol >= 755 && protocol <= 778, "missing fishing bobber profile");
    const int type = wire_types[protocol - 755];
    require(tables.client(Registry::entity, 156) == type && tables.backend(Registry::entity, type) == 156,
            "fishing bobber entity map");
    auto spawn = [](int kind, int profile) {
        WriteBuffer frame;
        frame.append_varint(65);
        frame.raw().insert(frame.raw().end(), 16, 2);
        frame.append_varint(kind);
        frame.raw().insert(frame.raw().end(), 24, 0);
        if (profile >= 773) frame.append_u8(0); // LP zero
        frame.append_u8(4);
        frame.append_u8(7);
        if (profile <= 758) frame.append_i32(243); // owner
        else {
            frame.append_u8(10);
            frame.append_varint(243);
        }
        if (profile < 773) frame.raw().insert(frame.raw().end(), 6, 0);
        return frame.raw();
    };
    require(convert(client, 1, spawn(156, 774), spawn_packet) == spawn(type, protocol),
            "fishing bobber owner, orientation or velocity");
    for (const auto& state : {Bytes{65, 8, 1, 0, 9, 8, 0, 255},
                              Bytes{65, 8, 1, 0xf4, 1, 9, 8, 1, 255}}) {
        auto expected = state;
        if (protocol <= 760) expected[expected.size() - 3] = 7;
        require(convert(client, 0x61, state, metadata_packet) == expected,
                "fishing bobber hooked entity or bite flag");
    }
}

void check_effects(Client& client, int p, int update, int remove, int block) {
    const auto translated = [&](int effect) { return fields({513, effect + (p < 764 ? 1 : 0)}); };
    for (const int level : {0, 127, 128, 255}) {
        for (const int duration : {-1, 0, 32767, 32768}) {
            const int ticks = p <= 758 && (duration < 0 || duration > 32767) ? 32767 :
                              p < 762 && duration < 0 ? 2147483647 : duration;
            Bytes expected = translated(15);
            expected = join(expected, p <= 765 ? Bytes{static_cast<std::uint8_t>(level)} : fields({level}));
            expected = join(expected, fields({ticks, p <= 765 ? 7 : 15}));
            if (p >= 759 && p <= 765) expected.push_back(0);
            require(convert(client, 0x82, fields({513, 15, level, duration, 15}), update) == expected,
                    "effect duration or amplifier changed");
        }
    }
    for (int effect = 32; effect <= 39; ++effect) {
        const int first = effect == 32 ? 759 : effect == 39 ? 774 : 766;
        const auto give = fields({513, effect, 2, 300, 14});
        const auto clear = fields({513, effect});
        convert(client, 0x82, fields({513, effect, 1, 300}), -1);
        convert(client, 0x82, join(give, {0}), -1);
        convert(client, 0x4c, join(clear, {0}), -1);
        if (p >= first) {
            auto expected = join(translated(effect), fields({2, 300, p <= 765 ? 6 : 14}));
            if (p <= 765) expected.push_back(0);
            require(convert(client, 0x82, give, update) == expected &&
                    convert(client, 0x4c, clear, remove) == translated(effect), "wrong effect indicator");
            continue;
        }
        // A missing icon may be omitted, but never the rest of the batch
        // or an actual inventory stack containing the same unknown effect.
        std::string error;
        for (const bool adjacent : {false, true}) {
            WriteBuffer mixed, expected;
            if (adjacent) {
                packet_append(mixed, 8, Bytes(9, 0));
                packet_append(expected, block, Bytes(9, 0));
            }
            packet_append(mixed, 0x82, give);
            packet_append(mixed, 0x4c, clear);
            if (adjacent) {
                packet_append(mixed, 8, Bytes(9, 1));
                packet_append(expected, block, Bytes(9, 1));
            }
            const auto* data = mixed.data();
            auto size = mixed.size();
            require(client.outgoing(data, size, error) && size == expected.size() &&
                    std::equal(expected.raw().begin(), expected.raw().end(), data), "effect omission lost a neighbor");
        }
        convert(client, 0x5e, fields({1, 1340, 1, 0, 51, 1, effect, 140}), -1);
    }
    for (const int level : {-1, 256}) convert(client, 0x82, fields({513, 15, level, 50, 6}), -1);
    convert(client, 0x82, fields({513, 15, 1, -2, 6}), -1);
    convert(client, 0x82, fields({513, 15, 1, 50, 16}), -1);
    convert(client, 0x82, fields({513, 40, 1, 50, 6}), -1);
    convert(client, 0x4c, fields({513, 40}), -1);
}

void check_villager(Client& client, int protocol, int metadata);

// Independent producer for one-component SET_CREATIVE_MODE_SLOT fixtures.
// 1.21.5+ puts a VarInt length before that top-level component value.
Bytes creative_frame(int protocol, const Bytes& stack) {
    if (protocol < 770) return join({0,36}, stack);
    Reader in(stack.data(), stack.size());
    std::int32_t n{};
    for (int i = 0; i < 5; ++i) {
        require(in.read_varint(n) == CodecError::none, "truncated test stack");
        if (i == 2) require(n == 1, "single creative component expected");
        if (i == 3) require(!n, "unexpected test removals");
    }
    Bytes packet{0,36};
    packet.insert(packet.end(), stack.data(), stack.data() + in.position());
    packet = join(packet, fields({static_cast<int>(in.remaining())}));
    packet.insert(packet.end(), in.current(), stack.data() + stack.size());
    return packet;
}

void check_shulker(const std::shared_ptr<const Tables>& tables) {
    Client output(tables);
    const int p = tables->protocol();
    const auto packet = [&](Registry direction, int id) { return p == 773 ? id : tables->client(direction, id); };
    const int set = packet(Registry::clientbound, 0x14);
    const int creative = packet(Registry::serverbound, 0x37);
    const int click = packet(Registry::serverbound, 0x11);
    const Bytes header{5, 8, 0, 2};
    const auto wire_header = p < 756 ? Bytes{5,0,2} : header;
    const auto make_packet = [&](const Bytes& stack) {
        auto encoded = convert(output, 0x14, join(header, stack), set);
        require(encoded.size() > wire_header.size() &&
                std::equal(wire_header.begin(), wire_header.end(), encoded.begin()), "wrong box SetSlot header");
        return Bytes(encoded.begin() + static_cast<std::ptrdiff_t>(wire_header.size()), encoded.end());
    };
    // A sparse red box with ordinary stacks at both boundaries, enchanted
    // equipment, a stored enchantment, splash healing and a loaded crossbow.
    const auto prefix = fields({1,596,1,0,73});
    auto stack = join(prefix, fields({27, 3,898,0,0, 0, 1,936,2,0,3,17,13,1,33,2,
        1,1244,1,0,41,1,23,1, 1,1291,1,0,49,1,24,0,0,0,
        1,1339,1,0,47,1,1,895,0,0}));
    stack.insert(stack.end(), 20, 0);
    stack = join(stack, fields({1,1,0,0}));
    const auto wire = make_packet(stack);
    for (std::size_t i = 0; i < stack.size(); ++i)
        convert(output, 0x14, join(header, Bytes(stack.begin(), stack.begin() + static_cast<std::ptrdiff_t>(i))), -1);
    const auto reject_stack = [&](const Bytes& invalid) { convert(output, 0x14, join(header, invalid), -1); };
    // The lock name includes a double quote, a backslash, a tab, NUL,
    // an ideograph and a surrogate pair, all in Java modified UTF-8.
    const auto nested_literal = decode_hex("08000474657874000e225c09c080e992a5eda0bdedb491");
    const auto lock = join(join(fields({1,596,1,0,76}), decode_hex(
        "0a0a000a636f6d706f6e656e74730a00156d696e6563726166743a637573746f6d5f6e616d65")),
        join(nested_literal, {0,0,0}));
    const auto tile = join(fields({1,596,1,0,58,24}), decode_hex(
        "0a0a00125075626c696342756b6b697456616c756573030008746573743a696e74000000470000"));
    Client creative_writer(tables);
    for (const auto& fixture : {tile, lock}) {
        const auto encoded = make_packet(fixture);
        inbound(creative_writer, creative, creative_frame(p, encoded), 0x37, creative_frame(774, fixture));
    }
    auto invalid_tile = tile;
    invalid_tile[fields({1,596,1,0,58}).size()] = 1;
    reject_stack(invalid_tile);
    auto invalid_wire = make_packet(tile);
    constexpr std::string_view values_key = "PublicBukkitValues";
    const auto key_byte = std::search(invalid_wire.begin(), invalid_wire.end(), values_key.begin(), values_key.end());
    require(key_byte != invalid_wire.end(), "missing shulker tile data");
    *key_byte = 'X';
    inbound(creative_writer, creative, creative_frame(p, invalid_wire), -1);
    if (p < 770) {
        auto extra = lock;
        extra.pop_back();
        reject_stack(join(extra, decode_hex("080005657874726100015800")));
        if (p < 766) {
            const auto display = join(fields({1,596,1,0,6,10}), join(nested_literal, {0}));
            const auto legacy_name = make_packet(display);
            inbound(creative_writer, creative, creative_frame(p, legacy_name), 0x37, creative_frame(774, display));
        }
    }
    auto too_many = join(prefix, {28});
    too_many.insert(too_many.end(), 28, 0);
    reject_stack(too_many);
    reject_stack(join(prefix, fields({1,1,581,0,0})));
    reject_stack(join(prefix, fields({1,100,898,0,0})));
    reject_stack(join(prefix, fields({1,1,1,1,0,73,0})));
    reject_stack(join(prefix, fields({1,1,99999,0,0})));
    reject_stack(fields({2,596,1,0,73,0}));
    auto legacy_prediction = [&](const Bytes& item, bool expected) {
        const auto head = classic_protocol(p) ? Bytes{5,0,2,0,0,1,1} :
            p == 755 ? Bytes{5,0,2,0,1,0} : Bytes{5,8,0,2,0,1,0};
        const auto raw = join(head, item);
        Client reader(tables);
        inbound(reader, click, raw, expected ? 0x11 : -1, fields({5,p < 756 ? -1 : 8,0,2,0,1,0,0}));
    };
    if (p < 770) legacy_prediction(wire, true);
    if (p >= 766) {
        const int box = tables->client(Registry::item, 596), key = tables->client(Registry::component, 73);
        const auto wrong = p >= 775 ? fields({1,box,1,0,key,1,1,box,1,0,0})
                                    : fields({1,box,1,0,key,1,1,box,0,0});
        const auto overflow = join(fields({1,box,1,0,key,28}), Bytes(28,0));
        Client writer(tables);
        inbound(writer, creative, creative_frame(p, wire), 0x37, creative_frame(774, stack));
        if (p >= 770) {
            inbound(writer, creative, join({0,36}, wire), -1);
            auto truncated = creative_frame(p, wire);
            truncated.pop_back();
            inbound(writer, creative, truncated, -1);
        }
        if (p >= 775) {
            const int diamond = tables->client(Registry::item, 898);
            const auto short_box = fields({1,box,1,0,key,2,0,1,diamond,3,0,0});
            require(make_packet(fields({1,596,1,0,73,2,0,3,898,0,0})) == short_box, "invalid optional template");
            inbound(writer, creative, fields({0,36,1,box,1,0,key,6,1,2,diamond,1,0,0}), -1);
            inbound(writer, creative, fields({0,36,1,box,1,0,key,6,1,1,0,1,0,0}), -1);
            inbound(writer, creative, fields({0,36,1,box,1,0,key,6,1,1,diamond,0,0,0}), -1);
        }
        for (const auto& bad : {wrong, overflow}) {
            inbound(writer, creative, creative_frame(p, bad), -1);
            if (p < 770) legacy_prediction(bad, false);
        }
        return;
    }
    // Reconstruct only the typed subset. Do not pass through client NBT.
    Client writer(tables);
    inbound(writer, creative, join({0,36}, wire), 0x37, creative_frame(774, stack));
    const auto offset = [&](std::string_view text) {
        auto it = std::search(wire.begin(), wire.end(), text.begin(), text.end());
        require(it != wire.end(), "missing shulker item field");
        return static_cast<std::size_t>(it - wire.begin());
    };
    const auto list = offset("Items") + 5;
    require(wire[list] == 10 && wire[list+4] == 6, "empty slots were not omitted");
    require(offset("minecraft:healing") && offset("minecraft:arrow") && offset("minecraft:diamond_sword") &&
            offset("minecraft:sharpness") && offset("minecraft:mending"), "legacy nested item translation");
    if (p >= 757) require(offset("minecraft:shulker_box") > list, "missing BlockEntityTag type");
    const auto first_slot = offset("Slot") + 4;
    constexpr std::string_view slot_key = "Slot";
    const auto second = std::search(wire.begin() + static_cast<std::ptrdiff_t>(first_slot), wire.end(),
                                    slot_key.begin(), slot_key.end());
    require(second != wire.end() && second[4] == 2 && wire[first_slot] == 0, "wrong sparse slots");
    const auto change = [&](std::size_t index, std::uint8_t value) {
        auto corrupt = wire;
        corrupt.at(index) = value;
        legacy_prediction(corrupt, false);
        inbound(writer, creative, join({0,36}, corrupt), -1);
    };
    change(list, 8);
    change(list + 4, 28);
    change(first_slot, 27);
    change(static_cast<std::size_t>(second - wire.begin()) + 4, 0);
    change(offset("Count") + 5, 0);
    change(offset("minecraft:healing") + 10, 'z');
    change(offset("ChargedProjectiles") + 18 + 4, 2);
    change(offset("Damage") + 6, 0xff);
    reject_stack(join(prefix, fields({1,1,1121,1,0,49,1,42,0,0,0})));
    reject_stack(join(prefix, fields({1,1,1121,1,0,49,1,24,0,1,0})));
    reject_stack(fields({1,1,1,0,73,0}));
}

void check_rocket(const std::shared_ptr<const Tables>& tables) {
    Client client(tables);
    const int p = tables->protocol();
    const auto packet = [&](Registry direction, int id) { return p == 773 ? id : tables->client(direction, id); };
    const int rocket = tables->client(Registry::item, 1242);
    const int component = p < 766 ? -1 : tables->client(Registry::component, 67);
    const auto meta = packet(Registry::clientbound, 0x61);
    const auto creative = packet(Registry::serverbound, 0x37);
    const int index = p < 755 ? 7 : 8;
    const int optional = p < 761 ? 17 : p == 761 ? 18 : p >= 766 && p <= 772 ? 20 : 19;
    require(rocket > 0 && tables->client(Registry::entity, 53) >= 0 && (p < 766 || component >= 0),
            "missing firework mapping");
    for (int flight : {1, 2, 3}) {
        const auto stack = fields({1,1242,1,0,67,flight,0});
        const auto attach = [](int first, int integer, int boolean, const Bytes& item) {
            auto row = join(fields({48,first,boolean - 1}), item);
            return join(join(row, fields({first + 1,integer,300,first + 2,boolean,1})), {255});
        };
        auto wire = fields({1,rocket});
        if (p < 766) {
            wire = join(wire, p < 764 ? Bytes{1,10,0,0} : Bytes{1,10});
            wire = join(wire, decode_hex("0a000946697265776f726b73010006466c69676874"));
            wire = join(wire, fields({flight,0,0}));
        } else wire = join(wire, fields({1,0,component,flight,0}));
        require(convert(client, 0x61, attach(8, 19, 8, stack), meta) ==
                attach(index, optional, p < 761 ? 7 : 8, wire), "wrong firework flight or owner");
        inbound(client, creative, creative_frame(p, wire), 0x37, creative_frame(774, stack));
        auto invalid = wire;
        invalid[invalid.size() - (p < 766 ? 3 : 2)] = 4;
        inbound(client, creative, creative_frame(p, invalid), -1);
        invalid = wire;
        if (p < 766) {
            invalid.resize(invalid.size() - 2);
            const auto list = join(invalid, decode_hex("09000a4578706c6f73696f6e730a000000000000"));
            inbound(client, creative, creative_frame(p, list), 0x37, creative_frame(774, stack));
            invalid = join(invalid, decode_hex("09000a4578706c6f73696f6e730a00000001000000"));
        } else invalid.back() = 1;
        inbound(client, creative, creative_frame(p, invalid), -1);
    }
}

void check_hanging_frame(const std::shared_ptr<const Tables>& tables) {
    Client client(tables);
    const int p = tables->protocol();
    const auto packet = [&](int id) { return p == 773 ? id : tables->client(Registry::clientbound,id); };
    const int frame = tables->client(Registry::entity, 73);
    const int elytra = tables->client(Registry::item, 862);
    require(frame >= 0 && elytra > 0, "missing End ship frame mappings");
    const auto spawn = [](int protocol, int type) {
        WriteBuffer b;
        b.append_varint(47);
        b.append_i64(2); b.append_i64(3);
        b.append_varint(type);
        for (double pos : {23.5, 89.5, -7.5}) b.append_i64(std::bit_cast<std::int64_t>(pos));
        if (protocol >= 773) b.append_u8(0);
        b.append_u8(0); b.append_u8(128);
        if (protocol >= 759) {
            b.append_u8(128);
            b.append_varint(2);
        } else b.append_i32(2);
        if (protocol < 773) for (int i = 0; i < 3; ++i) b.append_u16(0);
        return b.raw();
    };
    require(convert(client, 0x01, spawn(774,73), p < 759 ? 0 : packet(0x01)) == spawn(p,frame),
            "hanging frame facing or velocity");
    const int index = p < 755 ? 7 : 8;
    auto metadata = fields({47, index, p < 761 ? 6 : 7, 1, elytra});
    if (p < 766) {
        // The old item constructor always attaches Damage=0 to a fresh elytra.
        metadata = join(metadata, p < 764 ? Bytes{1,10,0,0} : Bytes{1,10});
        metadata = join(metadata, decode_hex("03000644616d6167650000000000"));
    } else metadata = join(metadata, {0,0});
    metadata = join(metadata, fields({index + 1,1,3}));
    metadata.push_back(255);
    require(convert(client, 0x61, join(fields({47,8,7,1,862,0,0,9,1,3}), {255}),
                    packet(0x61)) == metadata, "framed elytra or rotation");
}

void check_beacon(const std::shared_ptr<const Tables>& tables) {
    Client client(tables);
    const int p = tables->protocol();
    const auto packet = [&](Registry direction, int id) { return p == 773 ? id : tables->client(direction, id); };
    const int select = packet(Registry::serverbound, 0x33);
    const auto clientbound = [&](int id) { return packet(Registry::clientbound, id); };
    require(select > 0, "no beacon selection packet");
    // Authoritative power IDs: speed=0, regeneration=9. The negative
    // sentinel is encoded as a full five-byte VarInt on 1.16–1.18.
    const auto raw = [](int first, int second) {
        WriteBuffer packet_data;
        packet_data.append_varint(first);
        packet_data.append_varint(second);
        return packet_data.raw();
    };
    const int first = p < 764 ? 1 : 0;
    const int other = p < 764 ? 10 : 9;
    inbound(client, select, p < 759 ? raw(1, 10) : fields({1,first,1,other}), 0x33, {1,0,1,9});
    inbound(client, select, p < 759 ? raw(1, -1) : fields({1,first,0}), 0x33, {1,0,0});
    inbound(client, select, p < 759 ? raw(-1, -1) : fields({0,0}), 0x33, {0,0});
    inbound(client, select, p < 759 ? raw(-2, 10) : Bytes{2,0}, -1);
    inbound(client, select, p < 759 ? raw(255, 10) : fields({1,255,0}), -1);
    const auto trailing = p < 759 ? Bytes{1,1,0} : Bytes{0,0,0};
    PacketView invalid_selection{select, trailing.data(), trailing.size()};
    std::string why;
    require(!client.incoming(invalid_selection, why) && !why.empty(), "trailing beacon selection");

    const auto tile = [](int format, int kind, bool active) {
        WriteBuffer b;
        const auto name = [&](std::string_view key) {
            b.append_u16(static_cast<std::uint16_t>(key.size()));
            b.append(key.data(), key.size());
        };
        const auto number = [&](std::string_view key, int n) {
            b.append_u8(3); name(key); b.append_i32(n);
        };
        const auto string = [&](std::string_view key, std::string_view value) {
            b.append_u8(8); name(key); name(value);
        };
        const auto pos = (std::uint64_t{0x3fffffb} << 38) | (std::uint64_t{0x3fffffa} << 12) | 85;
        b.append_i64(std::bit_cast<std::int64_t>(pos));
        b.append_varint(kind);
        b.append_u8(10);
        if (format < 764) {
            b.append_u16(0);
            number("Primary",active ? 1 : -1);
            number("Secondary",active ? 10 : -1);
        }
        number("Levels",active ? 4 : 0);
        if (format >= 764 && active) {
            string("primary_effect","minecraft:speed");
            string("secondary_effect","minecraft:regeneration");
        }
        if (format < 755) {
            string("id","minecraft:beacon");
            number("x",-5); number("y",85); number("z",-6);
        }
        b.append_u8(0);
        return b.raw();
    };
    const int beacon = p < 757 ? 3 : packet(Registry::block_entity, 15);
    for (bool active : {false,true}) {
        const auto source = tile(774, 15, active);
        require(convert(client, 0x06, source, clientbound(0x06)) == tile(p, beacon, active),
                "wrong beacon effect, position or action byte");
    }
    if (p < 764) {
        auto invalid = tile(774,15,true);
        invalid[invalid.size()-2] = 'Q';
        convert(client, 0x06, invalid, -1);
        invalid = tile(774,15,true);
        invalid.pop_back();
        convert(client, 0x06, join(invalid, decode_hex("0300064c6576656c730000000100")), -1);
    }
    const Bytes active{5,0,1,0,1}, absent{5,0,2,0,0}, level{5,0,0,0,4};
    const auto data = [&](const Bytes& packet_data) {
        return convert(client, 0x13, packet_data, clientbound(0x13));
    };
    convert(client, 0x39, {5,9,8,0,1,'B'}, clientbound(0x39));
    require(data(active) == active && data(level) == level &&
            data(absent) == (p < 764 ? Bytes{5,0,2,255,255} : absent),
            "wrong beacon properties");
    require(data({7,0,2,0,0}) == Bytes{7,0,2,0,0}, "another menu was modified");
    convert(client, 0x11, {5}, clientbound(0x11));
    require(data(absent) == absent, "stale beacon properties after close");
    convert(client, 0x39, {5,9,8,0,1,'B'}, clientbound(0x39));
    convert(client, 0x39, {5,2,8,0,1,'C'}, clientbound(0x39));
    require(data(absent) == absent, "recycled beacon menu ID");
}

void check_merchant(std::shared_ptr<const Tables> tables) {
    check_hanging_frame(tables);
    check_rocket(tables);
    check_beacon(tables);
    check_shulker(tables);
    Client client(tables);
    const auto p = tables->protocol();
    const auto id = [&](Registry key, int index) {
        const int value = p == 773 && (key == Registry::clientbound || key == Registry::serverbound)
            ? index : tables->client(key, index);
        require(value >= 0, "missing merchant table entry");
        return value;
    };
    const auto cb = id(Registry::clientbound, 0x32);
    const auto sb = id(Registry::serverbound, 0x32);
    inbound(client, sb, fields({129}), 0x32, fields({129}));
    const auto encoded = [&](int item, int count, bool cost, int key = 0, int enchant = 0) {
        const int wire = id(Registry::item, item);
        if (p >= 766) {
            auto bytes = cost ? fields({wire, count, key ? 1 : 0}) : fields({count, wire, key ? 1 : 0, 0});
            if (key) {
                bytes = join(bytes, fields({id(Registry::component, key), 1, id(Registry::enchantment, enchant), 1}));
                if (p < 770) bytes.push_back(1);
            }
            return bytes;
        }
        auto bytes = fields({1, wire, count, key ? 10 : 0});
        if (!key) return bytes;
        if (p < 764) bytes.insert(bytes.end(), {0, 0});
        const auto text = [&](std::string_view value) {
            bytes.insert(bytes.end(), {0, static_cast<std::uint8_t>(value.size())});
            bytes.insert(bytes.end(), value.begin(), value.end());
        };
        bytes.push_back(9);
        text(key == 41 ? "StoredEnchantments" : "Enchantments");
        bytes.insert(bytes.end(), {10,0,0,0,1, 2,0,3,'l','v','l',0,1, 8,0,2,'i','d'});
        text(key == 41 ? "minecraft:mending" : "minecraft:sharpness");
        bytes.push_back(0);
        if (key == 13) {
            bytes.push_back(3);
            text("Damage");
            bytes.insert(bytes.end(), {0,0,0,0});
        }
        bytes.push_back(0);
        return bytes;
    };
    const auto book = encoded(1244, 1, false, 41, 23);
    const auto sword = encoded(936, 1, true, 13, 33);
    const Bytes terms = decode_hex("00000000000000001000000003fffffffe3f00000000000007");
    auto input = fields({899,8,0, 1,1244,1,0,41,1,23,1, 1,1029,1,0});
    auto target = join(encoded(899, 8, true), book);
    if (p < 759 || p >= 766) target.push_back(1);
    target = join(target, encoded(1029, 1, true));
    input = join(join(input, terms), fields({936,1,1,13,1,33,1, 2,898,0,0, 0}));
    target = join(join(join(target, terms), sword), encoded(898, 2, false));
    target.push_back(0);
    input = join(input, terms);
    target = join(target, terms);
    const Bytes tail{1,3,1,1};
    const auto request = join(join({5,2}, input), tail);
    require(convert(client, 0x32, request, cb) == join(join({5,2}, target), tail),
            "merchant item predicate, discount or stock layout");
    for (std::size_t n = 0; n < request.size(); ++n)
        convert(client, 0x32, Bytes(request.data(), request.data() + n), -1);
    convert(client, 0x32, join(request, {0}), -1);
    convert(client, 0x32, fields({5,256}), -1);
    for (auto bad : {fields({5,1,0,8,0}), fields({5,1,899,0,0}), fields({5,1,899,1,0,0}),
                     fields({5,1,899,1,105}), fields({5,1,899,1,2,3,1,3,2})})
        convert(client, 0x32, join(join(bad, input), tail), -1);
    auto invalid = request;
    invalid.back() = 2;
    convert(client, 0x32, invalid, -1);
    invalid = request;
    invalid[invalid.size() - 12] = 0x7f;
    invalid[invalid.size() - 11] = 0x80;
    convert(client, 0x32, invalid, -1);
    // Check the count transition above 127 independently of the shape of a row.
    Bytes bulk = fields({5,130});
    Bytes wanted = p < 759 ? Bytes{5,130} : bulk;
    for (int i = 0; i < 65; ++i) {
        bulk.insert(bulk.end(), input.begin(), input.end());
        wanted.insert(wanted.end(), target.begin(), target.end());
    }
    require(convert(client, 0x32, join(bulk, tail), cb) == join(wanted, tail), "merchant list count");
    if (p >= 770) return;
    const auto click = id(Registry::serverbound, 0x11);
    const auto creative = id(Registry::serverbound, 0x37);
    const auto prefix = classic_protocol(p) ? Bytes{5,0,2,0,0,1,1}
                      : p == 755 ? Bytes{5,0,2,0,1,0} : Bytes{5,8,0,2,0,1,0};
    const auto expected = fields({5, p <= 755 ? -1 : 8, 0,2,0,1,0,0});
    const auto valid = [&](const Bytes& data) { inbound(client, click, join(prefix, data), 0x11, expected); };
    const auto reject = [&](const Bytes& data) {
        const auto raw = join(prefix, data);
        PacketView packet{click, raw.data(), raw.size()};
        std::string why;
        require(!client.incoming(packet, why) && !why.empty(), "accepted a malformed click prediction");
    };
    valid(book);
    valid(encoded(936, 1, false, 13, 33));
    reject(join(book, {0}));
    if (p >= 766) {
        const auto tome = id(Registry::item, 1244);
        const auto stored = id(Registry::component, 41);
        const auto damage = id(Registry::component, 3);
        const auto repair = id(Registry::enchantment, 23);
        const auto tool = id(Registry::item, 936);
        const auto base = fields({1,tome,1,0,stored});
        for (int level : {0,256,-1}) reject(join(base, fields({1,repair,level,1})));
        reject(join(base, fields({2,repair,1,repair,1,1})));
        reject(join(base, fields({1,repair,1,2})));
        reject(join(base, fields({1,999,1,1})));
        reject(join(base, fields({44})));
        reject(fields({1,tome,1,0,damage,5}));
        reject(fields({1,tool,2,0,damage,5,damage,6}));
        reject(fields({1,tool,1,0,damage,-1}));
        reject(fields({1,tool,1,1,damage,17,stored}));
        reject(fields({1,tool,1,0,stored,1,repair,1,1}));
        valid(fields({1,tool,1,0,damage,17}));
        return;
    }
    inbound(client, creative, join({0,36}, book), 0x37, fields({0,36,1,1244,1,0,41,3,1,23,1}));
    inbound(client, creative, join({0,36}, encoded(936, 1, false, 13, 33)),
            0x37, fields({0,36,1,936,1,0,13,3,1,33,1}));
    const auto start = fields({1,id(Registry::item, 1244),1}).size() + (p < 764 ? 3 : 1);
    const auto list = start + 21;
    const auto entry = list + 5;
    for (auto [offset, bad] : std::array<std::pair<std::size_t, int>, 9>{{
            {start,8}, {start + 1,1}, {list,8}, {list + 4,44}, {entry,3},
            {entry + 6,1}, {entry + 7,0}, {entry + 13,1}, {entry + 15,'x'}}}) {
        auto body = book;
        body.at(offset) = static_cast<std::uint8_t>(bad);
        reject(body);
    }
    auto duplicate = book;
    duplicate[list + 4] = 2;
    duplicate.insert(duplicate.end() - 1, book.begin() + entry, book.end() - 1);
    reject(duplicate);
    duplicate = book;
    duplicate.insert(duplicate.end() - 1, book.begin() + start, book.end() - 1);
    reject(duplicate);
}

void check_end(int p, const std::filesystem::path& directory) {
    std::string error;
    auto tables = Tables::open(p, directory, error);
    if (!tables) throw std::runtime_error(error);
    Client client(tables);
    const auto mapped = [&](int id) { return p == 773 ? id : tables->client(Registry::clientbound, id); };
    check_end_light(client, p, mapped(0x2f), mapped(0x50));
    if (p < 774) check_effects(client, p, mapped(0x82), mapped(0x4c), mapped(8));
    check_bobber(client, *tables, mapped(1), mapped(0x61));
    check_villager(client, p, mapped(0x61));
    check_merchant(tables);
    check_sign(client, p, mapped(0x06), p <= 756 ? 9 : p == 773 ? 7 : tables->client(Registry::block_entity, 7));
    if (p == 778) {
        const auto commands = [](bool modern, const std::string& registry) {
            WriteBuffer tree;
            tree.append_varint(4);
            tree.append_u8(0); tree.append_varint(3); tree.append_varint(1); tree.append_varint(2); tree.append_varint(3);
            tree.append_u8(22); tree.append_varint(0); tree.append_string("advancement");
            tree.append_varint(modern ? 43 : 47); tree.append_string(registry);
            if (modern) tree.append_varint(0);
            else tree.append_string("minecraft:ask_server");
            tree.append_u8(6); tree.append_varint(0); tree.append_string("time");
            tree.append_varint(modern ? 58 : 43);
            if (modern) tree.append_u8(1);
            tree.append_i32(1);
            tree.append_u8(6); tree.append_varint(0); tree.append_string("location");
            tree.append_varint(modern ? 61 : 10);
            if (modern) tree.append_u8(1);
            tree.append_varint(0);
            return tree.raw();
        };
        const std::string advancement = "minecraft:advancement";
        require(convert(client, 0x10, commands(false, advancement), mapped(0x10)) == commands(true, advancement),
                "26.4 command parser or time bounds");
        convert(client, 0x10, commands(false, "unhandled:key"), -1);
    }
    if (p >= 777) {
        for (int front : {0, 1}) {
            auto update = fields({0,0,0,0,0,0,0,0,1,'a',0,0,2,'b','c',front});
            inbound(client, 0x3e, update, 0x3b, fields({0,0,0,0,0,0,0,0,front,1,'a',0,0,2,'b','c'}));
            update.back() = 2;
            inbound(client, 0x3e, update, -1);
        }
    }
    // Release registry IDs, independent of the tables under test.
    constexpr int sounds[]{399,399,402,402,430,430,465,508,517,517,546,576,576,596,602,606,615,615,646,668,697,699,703,501};
    constexpr int gates[]{513,513,513,513,537,537,576,600,603,603,603,603,603,624,631,635,635,635,665,665,667,667,725,734};
    static_assert(std::size(gates) == 778 - 755 + 1 && std::size(sounds) == std::size(gates));
    const int sound = sounds[p - 755] + 1;
    const int breath = p <= 756 ? 9 : p <= 765 ? 8 : p <= 772 ? 7 : p <= 775 ? 8 : 15;
    const int emitter = breath + 14;
    for (float power : {1.5f, 6.f}) {
        WriteBuffer source, target;
        const auto bits = std::bit_cast<std::int32_t>(power);
        const int variant = power < 2 ? 1 : 0;
        for (double d : {1., -2., 3.125}) {
            source.append_i64(std::bit_cast<std::int64_t>(d));
            if (p <= 760) target.append_i32(std::bit_cast<std::int32_t>(static_cast<float>(d)));
            else target.append_i64(std::bit_cast<std::int64_t>(d));
        }
        source.append_i32(bits);
        source.append_i32(0);
        source.append_u8(0);
        source.append_varint(22 + variant);
        source.append_varint(669);
        source.append_varint(0);
        if (p < 768) {
            target.append_i32(bits);
            target.append_varint(0);
            for (int i = 0; i < 3; ++i) target.append_i32(0);
            if (p >= 765) {
                target.append_varint(0);
                target.append_varint(emitter + 1);
                target.append_varint(emitter);
                if (p == 765) {
                    target.append_string("minecraft:entity.generic.explode");
                    target.append_u8(0);
                } else target.append_varint(sound);
            }
        } else {
            if (p >= 773) {
                target.append_i32(bits);
                target.append_i32(0);
            }
            target.append_u8(p == 778 ? 1 : 0);
            target.append_varint(emitter + variant);
            if (p == 778) target.append_u8(1);
            target.append_varint(sound);
            if (p >= 773) target.append_varint(0);
            if (p == 777) target.append_u8(1);
        }
        require(convert(client, 0x24, source.raw(), mapped(0x24)) == target.raw(), "explosion layout");
        if (p <= 760) {
            auto outside_float = source.raw();
            outside_float[0] = 0x7e;
            convert(client, 0x24, outside_float, -1);
        }
        for (int count : {-1, 1, 217, 65535, 65536, 65537}) {
            auto changed = source.raw();
            for (unsigned i = 0; i < 4; ++i)
                changed[28 + i] = static_cast<std::uint8_t>(static_cast<unsigned>(count) >> (24 - 8 * i));
            if (count < 0 || count > 65536) {
                convert(client, 0x24, changed, -1);
                continue;
            }
            auto expected = target.raw();
            if (p >= 773)
                for (unsigned i = 0; i < 4; ++i) expected[28 + i] = changed[28 + i];
            require(convert(client, 0x24, changed, mapped(0x24)) == expected, "explosion block count");
        }
        for (std::size_t i = 0; i < source.size(); ++i) {
            auto short_frame = source.raw();
            short_frame.resize(i);
            convert(client, 0x24, short_frame, -1);
        }
        for (unsigned offset : {24U, 32U, 33U, 34U, 36U}) {
            auto bad = source.raw();
            bad[offset] = offset == 24 ? 0xff : 5;
            if (offset == 24) bad[offset + 1] = 0xc0;  // negative NaN
            convert(client, 0x24, bad, -1);
        }
    }
    auto title = decode_hex("0a0800097472616e736c617465001d656e746974792e6d696e6563726166742e656e6465725f647261676f6e00");
    Bytes add(17, 0);
    add.front() = 1;
    const auto bar = join(join(add, title), decode_hex("3f800000000006"));
    if (p <= 764) {
        WriteBuffer json;
        json.append_string(R"({"translate":"entity.minecraft.ender_dragon"})");
        title = json.raw();
    }
    require(convert(client, 9, bar, mapped(9)) == join(join(add, title), decode_hex("3f800000000006")),
            "boss title or flags");
    if (p <= 764) {
        auto cut = bar;
        cut.pop_back();
        convert(client, 9, cut, -1);
    }
    const auto metadata = mapped(0x61);
    convert(client, 1, entity_spawn(65, 3), mapped(1));
    const auto cloud = decode_hex("41080340a000000908010a10083f800000ff");
    auto old = decode_hex("41080340a00000");
    const int slot = p <= 765 ? 10 : 9;
    if (p <= 760) old[2] = 2;
    old = join(old, fields({slot, p <= 760 ? 7 : 8, 1, slot+1,
                            p <= 760 ? 15 : 762 <= p && p < 773 ? 17 : 16, breath}));
    if (p >= 773) old = join(old, decode_hex("3f800000"));
    old.push_back(255);
    require(convert(client, 0x61, cloud, metadata) == old, "dragon cloud metadata");
    auto wrong = cloud;
    wrong[12] = 22;
    convert(client, 0x61, wrong, -1);
    wrong = cloud;
    wrong[13] = 0x7f;
    convert(client, 0x61, wrong, -1);
    convert(client, 0x4b, {1,65}, mapped(0x4b));
    if (p <= 765) convert(client, 0x61, cloud, -1);
    convert(client, 1, entity_spawn(65, 57), p <= 758 ? 2 : mapped(1));
    const Bytes charging{65,16,8,1,255};
    require(convert(client, 0x61, charging, metadata) == (p <= 760 ? Bytes{65,16,7,1,255} : charging), "ghast charging");
    convert(client, 1, entity_spawn(65, 45), mapped(1));
    auto crystal = decode_hex("41080b010000000000000080090800ff");
    const auto beam = p <= 760 ? decode_hex("41080a010000000000000080090700ff") : crystal;
    require(convert(client, 0x61, crystal, metadata) == beam, "crystal target and bottom");
    WriteBuffer particle;
    particle.append_u8(1);
    particle.append_u8(0);
    particle.raw().resize(38, 0);
    particle.append_i32(std::bit_cast<std::int32_t>(.25f));
    particle.append_i32(128);
    particle.append_varint(8);
    particle.append_i32(std::bit_cast<std::int32_t>(1.25f));
    WriteBuffer effect;
    if (p <= 758) effect.append_i32(breath);
    else if (p >= 777 || p <= 765) effect.append_varint(breath);
    if (p >= 777) effect.append_i32(std::bit_cast<std::int32_t>(1.25f));
    effect.append_u8(1);
    if (p >= 769) effect.append_u8(0);
    effect.raw().resize(effect.size() + 36, 0);
    for (int i = 0; i < (p >= 777 ? 3 : 1); ++i)
        effect.append_i32(std::bit_cast<std::int32_t>(.25f));
    if (p >= 777) {
        effect.append_varint(128);
        effect.append_varint(0);
    } else {
        effect.append_i32(128);
        if (p >= 766) effect.append_varint(breath);
        if (p >= 773) effect.append_i32(std::bit_cast<std::int32_t>(1.25f));
    }
    require(convert(client, 0x2e, particle.raw(), mapped(0x2e)) == effect.raw(), "level particle shape");
    particle.raw().pop_back();
    convert(client, 0x2e, particle.raw(), -1);
    const auto location = decode_hex("000016fffffe204b");
    auto gateway = decode_hex("0a04000341676500000000000000c80b000b657869745f706f7274616c00000003000003d00000003ffffffec301000d457861637454656c65706f72740100");
    auto legacy = decode_hex("0a04000341676500000000000000c80a000a45786974506f7274616c03000158000003d0030001590000003f0300015afffffec30001000d457861637454656c65706f72740100");
    if (p < 764) legacy.insert(legacy.begin() + 1, 2, 0);
    require(convert(client, 6, join(join(location,{22}), gateway), mapped(6)) ==
            join(join(location, fields({p <= 756 ? 8 : p <= 760 ? 20 : p < 768 ? 21 : 22})), p <= 765 ? legacy : gateway), "gateway NBT");
    require(convert(client, 7, join(location, fields({1,0,665})), mapped(7)) ==
        join(location, fields({1,0,gates[p-755]})), "gateway block event");
    if (p <= 765) {
        gateway[32] = 2;
        convert(client, 6, join(join(location,{22}), gateway), -1);
    }
    auto sound_packet = decode_hex("ee090700000034fffffe34000000273f8000003f800000f0f18f3aa948c596");
    if (p <= 764) {
        // The exact player-teleport cue did not exist before 1.20.3.
        // A silent pearl arrival must not swallow the adjoining packets.
        WriteBuffer mixed, expected;
        packet_append(mixed, 0x08, Bytes(9, 0));
        packet_append(mixed, 0x73, sound_packet);
        packet_append(mixed, 0x08, Bytes(9, 0));
        for (int n = 0; n < 2; ++n) packet_append(expected, mapped(8), Bytes(9, 0));
        const auto* data = mixed.data();
        auto length = mixed.size();
        require(client.outgoing(data, length, error) && Bytes(data, data + length) == expected.raw(),
                "lost packet beside pearl arrival");
        sound_packet[2] = 6;
        convert(client, 0x73, sound_packet, -1);
        sound_packet[2] = 7;
        sound_packet[15] = 0;
        convert(client, 0x73, sound_packet, -1);
        sound_packet[15] = 0x3f;
        sound_packet.pop_back();
        convert(client, 0x73, sound_packet, -1);
    } else {
        auto expected = fields({tables->client(Registry::sound, 1261) + 1});
        expected.insert(expected.end(), sound_packet.begin() + 2, sound_packet.end());
        require(convert(client, 0x73, sound_packet, mapped(0x73)) == expected,
                "lost modern pearl arrival");
    }
    if (p >= 777) check_path_batch(client, *tables);
    std::cout << p << " End arena, effects, updates and rejection guards OK\n";
}

void entity_layouts(Client& client, const Tables& tables) {
    const auto protocol = tables.protocol();
    const auto mapped = [&](int id) {
        return protocol == 773 ? id : tables.client(Registry::clientbound, id);
    };
    const auto metadata = mapped(0x61);
    const auto pose = static_cast<std::uint8_t>(protocol <= 760 ? 18 : protocol == 761 ? 19 :
                                               protocol >= 766 && protocol < 773 ? 21 : 20);
    require(convert(client, 0x61, {31,6,20,1,255}, metadata) == Bytes{31,6,pose,1,255},
            "wrong pose serializer");
    convert(client, 1, entity_spawn(37, 26), protocol <= 758 ? 2 : mapped(1));
    for (std::uint8_t variant : {std::uint8_t{0}, std::uint8_t{1}, std::uint8_t{2}}) {
        Bytes wire{37,16,8,1};
        if (protocol <= 760) wire[2] = 7;
        if (protocol >= 770) {
            const auto serializer = static_cast<std::uint8_t>(protocol < 773 ? 28 : protocol == 773 ? 27 : 30);
            wire.insert(wire.end(), {17,serializer,variant});
        }
        wire.push_back(255);
        require(convert(client, 0x61, {37,16,8,1,17,27,variant,255}, metadata) == wire,
                "chicken variant changed or lost baby flag");
    }
    convert(client, 0x61, {37,17,27,3,255}, -1);
    convert(client, 1, entity_spawn(37, 39), mapped(1));
    for (int item : {1032, 1033}) {
        auto egg = fields({37,8,7,1,item,0,0});
        egg.push_back(255);
        Bytes projection{37};
        if (protocol >= 770) {
            projection = fields({37,8,7,1,tables.client(Registry::item, item),0,0});
        }
        projection.push_back(255);
        require(convert(client, 0x61, egg, metadata) == projection, "wrong thrown egg appearance");
        if (protocol < 770) {
            convert(client, 0x5e, fields({1,item,0,0}), -1);  // Inventory is never projected.
            egg[egg.size() - 2] = 1;
            convert(client, 0x61, egg, -1);
        }
    }
    if (protocol >= 770) return;
    convert(client, 0x61, {37,17,27,0,255}, -1);  // No longer a chicken.
    convert(client, 0x4b, {1,37}, mapped(0x4b));
    auto orphan = fields({37,8,7,1,1032,0,0});
    orphan.push_back(255);
    convert(client, 0x61, orphan, -1);

    const auto spawn = entity_spawn(41, 49);
    convert(client, 1, spawn, -1); // Waiting for the paired DATA_VALUE must not publish a partial spawn.
    for (int amount : {0, 1, 17, 32767, 32768, 1000000}) {
        WriteBuffer batch;
        packet_append(batch, 0x01, spawn);
        auto value = fields({41,8,1,amount});
        value.push_back(255);
        packet_append(batch, 0x61, value);
        packet_append(batch, 0x63, Bytes{41,0});
        const auto* bytes = batch.data();
        auto size = batch.size();
        std::string why;
        const auto result = client.outgoing(bytes, size, why);
        if (amount == 0) {
            require(!result && bytes == batch.data() && size == batch.size(), "invalid orb accepted");
            continue;
        }
        require(result, "dedicated orb conversion failed");
        Reader frames(bytes, size);
        PacketView frame;
        require(packet_next(frames, frame) == FrameStatus::ok && frame.id == (protocol <= 761 ? 1 : 2) && frame.length == 27 &&
                frame.payload[0] == 41 && frame.payload[25] * 256 + frame.payload[26] == std::min(amount, 32767),
                "missing XP value or signed-short overflow");
        require(packet_next(frames, frame) == FrameStatus::ok && frame.id == mapped(0x63) && frames.empty(),
                "orb conversion swallowed trailing velocity");
        batch.clear();
        packet_append(batch, 0x61, value);
        bytes = batch.data();
        size = batch.size();
        require(client.outgoing(bytes, size, why) && !size, "obsolete XP metadata leaked");
        convert(client, 0x4b, {1,41}, mapped(0x4b));
        require(convert(client, 0x61, value, metadata) == value, "removed orb still tracked");
    }
    WriteBuffer wrong;
    packet_append(wrong, 0x01, spawn);
    packet_append(wrong, 0x61, Bytes{42,8,1,7,255});
    auto size = wrong.size();
    const auto* bytes = wrong.data();
    std::string why;
    require(!client.outgoing(bytes, size, why) && bytes == wrong.data() && size == wrong.size(),
            "stealing unrelated entity metadata");
}

void charged_1204(Client& client, int protocol) {
    // The expected network compound was produced by stock 1.20.4 using
    // a real CrossbowItem with three ItemStacks and ItemStack.save.
    auto bow = decode_hex("ff00ffff019e09010a0900124368617267656450726f6a656374696c65730a00000003"
                                "0800026964000f6d696e6563726166743a6172726f77010005436f756e740100"
                                "080002696400186d696e6563726166743a737065637472616c5f6172726f77010005436f756e740100"
                                "0800026964000f6d696e6563726166743a6172726f77010005436f756e740100"
                                "010007436861726765640103000644616d6167650000000000");
    const auto charged = fields({1,1339,1,0,47,3,1,895,0,0,1,1292,1,0,22,10,0,1,895,1,0,22,10,0});
    if (protocol <= 764) { bow[5] = 0xf7; bow[6] = 8; }
    if (protocol == 762) bow[5] = 0xf1;
    if (protocol == 761) bow[5] = 0xd8;
    if (protocol <= 760) bow[5] = 0xb6;
    if (protocol <= 758) bow[5] = protocol <= 756 ? 0x88 : 0x89;
    if (protocol < 764) bow.insert(bow.begin() + 9, 2, 0);
    if (protocol == 755) bow.erase(bow.begin() + 1);
    require(convert(client, 0x5e, charged, protocol <= 758 ? 0x16 : protocol <= 760 ? 0x13 : protocol == 761 ? 0x12 : protocol < 764 ? 0x14 : 0x15) == bow,
            "changed legacy crossbow compound");
    auto creative = Bytes{0,36};
    creative.insert(creative.end(), bow.begin() + (protocol == 755 ? 3 : 4), bow.end());
    inbound(client, protocol <= 758 ? 0x28 : protocol == 759 ? 0x2a : protocol < 764 ? 0x2b : protocol == 764 ? 0x2e : 0x2f, creative, -1);
    convert(client, 0x5e, fields({1,1339,1,0,47,1,1,895,1,0,3}), -1);
    convert(client, 0x5e, fields({1,1339,1,0,47,1,1,1293,0,0}), -1);
    convert(client, 0x5e, fields({1,1339,1,0,47,1,1,895,1,0,22}), -1);
    convert(client, 0x5e, fields({1,1339,1,0,47,1,1,895,1,0,22,10,1,0,1,97,1,0}), -1);
    convert(client, 0x5e, fields({1,1339,1,0,47,2,1,895,0,0,1,895,0,0}), -1);
    convert(client, 0x5e, fields({1,933,1,0,47,1,1,895,0,0}), -1);
    std::cout << protocol << " charged crossbow projection and restore guards ok\n";
}

void cooldown(Client& client, int protocol, const Tables& tables) {
    constexpr std::array ids{858,858,858,858,897,897,925,948,952,952,990,993,993};
    const int wire = protocol == 773 ? 0x16 : tables.client(Registry::clientbound, 0x16);
    for (int duration : {0,20,65535}) {
        WriteBuffer group;
        group.append_string("minecraft:ender_pearl");
        group.append_varint(duration);
        const auto wanted = protocol < 768 ? fields({ids.at(protocol - 755),duration}) : group.raw();
        require(convert(client, 0x16, group.raw(), wire) == wanted, "incorrect pearl cooldown");
        if (protocol < 768) {
            group.append_u8(0);
            convert(client, 0x16, group.raw(), -1);
        }
    }
    for (const auto& key : {"example:custom/path", "minecraft:air", "minecraft:blue_egg"}) {
        WriteBuffer group;
        group.append_string(key);
        group.append_varint(27);
        if (protocol >= 768) {
            require(convert(client, 0x16, group.raw(), wire) == group.raw(), "changed modern group");
            continue;
        }
        for (const bool adjacent : {false,true}) {
            WriteBuffer batch, wanted;
            const int other = tables.client(Registry::clientbound, 0x08);
            if (adjacent) {
                packet_append(batch, 0x08, Bytes(9,0));
                packet_append(wanted, other, Bytes(9,0));
            }
            packet_append(batch, 0x16, group.raw());
            if (adjacent) {
                packet_append(batch, 0x08, Bytes(9,1));
                packet_append(wanted, other, Bytes(9,1));
            }
            const auto* source = batch.data();
            auto length = batch.size();
            std::string why;
            require(client.outgoing(source, length, why) && length == wanted.size() &&
                    (!length || std::equal(source, source + length, wanted.data())), "custom cooldown projection");
        }
    }
    if (protocol >= 768) return;
    for (const std::string& key : std::array<std::string, 7>{
            "example:", ":custom", "Example:custom", "a/b:c", "a:b:c", "missing_namespace",
            std::string("minecraft:ender_pearl\0extra", 27)}) {
        WriteBuffer unknown;
        unknown.append_string(key);
        unknown.append_varint(0);
        convert(client, 0x16, unknown.raw(), -1);
    }
    WriteBuffer invalid;
    invalid.append_string("minecraft:ender_pearl");
    convert(client, 0x16, invalid.raw(), -1);
    invalid.append_varint(-1);
    convert(client, 0x16, invalid.raw(), -1);
}

void charged(int protocol, const char* directory) {
    struct Shot {
        int protocol, crossbow, arrow, spectral, charged, intangible;
    };
    constexpr std::array items{
        Shot{766,1189,801,1159,29,19}, Shot{767,1192,802,1159,29,19},
        Shot{768,1233,824,1201,39,20}, Shot{769,1243,833,1211,39,20},
        Shot{770,1254,842,1222,40,19}, Shot{771,1273,859,1240,40,19},
        Shot{772,1274,859,1240,40,19}, Shot{773,1322,895,1287,40,19},
        Shot{775,1340,896,1293,49,22}, Shot{776,1370,923,1322,49,22},
        Shot{777,1491,1009,1443,51,22}, Shot{778,1517,1032,1468,52,22}};
    std::string error;
    auto tables = Tables::open(protocol, directory, error);
    if (!tables) throw std::runtime_error(error);
    Client client(tables);
    entity_layouts(client, *tables);
    cooldown(client, protocol, *tables);
    if (protocol <= 765) return charged_1204(client, protocol);
    for (const auto& shot : items) {
        if (shot.protocol != protocol) continue;
        const auto server = fields({1,1339,1,0,47,3,1,895,0,0,1,1292,1,0,22,10,0,1,895,1,0,22,10,0});
        const auto wire = protocol >= 775
            ? fields({1,shot.crossbow,1,0,shot.charged,3,shot.arrow,1,0,0,
                      shot.spectral,1,1,0,shot.intangible,10,0,shot.arrow,1,1,0,shot.intangible,10,0})
            : fields({1,shot.crossbow,1,0,shot.charged,3,1,shot.arrow,0,0,
                      1,shot.spectral,1,0,shot.intangible,10,0,1,shot.arrow,1,0,shot.intangible,10,0});
        const int cursor = protocol == 773 ? 94 : tables->client(Registry::clientbound, protocol < 768 ? 0x14 : 94);
        const int creative = protocol == 773 ? 55 : tables->client(Registry::serverbound, 55);
        auto expected_cursor = wire;
        if (protocol < 768) expected_cursor.insert(expected_cursor.begin(), {0xff,0,0xff,0xff});
        require(convert(client, 94, server, cursor) == expected_cursor, "changed crossbow charges");
        inbound(client, creative, creative_frame(protocol, wire), 55, creative_frame(774, server));
        const auto one = fields({1,shot.crossbow,1,0,shot.charged,1,
                                 protocol >= 775 ? shot.arrow : 1,protocol >= 775 ? 1 : shot.arrow});
        inbound(client, creative, creative_frame(protocol, join(one, fields({2,0,shot.intangible,10,0,shot.intangible,10,0}))), -1);
        inbound(client, creative, creative_frame(protocol, join(one, fields({1,0,shot.intangible}))), -1);
        if (protocol >= 775) {
            inbound(client, creative, fields({0,36,1,shot.crossbow,1,0,shot.charged,1,1,shot.arrow,0,0}), -1);
            inbound(client, creative, fields({0,36,1,shot.crossbow,1,0,shot.charged,1,shot.arrow,0,0,0}), -1);
        }
        convert(client, 94, fields({1,1339,1,0,47,1,1,895,1,0,22,0}), -1);
        std::cout << protocol << " multishot nested mapping + marker bounds ok\n";
        return;
    }
    throw std::runtime_error("missing crossbow test profile");
}

void masks(Client& client) {
    WriteBuffer old, expected;
    for (auto* output : {&old, &expected}) {
        output->append_varint(-5);
        output->append_varint(8);
    }
    for (int mask : {0x02000002, 0, 0x10001, 0x03ffffff}) {
        old.append_varint(mask == 0 ? 0 : 1);
        if (mask) old.append_i64(mask);
    }
    const Bytes bits{4, 2, 0, 0, 2, 0, 3, 1, 0, 1, 4, 255, 255, 255, 3};
    expected.append(bits.data(), bits.size());
    for (auto* output : {&old, &expected}) {
        output->append_varint(2);
        for (int i = 0; i < 2; ++i) {
            output->append_varint(2048);
            output->raw().insert(output->raw().end(), 2048, static_cast<std::uint8_t>(i + 1));
        }
        output->append_varint(0);
    }
    require(convert(client, 47, old.raw(), 50) == expected.raw(), "wrong BitSet or nibble order");
    old.raw().pop_back();
    convert(client, 47, old.raw(), -1);
    convert(client, 47, fields({0, 0, 2}), -1);
    convert(client, 47, fields({0, 0, 0, 0, 0, 0, 1, 0}), -1);
}

void terrain(Client& client, const Tables& tables) {
    WriteBuffer source, target;
    for (int i = 0; i < 24; ++i) {
        if (i == 0) {
            source.append_u16(2048);
            source.append_u8(15);
            target.append_u16(2048);
            target.append_u16(1024);
            target.append_u8(16);
            for (int word = 0; word < 1024; ++word) {
                // air, water, stone, cave_air
                source.append_i64((15091LL << 45) | (1LL << 30) | (86LL << 15));
                target.append_i64((19479LL << 48) | (1LL << 32) | (89LL << 16));
            }
        } else if (i == 1) {
            source.append_u16(2048);
            target.append_u16(2048);
            target.append_u16(2048);
            for (auto* buf : {&source, &target}) {
                buf->append_u8(4);
                buf->append_varint(2);
                buf->append_varint(0);
                buf->append_varint(buf == &source ? 102 : 105);
                for (int j = 0; j < 256; ++j) buf->append_i64(0x1010101010101010LL);
            }
        } else {
            source.append_i32(0);
            target.append_i32(0);
            target.append_u16(0);
        }
        if (i) {
            source.append_u8(0);
            source.append_varint(0);
            target.append_u8(0);
            target.append_varint(tables.client(Registry::biome, 0));
            continue;
        }
        source.append_u8(7);
        for (unsigned q = 0; q < 64;) {
            std::uint64_t word = 0;
            for (unsigned n = 0; n < 9 && q < 64; n++, q++) word |= std::uint64_t(q) << (n * 7);
            source.append_i64(std::bit_cast<std::int64_t>(word));
        }
        target.append_u8(6);
        target.append_varint(64);
        for (int q = 0; q < 64; ++q) target.append_varint(tables.client(Registry::biome, q));
        for (unsigned cell = 0; cell < 4096;) {
            std::uint64_t word = 0;
            for (unsigned n = 0; n < 10 && cell < 4096; n++, cell++) {
                const unsigned x = cell % 16, z = cell / 16 % 16, y = cell / 256;
                const unsigned quart = x / 4 + 4 * (z / 4 + 4 * (y / 4));
                word |= std::uint64_t(quart) << (6 * n);
            }
            target.append_i64(std::bit_cast<std::int64_t>(word));
        }
    }
    const auto chunk = [](const WriteBuffer& sections) {
        WriteBuffer body;
        body.append_i64(0);
        body.append_varint(0);
        body.append_varint(static_cast<int>(sections.size()));
        body.append(sections.data(), sections.size());
        body.raw().insert(body.raw().end(), 7, 0);  // entities + masks + light arrays
        return body.raw();
    };
    const auto result = convert(client, 44, chunk(source), 47);
    require(result == chunk(target), "incorrect direct/indirect palette, biome projection or fluid count");
    source.raw()[2] = 13;
    convert(client, 44, chunk(source), -1);
    source.raw()[2] = 15;
    source.raw().pop_back();
    convert(client, 44, chunk(source), -1);
}

void old_biomes(const Tables& tables) {
    const auto regions = [&](unsigned bits, int last) {
        WriteBuffer data, section;
        section.append_u8(static_cast<std::uint8_t>(bits));
        if (bits == 6) section.append_varint(7); // 10 complete six-bit entries per long
        for (int i = 0; i < 64;) {
            std::uint64_t word = 0;
            for (unsigned j = 0; j < 64U / bits && i < 64; ++j, ++i) {
                // 1.19.4 does not have cherry_grove, backend biome #5.
                const int skipped = bits == 7 && tables.protocol() <= 762 && i % 9 >= 5 ? 1 : 0;
                // The 1.19.2 dynamic registry follows its own key order,
                // so both direct and single-value palettes need remapping.
                constexpr std::array ids118{25,24,55,36,9,44,53,10,27};
                constexpr std::array ids119{26,25,57,37,10,45,55,11,28};
                const auto& old = tables.format().pre_1_19() ? ids118 : ids119;
                const auto value = static_cast<std::uint64_t>(bits == 6 && tables.protocol() <= 760
                    ? old[i % 9] : i % 9 == 8 ? last : i % 9 + skipped);
                word |= value << (bits * j);
            }
            section.append_i64(std::bit_cast<std::int64_t>(word));
        }
        for (int n = 1; n < 24; ++n) {
            section.append_u8(0);
            const int first = tables.format().pre_1_19() ? 25 : 26;
            section.append_varint(bits == 6 && tables.protocol() <= 760 ? first : 0);
            if (bits == 6) section.append_varint(0);
        }
        data.append_varint(1);
        data.append_i64(-1);
        data.append_varint(static_cast<int>(section.size()));
        data.append(section.data(), section.size());
        return data;
    };
    auto input = regions(7, 64);
    Reader reader(input.raw());
    WriteBuffer encoded;
    require(tables.append_biomes(reader, encoded) && reader.empty() &&
            encoded.raw() == regions(6, tables.protocol() <= 762 ? 62 : 63).raw(),
            "1.21.3 direct biome palette or counted array");
    input = regions(7, 39); // pale_garden has no 1.21.3 equivalent
    Reader missing(input.raw());
    encoded.clear();
    require(!tables.append_biomes(missing, encoded), "published an unsupported biome");
}

void old_input(Client& client, const Tables& tables) {
    const auto input = tables.client(Registry::serverbound, 0x2a);
    const auto command = tables.client(Registry::serverbound, 0x29);
    if (tables.format().pre_1_21_2()) {
        inbound(client, input, {0x3f,0x80,0,0,0xbf,0x80,0,0,1}, 0x2a, {22});
        inbound(client, input, {0x7f,0xc0,0,0,0,0,0,0,1}, -1);
    } else {
        inbound(client, input, {22}, 0x2a, {22});
        inbound(client, input, {128}, -1);
    }
    inbound(client, command, {7,0,0}, -1, {}, 8);
    inbound(client, command, {7,0,1}, -1, {}, 7);
    inbound(client, command, {7,0,0}, 0x2a, {54}, 7);
    inbound(client, command, {7,1,0}, 0x2a, {22}, 7);
    for (int action = 2; action <= 8; ++action)
        inbound(client, command, fields({7,action,0}), 0x29, fields({7,action-2,0}), 7);
    inbound(client, command, {7,9,0}, -1, {}, 7);
}

void patch_1206(Client& client, const Tables& tables) {
    require(tables.backend(Registry::state, 26638) < 0 &&
            tables.backend(Registry::item, 1093) < 0 && tables.client(Registry::item, 1223) < 0 &&
            tables.backend(Registry::enchantment, 38) < 0 && tables.client(Registry::enchantment, 4) < 0,
            "exposed experimental content");
    // The 1.20.6 enchantments registry is static, with a different order.
    const auto creative = tables.client(Registry::serverbound, 55);
    inbound(client, creative, fields({0,36,1,834,1,0,9,2,13,3,22,2,1}),
            55, fields({0,36,1,933,1,0,13,5,2,33,3,40,2}));
    inbound(client, creative, fields({0,36,1,834,1,0,9,1,38,1,1}), -1);
    inbound(client, creative, fields({0,36,1,1093,0,0}), -1);
    for (int pattern = 1; pattern <= 16; ++pattern) {
        const int mapped = pattern < 4 ? pattern + 1 : pattern + 2;
        inbound(client, creative, fields({0,36,1,1,1,0,35,10,pattern,1}),
                55, fields({0,36,1,1,1,0,54,2,10,mapped}));
        auto expected = fields({1,1,1,0,35,10,pattern,1});
        expected.insert(expected.begin(), {0xff,0,0xff,0xff});
        require(convert(client, 0x5e, fields({1,1,1,0,54,10,mapped}), 0x15) == expected,
                "changed non-experimental trim");
    }
    for (int extra : {0,1,5,19})
        convert(client, 0x5e, fields({1,1,1,0,54,10,extra}), -1);
    // 1.20.6 has no rotation in Use Item. The pose must come from the server.
    auto use = fields({1,350});
    const auto use_id = tables.client(Registry::serverbound, 0x40);
    inbound(client, use_id, use, -1);
    for (auto data : {use, Bytes{0}, Bytes{2,0}, Bytes{1,0,1}}) {
        PacketView packet{use_id, data.data(), data.size()};
        std::string error;
        require(client.incoming(packet, error, 7, 90.f, -45.f) == (data == use),
                "legacy use item shape");
        if (data == use) {
            WriteBuffer expected;
            expected.raw() = use;
            expected.append_i32(std::bit_cast<std::int32_t>(90.f));
            expected.append_i32(std::bit_cast<std::int32_t>(-45.f));
            require(packet.id == 0x40 && Bytes(packet.payload, packet.payload + packet.length) == expected.raw(),
                    "legacy use item changed rotation");
        }
    }
    const auto modifier = [](int attribute, const std::string& name) {
        WriteBuffer packet;
        packet.raw() = fields({7,1,attribute});
        packet.append_i64(0);
        packet.append_u8(1);
        packet.append_string(name);
        packet.append_i64(0);
        packet.append_u8(0);
        return packet.raw();
    };
    auto attributes = convert(client, 0x81, modifier(10, "minecraft:creative_mode_entity_range"), 0x75);
    const Bytes uuid{0x98,0x49,0x1e,0xf6,0x97,0xb1,0x45,0x84,0xae,0x82,0x71,0xa8,0xcc,0x85,0xcf,0x73};
    require(attributes.size() == 37 && attributes[2] == 7 &&
            std::equal(uuid.begin(), uuid.end(), attributes.begin() + 12), "legacy modifier UUID");
    convert(client, 0x81, modifier(6, "minecraft:creative_mode_entity_range"), -1);
    convert(client, 0x81, modifier(10, "minecraft:unknown"), -1);
}

void patch_1204(Client& client, const Tables& tables) {
    require(!tables.format().known_packs() && !tables.format().item_components() &&
            tables.damageable(831) && !tables.damageable(1183), "bad 765 schema");
    // Exact stock NBT for a pristine pickaxe and regeneration stew.
    require(convert(client, 0x5e, fields({1,933,0,0}), 0x15) ==
            decode_hex("ff00ffff01bf06010a03000644616d6167650000000000"), "765 default Damage");
    require(convert(client, 0x5e, fields({1,1340,1,0,51,1,9,140}), 0x15) ==
            decode_hex("ff00ffff019f09010a090007656666656374730a000000010300086475726174696f6e0000008c"
                       "080002696400166d696e6563726166743a726567656e65726174696f6e0000"), "765 effects list");
    auto item = decode_hex("002401bf06010a03000644616d6167650000000000");
    inbound(client, 0x2f, item, 0x37, fields({0,36,1,933,0,0}));
    item[item.size() - 2] = 27;
    inbound(client, 0x2f, item, 0x37, fields({0,36,1,933,1,0,3,1,27}));
    item.pop_back();
    auto duplicate = decode_hex("03000644616d6167650000000000");
    item.insert(item.end(), duplicate.begin(), duplicate.end());
    inbound(client, 0x2f, item, -1);
    inbound(client, 0x2f, decode_hex("002401bf06010a03000644616d616765ffffffff00"), -1);
    inbound(client, 0x2f, decode_hex("002401bf06010a03000644616d61676500000000010001780100"), -1);
    inbound(client, 0x2f, decode_hex("00240101010a03000644616d6167650000000000"), -1);
    inbound(client, 0x2f, decode_hex("002401010000"), -1);
    convert(client, 0x5e, fields({1,933,0,1,3}), -1);
    convert(client, 0x5e, fields({1,933,2,0,3,1,3,2}), -1);
    convert(client, 0x5e, fields({1,1340,1,0,51,1,104,140}), -1);
    require(convert(client, 0x54, {8,0,1,'x',0}, 0x49) == Bytes{8,0,1,'x',0,0} &&
            convert(client, 0x54, {8,0,1,'x',1,1,77}, 0x49) == Bytes{8,0,1,'x',1,1,77,0},
            "765 Server Data secure chat flag");
    convert(client, 0x54, {8,0,1,'x',1,2,77}, -1);
    convert(client, 0x54, {8,0,1,'x',0,0}, -1);
    WriteBuffer reach;
    reach.raw() = {7,1,6};
    reach.append_i64(std::bit_cast<std::int64_t>(4.5));
    reach.append_u8(0);
    require(convert(client, 0x81, reach.raw(), 0x71) == Bytes{7,0}, "old interaction range");
    reach.raw()[3] = 0;
    convert(client, 0x81, reach.raw(), -1);
}

void json_1202(Client& client, const Tables& tables) {
    require(tables.format().json_components() && !tables.format().item_components() &&
            tables.damageable(794) && !tables.damageable(1144), "bad 764 schema");
    require(convert(client, 0x5e, fields({1,933,0,0}), 0x15) ==
            decode_hex("ff00ffff019a06010a03000644616d6167650000000000"), "764 default Damage");
    inbound(client, 0x2e, decode_hex("0024019a06010a03000644616d6167650000000700"),
            0x37, fields({0,36,1,933,1,0,3,1,7}));
    inbound(client, 0x2e, decode_hex("0024019a06010a03000644616d61676500000007010001780000"), -1);
    WriteBuffer want;
    want.append_string("{\"text\":\"x\"}");
    want.append_u8(0);
    want.append_u8(0);
    require(convert(client, 0x54, {8,0,1,'x',0}, 0x47) == want.raw(), "JSON Server Data");
    want.clear();
    want.append_string("{\"text\":\"A\\u0000\\n\\\"\\\\\xf0\x9f\x8c\x8d\"}");
    want.append_u8(1);
    require(convert(client, 0x77, decode_hex("08000c41c0800a225ceda0bcedbc8d01"), 0x67) == want.raw(),
            "escaped modified UTF-8");
    want.clear();
    want.append_string("{\"translate\":\"key\",\"with\":[{\"text\":\"arg\"}],\"bold\":true}");
    want.append_u8(0);
    require(convert(client, 0x77, decode_hex("0a0800097472616e736c61746500036b657909000477697468"
                                            "08000000010003617267010004626f6c64010000"), 0x67) == want.raw(),
            "translated styled component");
    for (const auto* bad : {"080003eda08000", "080003edb08000", "080002c18100", "0800010000",
                            "0a08000474657874000161080004746578740001620000",
                            "0a080007756e6b6e6f776e0001610000", "0a0000", "08000002"})
        convert(client, 0x77, decode_hex(bad), -1);
    convert(client, 0x7d, {0x41,0x20,0,0,0}, -1);
    convert(client, 0x7e, {1}, -1);
    convert(client, 0x26, {13,0,0,0,1}, -1);
    convert(client, 0x26, {14,0,0,0,0}, -1);
    require(convert(client, 0x26, {3,0,0,0,0}, 0x20) == Bytes{3,0,0,0,0}, "lost game mode event");
    WriteBuffer batch;
    packet_append(batch, 0x26, Bytes{13,0,0,0,0});
    packet_append(batch, 0x7d, Bytes{0x41,0xa0,0,0,0});
    packet_append(batch, 0x7e, Bytes{0});
    packet_append(batch, 0x08, Bytes(9, 0));
    auto size = batch.size();
    const auto* data = batch.data();
    std::string why;
    require(client.outgoing(data, size, why), "764 default tick state");
    Reader frames(data, size);
    PacketView frame;
    require(packet_next(frames, frame) == FrameStatus::ok && frame.id == 9 && frames.empty(),
            "764 dropped a block update while removing tick defaults");
}

// Values from three independent stock PLAY catalogues. Adjacent 1.19.x
// releases differ in just a few IDs, but not by a single constant offset.
struct PacketIds119 {
    int damage, data, light, section, combat_end, sign, advancements;
    int book, metadata, time, position, teleport, motion;
};
constexpr PacketIds119 ids119(int protocol) {
    switch (protocol) {
    case 755: case 756: return {0x1b,-1,0x25,0x3f,0x33,0x2f,0x62, 0x39,0x4d,0x58,0x38,0x61,0x4f};
    case 757: case 758: return {0x1b,-1,0x25,0x3f,0x33,0x2f,0x63, 0x39,0x4d,0x59,0x38,0x62,0x4f};
    case 759: return {0x18,0x3f,0x22,0x3d,0x31,0x2c,0x64, 0x37,0x4d,0x59,0x36,0x63,0x4f};
    case 760: return {0x1a,0x42,0x24,0x40,0x34,0x2e,0x67, 0x3a,0x50,0x5c,0x39,0x66,0x52};
    case 761: return {0x19,0x41,0x23,0x3f,0x32,0x2d,0x65, 0x39,0x4e,0x5a,0x38,0x64,0x50};
    default: return {};
    }
}

void before_damage_registry(Client& client, int protocol) {
    // 1.19–1.19.3 LivingEntity.handleEntityEvent and ClientboundAnimatePacket.
    const auto wire_ids = ids119(protocol);
    const int status_id = wire_ids.damage;
    const bool previews = protocol <= 760;
    for (auto [type, event] : {std::pair{0,2}, {6,36}, {17,57}, {31,37}, {42,44}, {43,33}, {49,2}}) {
        auto wire = fields({500,type,42,51,0});
        const auto expected = Bytes{0,0,1,244,static_cast<std::uint8_t>(event)};
        require(convert(client, 0x19, wire, status_id) == expected, "wrong damage event");
        wire.back() = 1;
        convert(client, 0x19, wire, -1);
        wire.insert(wire.end(), 24, 0);
        require(convert(client, 0x19, wire, status_id) == expected, "wrong positioned damage event");
        wire[wire.size()-24] = 0x7f;
        wire[wire.size()-23] = 0xf0;
        convert(client, 0x19, wire, -1);
    }
    convert(client, 0x19, fields({1,50,1,1,0}), -1);
    convert(client, 0x19, fields({1,0,1,1,2}), -1);
    for (const auto& status : {Bytes{0,0,0,7,2}, Bytes{0,0,0,8,2}, Bytes{0,0,0,7,3}}) {
        WriteBuffer source, expected;
        packet_append(source, 0x19, fields({7,6,0,0,0}));
        packet_append(source, 0x22, status);
        packet_append(source, 0x08, Bytes(9,0));
        packet_append(expected, status_id, Bytes{0,0,0,7,36});
        if (status[3] != 7 || status[4] != 2) packet_append(expected, status_id, status);
        packet_append(expected, protocol <= 758 ? 0x0c : 0x09, Bytes(9,0));
        const auto* input = source.data();
        auto length = source.size();
        std::string why;
        require(client.outgoing(input, length, why) && Bytes(input, input + length) == expected.raw(),
                "legacy hurt event duplicated or swallowed a neighbour");
    }
    require(convert(client, 0x29, {7,0x42,0xb4,0,0}, protocol <= 758 ? 6 : 3) == Bytes{7,1}, "missing old Hurt animation");
    convert(client, 0x29, {7,0x7f,0xc0,0,0}, -1);
    convert(client, 0x29, {7,0,0,0}, -1);
    const auto command = decode_hex("0200010106000474696d652b0000000000");
    const auto time_node = protocol <= 758 ? "0200010106000474696d650e6d696e6563726166743a74696d6500" :
                           previews ? "0200010106000474696d652a00" : "0200010106000474696d652800";
    require(convert(client, 0x10, command, protocol <= 758 ? 0x12 : previews ? 0x0f : 0x0e) ==
            decode_hex(time_node), "time argument");
    auto nonzero = command;
    nonzero[nonzero.size()-2] = 1;
    convert(client, 0x10, nonzero, -1);
    for (auto [png, encoded] : {std::pair{Bytes{}, ""}, {Bytes{77}, "TQ=="},
                               {Bytes{77,97}, "TWE="}, {Bytes{77,97,110}, "TWFu"},
                               {Bytes{77,97,110,255}, "TWFu/w=="}}) {
        WriteBuffer source, expected;
        source.raw() = {8,0,1,'x',static_cast<std::uint8_t>(!png.empty())};
        expected.append_u8(1);
        expected.append_string("{\"text\":\"x\"}");
        expected.append_u8(static_cast<std::uint8_t>(!png.empty()));
        if (!png.empty()) {
            source.append_varint(static_cast<int>(png.size()));
            source.append(png.data(), png.size());
            expected.append_string(std::string("data:image/png;base64,") + encoded);
        }
        expected.append_u8(0);
        if (protocol == 760) expected.append_u8(0);
        if (protocol <= 758) {
            WriteBuffer batch, want;
            packet_append(batch, 0x54, source.raw());
            packet_append(batch, 0x04, fields({77}));
            packet_append(batch, 0x08, Bytes(9,0));
            packet_append(want, 0x0c, Bytes(9,0));
            const auto* input = batch.data();
            auto length = batch.size();
            std::string error;
            require(client.outgoing(input, length, error) && Bytes(input, input + length) == want.raw(),
                    "unexpected server data, sequence, or lost block update on 1.18");
        } else require(convert(client, 0x54, source.raw(), wire_ids.data) == expected.raw(), "legacy icon");
    }
    convert(client, 0x54, {8,0,1,'x',1,2,77}, -1);
    convert(client, 0x54, {8,0,1,'x',0,0}, -1);
}

void initial_chat(Client& client) {
    for (const int overlay : {0,1}) {
        WriteBuffer expected;
        expected.append_string("{\"text\":\"U\"}");
        expected.append_varint(overlay + 1);
        require(convert(client, 0x77, fields({8,0,1,'U',overlay}), 0x5f) == expected.raw(), "1.19 system channel");
    }
    convert(client, 0x77, {8,0,1,'U',2}, -1);
    for (int channel = 1; channel <= 7; ++channel) {
        WriteBuffer source, expected;
        source.append_varint(90);
        source.raw().insert(source.raw().end(), 16, 5);
        source.raw().insert(source.raw().end(), {0,0});
        source.append_string("say \"a\\b\"\n");
        source.append_i64(1234);
        source.append_i64(5678);
        source.raw().insert(source.raw().end(), {0,1,8,0,1,'X',0});
        source.append_varint(channel);
        source.raw().insert(source.raw().end(), {8,0,1,'Y',0});
        if (channel != 1 && channel != 2 && channel != 5) {
            convert(client, 0x3f, source.raw(), -1);
            continue;
        }
        expected.append_string(R"({"text":"say \"a\\b\"\u000a"})");
        expected.append_u8(1);
        expected.append_string(R"({"text":"X"})");
        expected.append_varint(channel == 1 ? 0 : channel == 2 ? 6 : 3);
        expected.raw().insert(expected.raw().end(), 16, 5);
        expected.append_string(R"({"text":"Y"})");
        expected.append_u8(0);
        expected.append_i64(1234);
        expected.append_i64(5678);
        expected.append_varint(0);
        require(convert(client, 0x3f, source.raw(), 0x30) == expected.raw(), "1.19 ordered chat fields");
        for (std::size_t n = 0; n < source.size(); ++n)
            convert(client, 0x3f, Bytes(source.raw().begin(), source.raw().begin() + n), -1);
    }
}

void preview_chat_profile(Client& client, const Format& format) {
    const bool first = format.protocol == 759;
    // These are deliberately opaque test bytes. An offline login must not
    // treat profile-key material as an account identifier.
    for (auto [key, signature] : {std::pair{1,1}, {512,4096}, {513,1}, {1,4097}, {1,0}, {0,1}}) {
        WriteBuffer body, scratch;
        std::string why;
        body.append_string("User");
        body.append_u8(1);
        body.append_i64(42);
        for (int size : {key, signature}) {
            body.append_varint(size);
            body.raw().insert(body.raw().end(), static_cast<std::size_t>(size), 0x73);
        }
        if (!first) body.append_u8(0); // 1.19 has no UUID field
        PacketView login{0, body.data(), body.size()};
        const bool valid = 0 < key && key <= 512 && 0 < signature && signature <= 4096;
        require(optional_uuid_login(login, scratch, why, format) == valid, "bad profile-key bound");
        if (valid) require(scratch.raw() == Bytes{4,'U','s','e','r'}, "profile key reached the login");
        for (std::size_t size = 0; size < body.size(); ++size) {
            PacketView truncated{0, body.data(), size};
            require(!optional_uuid_login(truncated, scratch, why, format), "truncated profile accepted");
        }
    }
    for (int target : {7,8}) {
        const int source = target - (first ? 4 : 3);
        WriteBuffer message;
        message.append_string("list");
        message.append_i64(1024);
        message.append_i64(2048);
        // Empty signature, preview, last seen list and optional last receipt.
        const auto plain = join(message.raw(), Bytes(first ? 2 : 4,0));
        inbound(client, source, plain, target, join(message.raw(), Bytes(6,0)));
        for (std::size_t i = message.size(); i < plain.size(); ++i) {
            auto malformed = plain;
            malformed[i] = 1;
            inbound(client, source, malformed, -1);
        }
    }
    constexpr std::array channels{0,6,2,3,1,4,5};
    if (first) initial_chat(client);
    for (int channel = 1; !first && channel <= 7; ++channel) {
        WriteBuffer source, expected;
        source.append_varint(301); // outbound stream index
        expected.append_u8(0);
        for (auto* buffer : {&source, &expected}) {
            buffer->raw().insert(buffer->raw().end(), 16, 7);
            if (buffer == &source) buffer->append_varint(0);
            buffer->append_u8(0);
            buffer->append_string("hello");
            if (buffer == &expected) buffer->append_u8(0);
            buffer->append_i64(1024);
            buffer->append_i64(2048);
            buffer->raw().insert(buffer->raw().end(), {0,0,0});
        }
        source.append_varint(channel);
        source.raw().insert(source.raw().end(), {8,0,1,'U',0});
        expected.append_varint(channels[channel-1]);
        expected.append_string("{\"text\":\"U\"}");
        expected.append_u8(0);
        require(convert(client, 0x3f, source.raw(), 0x33) == expected.raw(), "1.19.2 chat channel");
        source.raw()[18] = 1;
        convert(client, 0x3f, source.raw(), -1);
    }
    const auto ids = join(Bytes{1}, Bytes(16, 10));
    const int info = first ? 0x34 : 0x37;
    for (auto [mask, action] : {std::pair{4,1}, {16,2}}) {
        auto value = join(ids, {3});
        require(convert(client, 0x44, join(fields({mask}), value), info) == join(fields({action}), value),
                "legacy game mode or latency");
        value.back() = 4;
        if (mask == 4) convert(client, 0x44, join(fields({mask}), value), -1);
    }
    require(convert(client, 0x43, ids, info) == join({4}, ids), "legacy list removal");
    auto listed = join(join({29}, ids), {1,'U',0,2,1,3});
    require(convert(client, 0x44, listed, info) == join(join({0}, ids), {1,'U',0,2,3,0,0}),
            "legacy profile with no display name or key");
    listed[listed.size()-2] = 0;
    convert(client, 0x44, listed, -1);
    convert(client, 0x44, {2,0}, -1);
    for (const int parser : {42,47}) {
        WriteBuffer source, expected;
        source.raw() = {2,0,1,1,6,0};
        source.append_string("arg");
        expected.raw() = source.raw();
        expected.raw()[4] = 22;
        source.append_varint(parser);
        if (parser == 47) source.append_string("minecraft:advancement");
        source.append_varint(0);
        expected.append_varint(parser == 47 ? 33 : 5);
        if (parser == 42) expected.append_varint(0);
        expected.append_string("minecraft:ask_server");
        expected.append_varint(0);
        require(convert(client, 0x10, source.raw(), 0x0f) == expected.raw(), "legacy command argument");
        if (parser == 47) {
            source.raw()[source.size()-2] = 'x';
            convert(client, 0x10, source.raw(), -1);
        }
    }
}

void before_sequences(Client& client) {
    inbound(client, 3, {5,'/','l','i','s','t'}, 6, {4,'l','i','s','t'});
    inbound(client, 3, {1,'/'}, -1);
    inbound(client, 3, {0}, -1);
    inbound(client, 0x2e, Bytes(23,0), 0x3f, Bytes(25,0));
    auto invalid = Bytes(23,0);
    invalid[9] = 6;
    inbound(client, 0x2e, invalid, -1);
    for (const auto action : {0,1,2,3,4,5,6,7}) {
        auto body = Bytes(10,0);
        body[0] = static_cast<std::uint8_t>(action);
        if (action == 7) inbound(client, 0x1a, body, -1);
        else inbound(client, 0x1a, body, 0x28, join(body, {0}));
    }
    for (const auto hand : {0,1,2}) {
        auto body = fields({hand});
        std::string why;
        PacketView request{0x2f,body.data(),body.size()};
        require(client.incoming(request, why, 7, 90.f, -45.f) == (hand != 2), "1.18 Use Item hand");
        if (hand != 2) require(request.id == 0x40 &&
                Bytes(request.payload, request.payload + request.length) == join(body, decode_hex("0042b40000c2340000")),
                "1.18 inferred sequence or rotation");
        body.push_back(0);
        request = {0x2f,body.data(),body.size()};
        require(!client.incoming(request, why, 7, 90.f, -45.f), "unexpected Use Item sequence on 1.18");
    }
    for (const int action : {0,1,2}) for (const bool accepted : {false,true}) {
        WriteBuffer batch, expected;
        append_break_result(batch, -1, -59, 2, 1, action, accepted);
        const auto body = join(decode_hex("ffffffc000002fc5"), fields({1, action, accepted ? 1 : 0}));
        packet_append(expected, 8, body);
        auto size = batch.size();
        const auto* data = batch.data();
        std::string why;
        require(client.outgoing(data, size, why) && Bytes(data, data + size) == expected.raw(),
                "1.18 break receipt position, state or verdict");
        for (std::size_t n = 0; n < body.size(); ++n)
            convert(client, kInternalBreakResult, Bytes(body.begin(), body.begin() + n), -1);
    }
    for (const auto& bad : {fields({1,3,0}),fields({1,0,2}),fields({8051,0,0}),fields({0,1,0,0})})
        convert(client, kInternalBreakResult, join(Bytes(8,0), bad), -1);
    convert(client, 4, {0,1}, -1);
    convert(client, 4, fields({-1}), -1);
}

void compare_frames(Client& client, const WriteBuffer& input, const WriteBuffer& expected, const char* why) {
    auto size = input.size();
    const auto* data = input.data();
    std::string failure;
    if (!client.outgoing(data, size, failure)) throw std::runtime_error(failure);
    require(size == expected.size() && std::equal(expected.raw().begin(), expected.raw().end(), data), why);
}

void check_villager(Client& client, int protocol, int metadata) {
    const auto wire = [&] (int index) { return index - (classic_protocol(protocol) ? 1 : 0); };
    const int flag = protocol <= 760 ? 7 : 8;
    const int data = protocol <= 760 ? 16 : protocol == 761 ? 17 : protocol >= 766 && protocol < 773 ? 19 : 18;
    const Bytes body{72, 16,8,1, 17,1,40, 18,18,6,14,5, 255};
    auto expected = fields({72,wire(16),flag,1,wire(17),1,40,wire(18),data,6,14,5});
    expected.push_back(255);
    require(convert(client, 0x61, body, metadata) == expected, "villager metadata, profession or level");
    for (auto bad : {Bytes{72,17,18,0,0,1,255}, Bytes{72,18,18,7,0,1,255},
                     Bytes{72,18,18,0,15,1,255}, Bytes{72,18,18,0,0,0,255},
                     Bytes{72,18,18,0,0,6,255}, Bytes{72,18,18,0,0,1}}) convert(client, 0x61, bad, -1);
}

void check_classic(const std::filesystem::path& directory, int protocol) {
    require(classic_protocol(protocol), "unsupported dedicated protocol");
    std::string error;
    auto tables = Tables::open(protocol, directory, error);
    if (!tables) throw std::runtime_error(error);
    Client client(tables);
    const bool early = protocol == 735 || protocol == 736;
    const auto book = convert(client, 0x4a, {1,0,1,0,1,1,0,0}, early ? 0x36 : 0x35);
    require(book == (early ? Bytes{1,1,0,1,0,0} : Bytes{1,1,0,1,0,1,1,0,0,0}),
            "1.16 recipe settings width");
    if (early) {
        inbound(client, 0x1e, {1,1,0,1,0,1,1,0,0}, kInternalClassicRecipeSettings, {1,0,1,0,1,1,0,0});
        inbound(client, 0x1e, {1,1,0,1,0,1,1,0,2}, -1);
        inbound(client, 0x1e, {1,1,0,1,0}, -1);
        inbound(client, 0x1e, {2,1,0,1,0,1,1,0,0}, -1);
        const auto delta = [&](int y) {
            WriteBuffer payload;
            // Chunk (-2, 3) with changes at x/z 13, 7 and absolute y edges.
            const auto section = (std::uint64_t(0x3ffffe) << 42) | (std::uint64_t(3) << 20) |
                                 static_cast<unsigned>(y & 0xfffff);
            payload.append_i64(std::bit_cast<std::int64_t>(section));
            payload.append_varint(2);
            payload.append_varlong(0x1d70);
            payload.append_varlong(0x0d7f);
            return payload.raw();
        };
        const auto header = decode_hex("fffffffe0000000302");
        require(convert(client, 0x52, delta(0), 0x0f) == join(header, decode_hex("d70001d70f00")) &&
                convert(client, 0x52, delta(15), 0x0f) == join(header, decode_hex("d7f001d7ff00")),
                "1.16 chunk-local change coordinates");
        convert(client, 0x52, delta(-1), -1);
        convert(client, 0x52, delta(16), -1);
    }
    check_villager(client, protocol, 0x44);
    check_merchant(tables);
    const auto publish = [&](int window, int revision) {
        require(convert(client, 0x14, join(fields({window,revision}), {0,9,0}), early ? 0x16 : 0x15) ==
                join(fields({window}), {0,9,0}), "1.16 slot snapshot");
    };
    const auto click = [&](int window, int action, int revision) {
        const Bytes request{static_cast<std::uint8_t>(window), 0,9,0,
                            static_cast<std::uint8_t>(action >> 8), static_cast<std::uint8_t>(action), 0,0};
        inbound(client, 9, request, 0x11, join(fields({window,revision}), {0,9,0,0,0,0}));
    };
    const auto confirm = [&](int window, int action, bool accepted) {
        WriteBuffer input, expected;
        client.confirm_classic_click(input, accepted);
        Bytes body{static_cast<std::uint8_t>(window), static_cast<std::uint8_t>(action >> 8),
                   static_cast<std::uint8_t>(action), static_cast<std::uint8_t>(accepted)};
        packet_append(expected, early ? 0x12 : 0x11, body);
        compare_frames(client, input, expected, "1.16 transaction reply");
        WriteBuffer duplicate;
        client.confirm_classic_click(duplicate, accepted);
        require(duplicate.empty(), "duplicate reply");
    };
    publish(0, 17);
    click(0, 65535, 17);
    confirm(0, 65535, true);
    publish(0, 18);
    click(0, 0, 18);
    confirm(0, 0, true);
    publish(5, 12);
    click(5, 9, 12);
    confirm(5, 9, true);
    publish(5, 13);
    click(5, 9, -1);
    confirm(5, 9, false);
    inbound(client, 7, {5,0,10,1}, -1);
    inbound(client, 7, {5,0,9,0}, -1);
    inbound(client, 7, {5,0,9,1}, kInternalContainerAck, {5,0,9,1});
    inbound(client, 7, {5,0,9,1}, -1);
    publish(5, 14);
    click(5, 10, 14);
    confirm(5, 10, true);
    inbound(client, 9, {5,0,9,0,0,11,7,0}, -1);
    inbound(client, 9, {5,0,9,0,0,11,0,1,1,1,10,0,0,0}, -1);
    const Bytes trailing{5,0,9,0,0,11,0,0,0};
    PacketView invalid{9, trailing.data(), trailing.size()};
    require(!client.incoming(invalid, error), "unexpected transaction trailer");
    require(convert(client, 0x4b, fields({2,97,200}), early ? 0x37 : 0x36) == fields({2,97,200}), "1.16 batched removal");
    require(convert(client, 0x0e, {0}, 0x4f) == Bytes{4}, "1.16 title clear");
    require(convert(client, 0x0e, {1}, 0x4f) == Bytes{5}, "1.16 title reset");
    convert(client, 0x0e, {2}, -1);
    require(convert(client, 0x41, {}, early ? 0x32 : 0x31) == Bytes{0}, "1.16 combat enter");
    require(convert(client, 0x40, {7}, early ? 0x32 : 0x31) == Bytes{1,7,255,255,255,255}, "1.16 combat end");
    require(convert(client, 0x59, {9}, 0x3d) == Bytes{4,9}, "1.16 border warning time");
    require(convert(client, 0x5a, {7}, 0x3d) == Bytes{5,7}, "1.16 border warning distance");
    require(convert(client, 0x61, {1,7,1,10,8,1,20,255}, 0x44) == Bytes{1,7,1,20,255},
            "1.16 frozen tick stripping");
    convert(client, 0x61, {1,7,8,1,255}, -1);
    convert(client, kInternalContainerAck, {128,0,0,0}, -1);
    convert(client, kInternalContainerAck, {0,0,0,2}, -1);
    convert(client, kInternalContainerAck, {0,0,0}, -1);
    std::cout << protocol << " dedicated transactions, grouped packets, metadata and guards OK\n";
}

void check_menu_117(Client& client) {
    // A 1.17 click has no stateId field. Bind each window to one committed
    // outbound state. Neither a short click nor a failed batch may replace it.
    const auto click = [&](int window, int revision) {
        const Bytes rest{0, 9, 0, 0, 0, 0};
        inbound(client, 8, join(fields({window}), rest), 0x11, join(fields({window, revision}), rest));
    };
    click(0, -1);
    WriteBuffer input, expected;
    packet_append(input, 0x12, fields({0, 17, 2, 0, 0, 1, 1, 0, 0}));
    packet_append(expected, 0x14, {0, 0, 2, 0, 0});
    packet_append(expected, 0x16, {255, 255, 255, 1, 1, 1, 0});
    packet_append(input, 0x14, fields({5, 32767, 0, 9, 0}));
    packet_append(expected, 0x16, {5, 0, 9, 0});
    packet_append(input, 0x4b, fields({2, 97, 200}));
    packet_append(expected, 0x3a, fields({97}));
    packet_append(expected, 0x3a, fields({200}));
    compare_frames(client, input, expected, "1.17 cursor or singleton removals");
    for (auto bad : {fields({5, 1, 2, 0}), fields({5, 32768, 1, 0, 0}), fields({5, -1, 1, 0, 0})})
        convert(client, 0x12, bad, -1);
    convert(client, 0x4b, {2, 97}, -1);
    convert(client, 0x14, {0, 6, 0, 1, 0, 1}, -1);
    click(6, -1);
    click(5, 32767);
    click(5, -1);
    click(0, 17);
    click(0, -1);
    require(convert(client, 0x14, {5, 1, 0, 0, 0}, 0x16) == Bytes{5, 0, 0, 0}, "1.17 single slot");
    inbound(client, 9, {5}, 0x12, {5});
    click(5, -1);
}

void check_chunk_117(Client& client, const Tables& tables) {
    require(tables.client(Registry::biome, 10) < 0 && tables.client(Registry::biome, 30) == 175 &&
            tables.client(Registry::biome, 40) == 1 && tables.client(Registry::biome, 62) == 3,
            "1.17 sparse biome IDs or historical names");
    // Negative chunk coords, both extreme sections occupied and sparse biome
    // indices through both a 1-bit palette and the 7-bit direct path.
    const auto source = [](unsigned count, int biome, int y, const Bytes& nbt) {
        WriteBuffer body, area;
        body.append_i32(-1);
        body.append_i32(2);
        body.append_varint(0);
        for (unsigned i = 0; i < count; ++i) {
            bool solid = i == 0 || i == count-1;
            area.append_u16(solid ? 4096 : 0);
            area.append_u8(0);
            area.append_varint(solid ? 1 : 0);
            if (i == 0) {
                for (int n : {1, 2, 30, 40}) area.append_varint(n);
                area.append_i64(std::bit_cast<std::int64_t>(0xaaaaaaaaaaaaaaaaULL));
            } else if (i == 1) {
                area.append_u8(7);
                for (unsigned cell = 0; cell < 64;) {
                    std::uint64_t packed = 0;
                    for (unsigned j = 0; j < 9 && cell < 64; ++j, ++cell)
                        packed |= (cell % 2 ? 1ULL * 40 : 1ULL * 30) << (7 * j);
                    area.append_i64(std::bit_cast<std::int64_t>(packed));
                }
            } else {
                area.append_u8(0);
                area.append_varint(biome);
            }
        }
        body.append_varint(static_cast<int>(area.size()));
        body.append(area.data(), area.size());
        body.append_varint(1);
        body.append_u8(0xf2);
        body.append_u16(static_cast<std::uint16_t>(y));
        body.append_varint(1);  // chest at (-1,y,34)
        body.append(nbt.data(), nbt.size());
        body.raw().insert(body.raw().end(), 6, 0);
        return body.raw();
    };
    for (int count : {16, 24}) {
        WriteBuffer input, expected, chunk;
        const int y = count == 16 ? 255 : -64;
        const auto raw = source(count, 62, y, {0});
        packet_append(input, 0x2c, raw);
        chunk.append_i32(-1);
        chunk.append_i32(2);
        chunk.append_varint(1);
        chunk.append_i64((1LL << (count-1)) | 1);
        chunk.append_i32(0x0a000000);
        chunk.append_varint(count * 64);
        for (int cell = 0; cell < count * 64; ++cell)
            chunk.append_varint(cell < 128 ? cell % 2 ? 1 : 175 : 3);
        chunk.append_varint(2 * (2048 + 7));
        for (int i = 0; i < 2; ++i) {
            chunk.append_u16(4096);
            for (int n : {4, 1, 1, 256}) chunk.append_varint(n);
            chunk.raw().insert(chunk.raw().end(), 2048, 0);
        }
        chunk.append_varint(1);
        auto tag = decode_hex("0a00000800026964000f6d696e6563726166743a636865737403000178ffffffff03000179");
        chunk.append(tag.data(), tag.size());
        chunk.append_i32(y);
        tag = decode_hex("0300017a0000002200");
        chunk.append(tag.data(), tag.size());
        packet_append(expected, 0x22, chunk.raw());
        packet_append(expected, 0x25, fields({-1,2,0,0,0,0,0,0,0}));
        compare_frames(client, input, expected, "1.17 chunk shape, named block entity or paired light");
        convert(client, 0x2c, source(count, 62, count == 16 ? -1 : 320, {0}), -1);
        convert(client, 0x2c, source(count, 10, y, {0}), -1);
        convert(client, 0x2c, source(count, 62, y, decode_hex("0a030001780000000000")), -1);
        convert(client, 0x2c, source(count, 62, y, decode_hex("0a080002696400047369676e00")), -1);
        convert(client, 0x2c, Bytes(raw.begin(), raw.end()-1), -1);
    }
    convert(client, 0x2c, source(17, 62, 0, {0}), -1);
    convert(client, 0x2c, source(25, 62, 0, {0}), -1);
}

void pre_config(Client& client, const Tables& tables) {
    if (!tables.format().menu_state()) check_menu_117(client);
    if (tables.format().split_chunk_light()) check_chunk_117(client, tables);
    const bool classic = tables.format().pre_1_19();
    if (classic) before_sequences(client);
    const bool earlier = tables.protocol() <= 762;
    const bool initial = tables.protocol() <= 761;
    const bool previews = tables.protocol() <= 760;
    const bool first = tables.protocol() == 759;
    const auto ids = ids119(tables.protocol());
    const int creative = classic ? 0x28 : first ? 0x2a : 0x2b;
    const int slot = classic ? 0x16 : previews ? 0x13 : initial ? 0x12 : 0x14;
    if (previews && !classic) preview_chat_profile(client, tables.format());
    if (initial) before_damage_registry(client, tables.protocol());
    require(!tables.format().configuration() && tables.format().named_nbt() &&
        tables.join_registry().size() == (tables.protocol() <= 756 ? 31161U : tables.protocol() == 757 ? 23591U : classic ? 23595U : first ? 26837U : previews ? 26831U : initial ? 28019U : earlier ? 32769U : 39164U),
            "embedded registry layout");
    WriteBuffer scratch;
    std::string why;
    for (int flag : {-1,0,1,2}) for (int size : {0,1,15,16,17}) {
        WriteBuffer start;
        start.append_string("OfflineUser");
        if (previews && !classic) start.append_u8(0); // no profile encryption key
        if (flag >= 0) start.append_u8(static_cast<std::uint8_t>(flag));
        start.raw().insert(start.raw().end(), static_cast<std::size_t>(size), 7);
        PacketView login{0,start.data(),start.size()};
        const bool accepted = (classic || first) ? flag == -1 && size == 0 :
                (flag == 0 && size == 0) || (flag == 1 && size == 16);
        require(optional_uuid_login(login, scratch, why, tables.format()) == accepted, "invalid Login Start profile ID");
        if (accepted) {
            auto expected = start.raw();
            if (!classic) expected.erase(expected.begin() + 12, expected.begin() + (tables.protocol() == 760 ? 14 : 13));
            require(login.length == expected.size() && std::equal(expected.begin(), expected.end(), login.payload),
                    "changed name or UUID");
        }
    }
    auto tool = decode_hex("ff00ffff019a06010a000003000644616d6167650000000000");
    auto damaged = decode_hex("0024019a06010a000003000644616d6167650000000700");
    if (earlier) tool[5] = damaged[3] = initial ? 0x81 : 0x96;
    if (previews) {
        tool[5] = damaged[3] = classic ? 0xcc : 0xf0;
        tool[6] = damaged[4] = 5;
    }
    if (!tables.format().menu_state()) tool.erase(tool.begin() + 1);
    require(convert(client, 0x5e, fields({1,933,0,0}), slot) == tool, "pre-CONFIG default Damage");
    inbound(client, creative, damaged, 0x37, fields({0,36,1,933,1,0,3,1,7}));
    inbound(client, creative, decode_hex("0024019a06010a03000644616d6167650000000700"), -1);
    inbound(client, creative, decode_hex("0024019a06010a000003000644616d61676500000007010001780000"), -1);
    auto stew = decode_hex("ff00ffff01f808010a0000090007456666656374730a0000000101000845666665637449640a"
                           "03000e4566666563744475726174696f6e0000008c0000");
    if (earlier) stew[5] = tables.protocol() <= 756 ? 0x89 : classic ? 0x8a : previews ? 0xb7 : initial ? 0xd9 : 0xf2;
    if (!tables.format().menu_state()) stew.erase(stew.begin() + 1);
    require(convert(client, 0x5e, fields({1,1340,1,0,51,1,9,140}), slot) == stew, "one-based stew effect");
    if (previews) {
        require(tables.backend(Registry::menu, 20) < 0 && tables.client(Registry::biome, 5) < 0,
                "enabled legacy smithing or cherry grove");
    } else if (earlier) {
        const int bamboo = initial ? 30 : 28;
        require(tables.backend(Registry::item, bamboo) < 0 && tables.backend(Registry::item, 1211) < 0 &&
                tables.backend(Registry::block, initial ? 20 : 18) < 0 && tables.backend(Registry::entity, initial ? 11 : 10) < 0 &&
                tables.backend(Registry::block_entity, 8) < 0 && tables.client(Registry::biome, 5) < 0 &&
                tables.backend(Registry::menu, 20) < 0 && (initial || tables.backend(Registry::menu, 21) < 0),
                "enabled a 1.19 experimental feature");
        inbound(client, 0x2b, fields({0,36,1,bamboo,1,0}), -1);
    }
    if (earlier) {
        require(convert(client, 0x2f, Bytes(8,0), initial ? ids.light : 0x27) == Bytes(9,0), "trustEdges flag missing");
        require(convert(client, 0x52, Bytes(9,0), initial ? ids.section : 0x43) == Bytes(10,0), "section update flag missing");
        require(convert(client, 0x40, {17}, initial ? ids.combat_end : 0x36) == Bytes{17,255,255,255,255}, "legacy combat end");
        require(convert(client, 0x3a, {0,0,0,0,0,0,0,0,1}, initial ? ids.sign : 0x31) == Bytes(8,0), "sign front");
        convert(client, 0x3a, Bytes(9,0), -1);
        const int edit = classic ? 0x2b : first ? 0x2d : 0x2e;
        inbound(client, edit, Bytes(12,0), 0x3b, {0,0,0,0,0,0,0,0,1,0,0,0,0});
        inbound(client, edit, {0,0,0,0,0,0,0,0,0,0,0,2,65}, -1);
    }
    auto spawn = entity_spawn(7, 155);
    spawn[spawn.size()-4] = 16;
    spawn[spawn.size()-3] = spawn[spawn.size()-2] = 32;
    auto old = Bytes(43, 0);
    old[0] = 7;
    std::fill_n(old.begin()+1, 16, static_cast<std::uint8_t>(2));
    old[41] = 32;
    old[42] = 16;
    require(convert(client, 1, spawn, classic ? 4 : initial ? 2 : 3) == old, "separate player spawn position or rotation");
    spawn[spawn.size()-2] = 22;
    convert(client, 1, spawn, -1);
    WriteBuffer batch;
    packet_append(batch, 0x0c, Bytes{});
    packet_append(batch, 0x08, Bytes(9, 0));
    packet_append(batch, 0x0b, Bytes{0});
    const auto* input = batch.data();
    auto size = batch.size();
    require(client.outgoing(input, size, why), "unbatching old terrain");
    Reader frames(input, size);
    PacketView frame;
    require(packet_next(frames, frame) == FrameStatus::ok && frame.id == (classic ? 12 : initial ? 9 : 10) && frame.length == 9 && frames.empty(),
            "dropped a packet in a batch");
    convert(client, 0x0c, {0}, -1);
    convert(client, 0x0b, {1,1}, -1);
    convert(client, 0x0b, {}, -1);
    // Two groups have one criterion in common. The legacy criteria map
    // must list each name just once and leave both groups intact.
    const Bytes groups{2,1,1,'a',2,1,'b',1,'a',0,0,0};
    Bytes original{0,1,1,'k',0,0};
    auto expected = original;
    expected.insert(expected.end(), {2,1,'a',1,'b'});
    expected.insert(expected.end(), groups.begin(), groups.end());
    if (earlier) expected.pop_back(); // no per-definition telemetry on 1.19.4
    original.insert(original.end(), groups.begin(), groups.end());
    original.push_back(1);
    require(convert(client, 0x80, original, initial ? ids.advancements : 0x69) == expected, "criteria projection");
    original.resize(12);
    convert(client, 0x80, original, -1);
}

void named_profile(Client& client, const Tables& tables, const char* recipes) {
    const bool embedded = tables.protocol() < 764;
    const bool json = tables.protocol() <= 764;
    const bool legacy = tables.protocol() <= 765;
    const bool experimental = tables.protocol() == 766;
    if (embedded) pre_config(client, tables);
    else if (json) json_1202(client, tables);
    else if (legacy) patch_1204(client, tables);
    const bool classic = tables.protocol() <= 762;
    const bool initial = tables.protocol() <= 761;
    const bool previews = tables.protocol() <= 760;
    const auto ids = ids119(tables.protocol());
    const bool old = tables.format().pre_1_19();
    const int count_states = old ? 20342 : previews ? 21448 : initial ? 23232 : classic ? 23725 : embedded ? 24135 : json ? 24276 : legacy ? 26644 : 26684;
    const int book = initial ? ids.book : embedded ? 0x3d : legacy ? 0x3f : 0x41;
    const int meta = initial ? ids.metadata : embedded ? 0x52 : json ? 0x54 : legacy ? 0x56 : 0x58;
    const int slot = old ? 0x16 : previews ? 0x13 : initial ? 0x12 : embedded ? 0x14 : 0x15;
    const int seen_recipe = old ? 0x1f : tables.protocol() == 759 ? 0x21 : embedded ? 0x22 : json ? 0x25 : legacy ? 0x26 : 0x29;
    if (experimental) patch_1206(client, tables);
    const int mapped = old ? 1000 : classic ? 1031 : legacy ? 1160 : experimental ? 1161 : 1276;
    int missing = 0;
    for (int i = 0; i < count_states; ++i) {
        const auto backend = tables.backend(Registry::state, i);
        if (backend < 0) ++missing;
        else require(tables.client(Registry::state, backend) == i, "state not reversible");
    }
    require(missing == (previews ? 0 : initial ? 1434 : classic ? 1927 : json ? 0 : legacy ? 2368 : experimental ? 2408 : 0),
            "unexpected state exclusions");
    require(tables.backend(Registry::state, count_states) < 0 && tables.client(Registry::state, 8051) < 0,
            "767 state bound");
    if (!tables.format().split_chunk_light()) old_biomes(tables);
    require(tables.recipe_display("minecraft:oak_planks") == 838 &&
            tables.recipe_name(838) == "minecraft:oak_planks" &&
            tables.recipe_display("minecraft:iron_chain") == -1 &&
            tables.recipe_display("minecraft:chain") >= 0 &&
            tables.recipe_name(770).empty(), "named recipe intersection");
    WriteBuffer key;
    key.append_string("minecraft:oak_planks");
    inbound(client, seen_recipe, key.raw(), 0x2e, fields({838}));
    auto placed = key.raw();
    placed.insert(placed.begin(), 7);
    placed.push_back(1);
    inbound(client, old ? 0x18 : tables.protocol() == 759 || tables.protocol() == 761 ? 0x1a : embedded ? 0x1b : json ? 0x1e : legacy ? 0x1f : 0x22,
            placed, 0x26, fields({7,838,1}));
    key.clear();
    key.append_string("minecraft:nonexistent");
    inbound(client, seen_recipe, key.raw(), -1);
    require(convert(client, 0x4a, {1,1,0,1,1,0,0,0}, book) == Bytes{1,1,1,0,1,1,0,0,0,0},
            "old settings must not clear the book");
    WriteBuffer removed;
    removed.raw() = {2,1,1,0,1,1,0,0,0,1};
    removed.append_string("minecraft:oak_planks");
    require(convert(client, 0x49, fields({2,838,770}), book) == removed.raw(), "named recipe removal");
    convert(client, 0x49, fields({2,838}), -1);
    convert(client, 0x4a, {2,0,0,0,0,0,0,0}, -1);
    require(convert(client, 0x5e, {0}, slot) == (tables.format().menu_state() ? Bytes{0xff,0,0xff,0xff,0} : Bytes{0xff,0xff,0xff,0}), "old cursor channel");
    require(convert(client, 0x6a, {4,0}, slot) == (tables.format().menu_state() ? Bytes{0xfe,0,0,4,0} : Bytes{0xfe,0,4,0}), "old inventory channel");
    convert(client, 0x6a, {41,0}, -1);
    Bytes time(17, 0);
    Bytes frozen(16, 0);
    std::fill(frozen.begin() + 8, frozen.end(), std::uint8_t{255});
    require(convert(client, 0x6f, time, initial ? ids.time : embedded ? 0x5e : json ? 0x60 : legacy ? 0x62 : 0x64) == frozen,
            "frozen zero");
    WriteBuffer pose;
    pose.append_varint(509);
    pose.raw().insert(pose.raw().end(), 56, 0);
    pose.append_i32(0xe3);
    auto old_pose = Bytes(32, 0);
    old_pose.insert(old_pose.end(), {3,253,3});
    if (initial) old_pose.push_back(0);
    require(convert(client, 0x46, pose.raw(), initial ? ids.position : embedded ? 0x3c : legacy ? 0x3e : 0x40) == old_pose,
            "pre-1.21.2 player pose");
    pose.raw()[26] = 1;
    convert(client, 0x46, pose.raw(), -1);
    WriteBuffer entity, batch;
    entity.append_varint(7);
    entity.raw().insert(entity.raw().end(), 24, 0);
    for (double speed : {1.0, 0.0, -1.0}) entity.append_i64(std::bit_cast<std::int64_t>(speed));
    entity.append_i32(std::bit_cast<std::int32_t>(90.0f));
    entity.append_i32(std::bit_cast<std::int32_t>(-90.0f));
    entity.append_u8(1);
    packet_append(batch, 0x23, entity.raw());
    packet_append(batch, 0x08, Bytes(9, 0));
    auto size = batch.size();
    const auto* bytes = batch.data();
    std::string why;
    require(client.outgoing(bytes, size, why), "767 split entity synchronization");
    Reader frames(bytes, size);
    PacketView frame;
    require(packet_next(frames, frame) == FrameStatus::ok &&
            frame.id == (initial ? ids.teleport : embedded ? 0x68 : json ? 0x6b : legacy ? 0x6d : 0x70) && frame.length == 28 &&
            frame.payload[0] == 7 && frame.payload[25] == 64 && frame.payload[26] == 192 && frame.payload[27] == 1,
            "767 entity teleport");
    require(packet_next(frames, frame) == FrameStatus::ok &&
            frame.id == (initial ? ids.motion : embedded ? 0x54 : json ? 0x56 : legacy ? 0x58 : 0x5a) &&
            Bytes(frame.payload, frame.payload + frame.length) == Bytes{7,31,64,0,0,224,192}, "767 entity velocity");
    require(packet_next(frames, frame) == FrameStatus::ok && frames.empty(), "lost trailing block update");
    const auto projectile = [&](int type) {
        const int packet = old && type == 155 ? 4 : (embedded && type == 155 ? 3 : 1) - static_cast<int>(initial);
        convert(client, 1, entity_spawn(53, type), packet);
    };
    const Bytes ground{53,10,8,1,255};
    const std::uint8_t boolean = previews ? 7 : 8;
    const Bytes wire_ground{53,10,boolean,1,255};
    const auto remove = tables.client(Registry::clientbound, 0x4b);
    projectile(6);
    require(convert(client, 0x61, {53,8,0,1,9,0,2,10,8,1,11,1,65,255}, meta) ==
            Bytes{53,8,0,1,9,0,2,10,1,65,255}, "767 arrow in-ground or colour metadata");
    convert(client, 0x61, {53,10,8,2,255}, -1);
    convert(client, 0x61, {53,10,1,0,255}, -1);
    projectile(123);
    require(convert(client, 0x61, ground, meta) == Bytes{53,255}, "767 spectral arrow in-ground");
    convert(client, 0x61, {53,11,1,4,255}, -1);
    projectile(135);
    require(convert(client, 0x61, {53,11,0,3,12,8,1,255}, meta) == Bytes{53,10,0,3,11,boolean,1,255},
            "767 trident metadata");
    convert(client, 0x4b, {1,53}, remove);
    require(convert(client, 0x61, ground, meta) == wire_ground, "removed projectile metadata persisted");
    projectile(6);
    projectile(155);
    require(convert(client, 0x61, ground, meta) == wire_ground, "reused id still interpreted as arrow");
    if (recipes) {
        std::ifstream file(recipes, std::ios::binary);
        require(file.good(), "missing recipe fixture");
        const Bytes data(std::istreambuf_iterator<char>(file), {});
        auto result = convert(client, 0x48, data, book);
        Reader input(result);
        std::uint8_t action{};
        std::int32_t count{};
        require(input.read_u8(action) == CodecError::none && action <= 1 && input.advance(8) &&
                input.read_varint(count) == CodecError::none && count == mapped, "old recipe display catalog");
    }
    std::cout << tables.protocol() << " states=" << count_states - missing << " names=" << mapped
              << " controls, slots and split packets ok\n";
}

void earlier(int protocol, const char* path, const char* recipes) {
    std::string error;
    const auto tables = Tables::open(protocol, path, error);
    if (!tables) throw std::runtime_error(error);
    Client client(tables);
    if (protocol <= 770) old_input(client, *tables);
    if (tables->format().named_recipes()) return named_profile(client, *tables, recipes);
    const bool before_garden = protocol == 768;
    const bool counted = protocol < 770;
    const int states = before_garden ? 27318 : counted ? 27866 : protocol == 770 ? 27914 : 27946;
    const int chain = before_garden ? 7003 : counted ? 7006 : 7016;
    const int star = before_garden ? 1152 : counted ? 1161 : protocol == 770 ? 1172 : 1190;
    const int creative = before_garden ? 52 : protocol <= 770 ? 54 : 55;
    for (int id = 0; id < states; ++id) {
        const int state = tables->backend(Registry::state, id);
        if (counted && id >= 2917 && id <= (before_garden ? 2925 : 2928)) {
            require(state < 0, "ambiguous creaking-heart mapping");
        } else require(state >= 0 && tables->client(Registry::state, state) == id, "changed 1.21.x state");
    }
    require(tables->backend(Registry::state, states) < 0 &&
            tables->client(Registry::item, 399) == (before_garden ? 369 : counted ? 371 : 378) &&
            tables->client(Registry::item, 400) < 0 &&
            tables->client(Registry::item, 1316) == (protocol < 772 ? -1 : 1256) &&
            tables->client(Registry::state, 8045) == chain && tables->client(Registry::state, 8051) < 0,
            "incorrect chain or patch-version mapping");
    inbound(client, creative, fields({0,36,1,star,0,0}),
            55, fields({0,36,1,1240,0,0}));
    inbound(client, protocol <= 770 ? 21 : 22, {0}, -1);  // debug request has no 774 equivalent
    if (counted) {
        inbound(client, 16, fields({1,3,0,0,0,2,1,0,54,6,star,0,0,0}), 17,
                fields({1,3,0,0,0,2,1,0,54,1,1240,6,0,0,0}));
        inbound(client, 16, fields({1,3,0,0,0,2,0,1,star,1,0,3,0}), -1);
        inbound(client, creative, fields({0,36,1,star,1,0,4,0}), -1);
        inbound(client, creative, fields({0,36,1,star,1,0,4,1}), 55, fields({0,36,1,1240,1,0,4,0}));
        require(convert(client, 94, fields({1,1340,1,0,51,1,9,140}), 90) ==
                fields({1,before_garden ? 1234 : 1244,1,0,42,1,9,140}), "suspicious stew patch");
        require(convert(client, 128, {0,0,0,0,1}, 123) == Bytes{0,0,0,0}, "advancement flag");
        convert(client, 128, {0,0,0,0,0,1}, -1);
        require(tables->backend(Registry::entity, before_garden ? 100 : 99) < 0, "ambiguous potion entity");
        if (before_garden) {
            old_biomes(*tables);
            require(tables->backend(Registry::entity, 30) < 0, "unmapped transient entity");
            convert(client, 94, fields({1,1240,1,0,54,11,1}), -1);
            inbound(client, creative, fields({0,36,1,star,1,0,45,11,1,1}), -1);
            require(convert(client, 131, fields({0,2,2,414,3,2,416,0,0,2,1,2,1}), 126) ==
                    fields({0,1,2,1,2,1}), "removed a representable stonecutter input");
            convert(client, 131, fields({0,1,2,414,3,1,416,0,0}), -1);
            convert(client, 131, fields({0,1,2,1,3,2,416,0,0}), -1);
        }
        WriteBuffer tagged;
        tagged.raw() = {0,1,0};
        tagged.append_string("minecraft:eggs");
        tagged.append_u8(4);
        tagged.append_string("minecraft:eggs");
        const int egg = before_garden ? 951 : 960;
        require(convert(client, 131, tagged.raw(), 126) == fields({0,1,2,egg,2,egg}),
                "named ingredient or egg slot display");
        tagged.raw().pop_back();
        convert(client, 131, tagged.raw(), -1);
        require(convert(client, 131, fields({0,1,2,1,5,0,0,2}), 126) ==
                fields({0,1,2,1,5,0,0,2,before_garden ? 1315 : 1325}),
                "coast template slot");
        convert(client, 131, fields({0,1,2,1,5,0,0,0}), -1);
        convert(client, 131, fields({0,1,2,1,5,0,0,19}), -1);
    }
    convert(client, 94, fields({1,400,0,0}), -1);
    convert(client, 94, fields({1,1296,0,0}), -1);
    WriteBuffer position, expected;
    position.append_string("minecraft:overworld");
    for (auto* out : {&position, &expected}) {
        out->append_i64(0x123456789LL);
        out->append_i32(0x42b40000);
    }
    position.append_i32(0x41200000);
    require(convert(client, 95, position.raw(), counted ? 91 : 90) == expected.raw(), "default spawn or yaw");
    position.raw().pop_back();
    convert(client, 95, position.raw(), -1);
    // LpVec3 encoded with exact unit axes [+1, 0, -1]. Vanilla casts
    // clamped speeds * 8000 to signed 16-bit values for the old packet.
    constexpr std::uint64_t packed = 1ULL | (32766ULL << 3) | (16383ULL << 18);
    WriteBuffer velocity;
    velocity.append_varint(2);
    velocity.append_u8(static_cast<std::uint8_t>(packed));
    velocity.append_u8(static_cast<std::uint8_t>(packed >> 8));
    velocity.append_i32(static_cast<int>(packed >> 16));
    require(convert(client, 99, velocity.raw(), counted ? 95 : 94) == Bytes{2,31,64,0,0,224,192}, "motion scaling");
    velocity.raw().pop_back();
    convert(client, 99, velocity.raw(), -1);
    WriteBuffer entity, old;
    for (auto* buf : {&entity, &old}) {
        buf->append_varint(12);
        buf->raw().insert(buf->raw().end(), 16, 7);
        buf->append_varint(buf == &entity ? 51 : before_garden ? 50 : 49);
        buf->raw().insert(buf->raw().end(), 24, 0);
        if (buf == &entity) buf->append_u8(0);
        buf->raw().insert(buf->raw().end(), {19, 29, 39});
        buf->append_varint(buf == &entity ? 8045 : chain);
        if (buf == &old) buf->raw().insert(buf->raw().end(), 6, 0);
    }
    require(convert(client, 1, entity.raw(), 1) == old.raw(), "falling block, rotation or velocity");
    const auto packed_chunk = [](int state, bool lengths = false) {
        WriteBuffer sections, packet;
        for (int i = 0; i < 16; ++i) {
            sections.append_u16(4096);
            if (!i) {
                sections.append_u8(15);
                if (lengths) sections.append_varint(1024);
                constexpr std::int64_t replicate = 1LL | (1LL << 15) | (1LL << 30) | (1LL << 45);
                for (int n = 0; n < 1024; ++n) sections.append_i64(state * replicate);
            } else {
                sections.append_u8(0);
                sections.append_varint(state);
                if (lengths) sections.append_varint(0);
            }
            sections.append_u8(0);
            sections.append_varint(0);
            if (lengths) sections.append_varint(0);
        }
        packet.append_i64(-8);
        if (lengths) packet.append_u8(10);
        packet.append_varint(0);
        packet.append_varint(static_cast<int>(sections.size()));
        packet.append(sections.data(), sections.size());
        packet.raw().insert(packet.raw().end(), 7, 0);
        return packet.raw();
    };
    require(convert(client, 44, packed_chunk(8045), counted ? 40 : 39) == packed_chunk(chain, counted),
            "old 15-bit packed palette");
    convert(client, 44, packed_chunk(8051), -1);
    if (counted) convert(client, 44, packed_chunk(3688), -1);
    std::cout << protocol << " states=" << states << " velocity=ok direct=ok bounds=ok";
    if (recipes) {
        std::ifstream file(recipes, std::ios::binary);
        require(file.good(), "missing recipe fixture");
        const Bytes data(std::istreambuf_iterator<char>(file), {});
        const auto result = convert(client, 72, data, counted ? 68 : 67);
        Reader payload(result);
        std::int32_t count{};
        require(payload.read_varint(count) == CodecError::none && count > 0 && count < 1443, "recipe filtering");
        std::cout << " displays=" << count;
    }
    std::cout << '\n';
}

void test(const char* path, const char* recipes, const char* output) {
    std::string why;
    auto tables = Tables::open(778, path, why);
    if (!tables) throw std::runtime_error(why);
    require(tables->protocol() == 778 && std::string(tables->core()) == "26.4", "wrong version");
    const std::array base{1505,157,1838,104,77,40,50,43,1166,29671,49,25,35,115,8,57,65,139,66};
    unsigned paired = 0, rejected = 0;
    for (unsigned k = 0; k < base.size(); ++k) {
        const auto registry = static_cast<Registry>(k);
        for (int n = 0; n < base[k]; ++n) {
            const int id = tables->client(registry, n);
            if (id < 0) {
                require(registry != Registry::item && registry != Registry::biome && registry != Registry::state &&
                        registry != Registry::block, "missing world or item mapping");
                ++rejected;
            } else {
                require(tables->backend(registry, id) == n, "registry round trip");
                ++paired;
            }
        }
        require(tables->client(registry, -1) == -1 && tables->client(registry, base[k]) == -1,
                "out of bounds client ID");
    }
    require(tables->backend(Registry::item, 1277) == -1 && tables->backend(Registry::entity, 33) == -1 &&
            tables->backend(Registry::block_entity, 48) == -1 && tables->backend(Registry::component, 42) == -1,
            "new-only ID invented a 774 value");

    Client client(tables);
    inbound(client, 57, fields({0,36,1,1416,1,1,6,4,8,0,1,65,11}), 55, fields({0,36,1,1240,1,1,6,4,8,0,1,65,11}));
    inbound(client, 57, fields({0,36,1,1277,0,0}), -1);
    inbound(client, 57, fields({0,36,1,1416,0,1,42}), -1);
    inbound(client, 57, fields({0,36,1,1416,0,2,6,6}), -1);
    inbound(client, 18, fields({1,16,0,0,0,2,1,0,0,1,1277,1,0,0,0}), -1);
    inbound(client, 1, {45}, 25, {45,1,0});
    inbound(client, 46, {}, 60, {0});
    inbound(client, 26, {45,0,0,0}, 25, {45,2,0,0,0,0,0,0,0,0,0,0,0,0,0,0});
    Bytes ack(33, 0);
    ack.front() = 7;
    inbound(client, 0, ack, 0, {7});
    ack[1] = 0x7f;
    ack[2] = 0xf0;  // infinite X
    inbound(client, 0, ack, -1);
    require(convert(client, 51, {6,4,0,0,0,0,0,1}, 55) == Bytes{6,1,4,0,0,0,0,0} &&
            convert(client, 52, {6,4,0,0,0,0,0,3,2,1}, 56) == Bytes{6,1,4,0,0,0,0,0,3,2} &&
            convert(client, 54, {6,255,128,0}, 58) == Bytes{6,0,255,128}, "wrong VecDelta.Linear flags");
    convert(client, 51, {6,4,0,0,0,0,0,2}, -1);
    convert(client, 52, {6,4,0,0,0,0,0,3,2}, -1);
    terrain(client, *tables);
    masks(client);
    if (recipes) {
        require(!std::filesystem::exists(output), "output already exists");
        std::ifstream file(recipes, std::ios::binary);
        require(file.good(), "missing recipe fixture");
        const Bytes data(std::istreambuf_iterator<char>(file), {});
        const Bytes result = convert(client, 72, data, 76);
        std::int32_t count{};
        Reader payload(result);
        require(payload.read_varint(count) == CodecError::none && count == 1458, "lost recipe displays");
        std::ofstream destination(output, std::ios::binary);
        destination.write(reinterpret_cast<const char*>(result.data()), static_cast<std::streamsize>(result.size()));
        destination.close();
        require(destination.good(), "failed to write converted payload");
        std::cout << "recipe displays=" << count << " bytes=" << result.size() << '\n';
    }
    std::cout << "778 tables roundtrip=" << paired << " unsupported=" << rejected
              << " PLAY=ok terrain=ok light=ok bounds=ok\n";
}
}  // namespace

int main(int argc, char** argv) {
    try {
        if ((argc == 3 || argc == 4) && std::string_view(argv[1]) == "--classic") {
            check_classic(argv[2], argc == 4 ? std::stoi(argv[3]) : 754);
            return 0;
        }
        if ((argc == 3 || argc == 4) && std::string_view(argv[1]) == "--end") {
            const auto first = argc == 4 ? std::stoi(argv[3]) : 764;
            require(first >= 755 && first <= 773, "unsupported first End profile");
            for (int p = first; p <= 778; ++p) {
                if (p != 774) check_end(p, std::filesystem::path(argv[2]) / ("native" + std::to_string(p) + "-tables"));
            }
            return 0;
        }
        if (argc == 4 && std::string_view(argv[1]) == "--charged") {
            charged(std::stoi(argv[2]), argv[3]);
            return 0;
        }
        if ((argc == 4 || argc == 5) && std::string_view(argv[1]) == "--profile") {
            const int protocol = std::stoi(argv[2]);
            require(protocol >= 755 && protocol <= 772, "expected an early direct profile");
            earlier(protocol, argv[3], argc == 5 ? argv[4] : nullptr);
            return 0;
        }
        if ((argc == 5 || argc == 6) && std::string_view(argv[1]) == "--fixed") {
            for (int i = 0; i < 3; ++i) earlier(770 + i, argv[i + 2], argc == 6 ? argv[5] : nullptr);
            return 0;
        }
        if ((argc == 4 || argc == 5) && std::string_view(argv[1]) == "--early") {
            earlier(771, argv[2], argc == 5 ? argv[4] : nullptr);
            earlier(772, argv[3], argc == 5 ? argv[4] : nullptr);
            return 0;
        }
        require(argc == 2 || argc == 4, "expected tables [774-book 778-output]");
        test(argv[1], argc == 4 ? argv[2] : nullptr, argc == 4 ? argv[3] : nullptr);
        return 0;
    } catch (const std::exception& error) {
        std::cerr << "protocol778_selftest: " << error.what() << '\n';
        return 1;
    }
}
