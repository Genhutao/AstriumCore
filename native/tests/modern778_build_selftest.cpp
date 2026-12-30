// Standalone C++20 check. Pass one new, dedicated scratch directory.
#include "modern778_build.h"
#include "preview_store.h"

#include <array>
#include <bit>
#include <cassert>
#include <cstdio>
#include <fstream>
#include <thread>

namespace {
using namespace mc::net;
using namespace mc::net::modern778;
namespace fs = std::filesystem;
using Result = BuildSession::Result;

std::int64_t pack(std::int32_t x, int y, std::int32_t z = 0) {
    return std::bit_cast<std::int64_t>(((std::uint64_t(x) & 0x3ffffffU) << 38U) |
                                      ((std::uint64_t(z) & 0x3ffffffU) << 12U) | (y & 4095U));
}

WriteBuffer terrain() {
    WriteBuffer data;
    for (int i = 0; i < 24; ++i) {
        data.append_u16(i == 4 ? 256 : 0);
        data.append_u16(0);
        if (i == 4) {
            data.append_u8(4);
            data.append_varint(2);
            data.append_varint(0);
            data.append_varint(9);
            for (int w = 0; w < 256; ++w) data.append_i64(w < 16 ? 0x1111111111111111LL : 0);
        } else {
            data.append_u8(0);
            data.append_varint(0);
        }
        data.append_u8(0);
        data.append_varint(42);
    }
    WriteBuffer body;
    body.append_i32(-1);
    body.append_i32(0);
    body.append_varint(0);
    body.append_varint(static_cast<std::int32_t>(data.size()));
    body.append(data.data(), data.size());
    WriteBuffer frame;
    packet_append(frame, 0x2f, body.raw());
    return frame;
}

WriteBuffer place(int x, int seq, int direction = 1) {
    WriteBuffer packet;
    packet.append_varint(0);
    packet.append_i64(pack(x, 0));
    packet.append_varint(direction);
    packet.append_i32(std::bit_cast<std::int32_t>(.5F));
    packet.append_i32(std::bit_cast<std::int32_t>(1.F));
    packet.append_i32(std::bit_cast<std::int32_t>(.5F));
    packet.append_u16(0);
    packet.append_varint(seq);
    return packet;
}

WriteBuffer dig(int x, int y, int seq) {
    WriteBuffer packet;
    packet.append_varint(0);
    packet.append_i64(pack(x, y));
    packet.append_u8(1);
    packet.append_varint(seq);
    return packet;
}

WriteBuffer slot(int item, int count, std::uint16_t index = 36) {
    WriteBuffer packet;
    packet.append_u16(index);
    packet.append_varint(count);
    if (count) {
        packet.append_varint(item);
        packet.append_u16(0);
    }
    return packet;
}

void check_block(Reader& reader, int x, int y, int state) {
    PacketView view;
    assert(packet_next(reader, view) == FrameStatus::ok && view.id == 9);
    Reader body(view.payload, view.length);
    std::int64_t point = 0;
    std::int32_t id = 0;
    assert(body.read_i64(point) == CodecError::none && point == pack(x, y));
    assert(body.read_varint(id) == CodecError::none && id == state && body.empty());
}

void check_ack(Reader& reader, int seq) {
    PacketView view;
    assert(packet_next(reader, view) == FrameStatus::ok && view.id == 5);
    assert(view.length == 1 && view.payload[0] == seq && reader.empty());
}

void check_hotbar(const WriteBuffer& bytes, int item, int count, bool spawn = false) {
    Reader reader(bytes.raw());
    PacketView view;
    if (spawn) {
        assert(packet_next(reader, view) == FrameStatus::ok && view.id == 0x6c);
        assert(view.length == 1 && !view.payload[0]);
    }
    assert(packet_next(reader, view) == FrameStatus::ok && view.id == 0x13 && reader.empty());
    assert(view.length == 53 && view.payload[2] == 46 &&
           view.payload[39] == count && view.payload[40] == item);
}

void send(BuildSession& player, int id, const WriteBuffer& packet, WriteBuffer& response,
          Result result = Result::handled, bool ready = true, BuildSession::Clock::time_point now = BuildSession::Clock::now()) {
    response.clear();
    assert(player.handle({id, packet.data(), packet.size()}, response, now, {-.5, 1, .5}, ready) == result);
}

using Contents = std::array<std::pair<int, int>, 46>;

void check_inventory(const WriteBuffer& bytes, const Contents& expected, bool spawn = false, int selected = -1) {
    Reader frames(bytes.raw());
    PacketView frame;
    if (spawn) assert(packet_next(frames, frame) == FrameStatus::ok && frame.id == 0x6c);
    assert(packet_next(frames, frame) == FrameStatus::ok && frame.id == 0x13);
    Reader body(frame.payload, frame.length);
    const auto number = [&] {
        int n{};
        assert(body.read_varint(n) == CodecError::none);
        return n;
    };
    assert(number() == 0 && number() > 0 && number() == 46);
    for (const auto& [item, count] : expected) {
        assert(number() == count);
        if (count) assert(number() == item && number() == 0 && number() == 0);
    }
    assert(number() == 0 && body.empty());
    if (selected >= 0) {
        assert(packet_next(frames, frame) == FrameStatus::ok && frame.id == 0x6c &&
               frame.length == 1 && *frame.payload == selected);
    }
    assert(frames.empty());
}

template<class Open>
void check_pick(const fs::path& path, Open open) {
    const auto room = open(path);
    assert(room);
    BuildSession author(*room, Uuid{7}, -1, 0), picker(*room, Uuid{8}, -1, 0);
    assert(author.join({-.5, 1, .5}) && picker.join({-.5, 1, .5}));
    WriteBuffer out, pick;
    send(author, 0x39, slot(7, 27), out);
    send(author, 0x42, place(-2, 1), out);
    pick.append_i64(pack(-2, 1));
    send(picker, 0x24, pick, out, Result::malformed);
    pick.append_u8(2);
    send(picker, 0x24, pick, out, Result::malformed);
    Contents expected{};
    expected[36] = {1, 64};
    pick.raw().back() = 1;
    send(picker, 0x24, pick, out);
    check_inventory(out, expected, false, 0);
    pick.raw().back() = 0;
    send(picker, 0x24, pick, out, Result::handled, false);
    check_inventory(out, expected, false, 0);
    auto now = BuildSession::Clock::now();
    const auto tick = [&] { return now += std::chrono::milliseconds{100}; };
    auto put = [&](std::uint16_t index, int item, int count) {
        send(picker, 0x39, slot(item, count, index), out, Result::handled, true, tick());
        expected[index] = {item, count};
        check_inventory(out, expected);
    };
    for (std::uint16_t index = 9; index <= 45; ++index) put(index, 2, index);
    send(picker, 0x24, pick, out, Result::handled, true, tick());
    check_inventory(out, expected, false, 0);  // a full inventory cannot lose a stack
    put(31, 0, 0);
    send(picker, 0x24, pick, out, Result::handled, true, tick());
    expected[31] = expected[36];
    expected[36] = {7, 1};
    check_inventory(out, expected, false, 0);
    put(36, 2, 36);
    put(33, 7, 33);
    send(picker, 0x24, pick, out, Result::handled, true, tick());
    std::swap(expected[33], expected[36]);
    check_inventory(out, expected, false, 0);  // reuse a full stack in the main inventory
}

template<class Open>
void check_sharing(const fs::path& path, Open open) {
    const auto file = path / "preview.dat";
    const auto contents = [&] {
        std::ifstream in(file, std::ios::binary);
        return std::string(std::istreambuf_iterator<char>(in), {});
    };
    std::string initial;
    Contents saved{};
    saved[36] = {1, 64};
    const Uuid player_id{51}, other{52};
    auto swap = dig(0, 0, 0);
    swap.raw()[0] = 8;  // 26.4 SWAP_ITEM_WITH_OFFHAND
    swap.raw()[9] = 0;
    WriteBuffer out;
    {
        auto room = open(path);
        assert(room);
        initial = contents();
        BuildSession player(*room, player_id, -1, 0);
        assert(player.join({-.5, 1, .5}));
        send(player, 0x39, slot(2, 29, 9), out, Result::handled, false);
        check_inventory(out, saved);
        for (const auto index : {0, 8, 46, 65535}) {
            send(player, 0x39, slot(4, 2, static_cast<std::uint16_t>(index)), out);
            check_inventory(out, saved);
        }
        for (const auto index : {9, 35, 44, 45}) {
            const int item = 2 + index % 6;
            send(player, 0x39, slot(item, index, static_cast<std::uint16_t>(index)), out);
            saved[static_cast<std::size_t>(index)] = {item, index};
            check_inventory(out, saved);
        }
        WriteBuffer select;
        select.append_u16(8);
        send(player, 0x36, select, out);
        for (const auto kind : {6, 7, 9}) {
            auto unrelated = swap;
            unrelated.raw()[0] = static_cast<std::uint8_t>(kind);
            send(player, 0x29, unrelated, out);
            assert(out.empty());  // release, cancel and stab cannot swap the hands
        }
        send(player, 0x29, swap, out, Result::handled, false);
        check_inventory(out, saved);
        send(player, 0x29, swap, out);
        std::swap(saved[44], saved[45]);
        check_inventory(out, saved);
        auto offhand = place(-2, 1);
        offhand.raw()[0] = 1;
        send(player, 0x42, offhand, out);
        Reader placed(out.raw());
        check_block(placed, -2, 1, saved[45].first);
        check_ack(placed, 1);
        send(player, 0x29, dig(-2, 1, 2), out);
        std::ofstream(path / "preview.pending") << "busy";
        const auto before = contents();
        send(player, 0x29, swap, out, Result::save_failed);
        assert(out.empty() && contents() == before);
    }
    {
        auto room = open(path);
        assert(room);
        BuildSession original(*room, player_id, -1, 0), stranger(*room, other, -1, 0);
        assert(original.join({-.5, 1, .5}) && stranger.join({-.5, 1, .5}));
        out.clear();
        stranger.spawn(out);
        check_hotbar(out, 1, 64, true);
        out.clear();
        original.spawn(out);
        check_inventory(out, saved, true);
        for (const auto index : {9, 35, 44, 45}) {
            send(original, 0x39, slot(0, 0, static_cast<std::uint16_t>(index)), out);
            saved[static_cast<std::size_t>(index)] = {};
            check_inventory(out, saved);
        }
        assert(contents() == initial);
    }
}

using ChestMenu = std::array<int, 64>;  // 63 stone counts, then the cursor

ChestMenu chest_menu(const WriteBuffer& bytes, Release release, int state, bool opened = false) {
    Reader frames(bytes.raw());
    PacketView frame;
    if (opened) {
        assert(packet_next(frames, frame) == FrameStatus::ok && frame.id == clientbound_play(release, 0x3d));
        assert(frame.length >= 5 && frame.payload[0] == 1 && frame.payload[1] == 2 && frame.payload[2] == 8);
    }
    assert(packet_next(frames, frame) == FrameStatus::ok && frame.id == clientbound_play(release, 0x13) && frames.empty());
    Reader body(frame.payload, frame.length);
    const auto value = [&] {
        int n = 0;
        assert(body.read_varint(n) == CodecError::none);
        return n;
    };
    assert(value() == 1 && value() == state && value() == 63);
    ChestMenu slots{};
    for (auto& count : slots) {
        count = value();
        if (count) assert(value() == 1 && value() == 0 && value() == 0);
    }
    assert(body.empty());
    return slots;
}

WriteBuffer click(int state, std::uint16_t cell, int mode, std::uint8_t button = 0,
                  int cursor = 0, bool forged = false) {
    WriteBuffer packet;
    packet.append_u8(1);
    packet.append_varint(state);
    packet.append_u16(cell);
    packet.append_u8(button);
    packet.append_varint(mode);
    packet.append_u8(forged ? 1 : 0);
    if (forged) {
        packet.append_u16(cell);
        packet.append_u8(1);
        packet.append_varint(7);
        packet.append_varint(63);
        packet.append_u16(0);
    }
    packet.append_u8(cursor ? 1 : 0);
    if (cursor) {
        packet.append_varint(1);
        packet.append_varint(cursor);
        packet.append_u16(0);
    }
    return packet;
}

template<class Open>
void check_legacy_chest(const fs::path& dir, Open open) {
    using Client = preview::BuildSession;
    const auto room = open(dir);
    assert(room);
    const auto saved = [&] {
        std::ifstream file(dir / "preview.dat", std::ios::binary);
        return std::string(std::istreambuf_iterator<char>(file), {});
    };
    const auto pristine = saved();
    const auto now = Client::Clock::now();
    const preview::BuildPlayer a{21}, b{22};
    const preview::BuildPosition spawn{-.5, 1, .5};
    for (int i = 0; i < 12; ++i) {
        Client first(*room, a, 340, -1, 0, 1), second(*room, b, 778, -1, 0, 1);
        assert(first.join(spawn) && second.join(spawn));
        bool one{}, two{};
        WriteBuffer left, right;
        std::thread older([&] { one = first.open_chest(left, now); });
        std::thread modern([&] { two = second.open_chest(right, now); });
        older.join();
        modern.join();
        assert(one != two && one == (left.size() > 0) && two == (right.size() > 0));
    }  // Passive close must relinquish both the seat and any open window.

    WriteBuffer out;
    const auto submit = [&](Client& user, int id, const WriteBuffer& data) {
        out.clear();
        assert(user.handle({id, data.data(), data.size()}, out, now, spawn, true) == Result::handled);
    };
    const auto frame = [](Reader& input, int id) {
        PacketView packet;
        assert(packet_next(input, packet) == FrameStatus::ok && packet.id == id);
        return Reader(packet.payload, packet.length);
    };
    const auto old_swap = [&](Client& user, std::uint16_t number, bool accepted, bool forged = false) {
        WriteBuffer packet;
        packet.append_u8(1);
        packet.append_u16(0);
        packet.append_u8(0);
        packet.append_u16(number);
        packet.append_u8(2);
        preview::write_stack(packet, 340, forged ? preview::Stack{7, 50} : preview::Stack{});
        submit(user, 0x07, packet);
        Reader stream(out.raw());
        auto ack = frame(stream, 0x11);
        std::uint8_t window{}, valid{};
        std::uint16_t serial{};
        assert(ack.read_u8(window) == CodecError::none && window == 1);
        assert(ack.read_u16(serial) == CodecError::none && serial == number);
        assert(ack.read_u8(valid) == CodecError::none && valid == unsigned(accepted) && ack.empty());
        frame(stream, 0x14);
        frame(stream, 0x16);
        assert(stream.empty());
    };
    std::string deposited;
    {
        Client old(*room, a, 340, -1, 0, 1), waiting(*room, b, 775, -1, 0, 1);
        assert(old.join(spawn) && waiting.join(spawn));
        assert(old.open_chest(out, now) && !waiting.open_chest(out, now));
        old_swap(old, 1, false, true);  // wrong return stack
        old_swap(old, 2, false);        // has not acknowledged the first denial
        WriteBuffer reply;
        reply.append_u8(1);
        reply.append_u16(1);
        reply.append_u8(1);
        submit(old, 0x05, reply);
        old_swap(old, 3, false);  // older acknowledgement cannot unblock a pipelined click
        assert(saved() == pristine);
        reply.raw()[2] = 3;
        submit(old, 0x05, reply);
        old_swap(old, 4, true);
        deposited = saved();
        assert(deposited != pristine && old.hands()[0].count == 0);
        old_swap(old, 4, false);  // replaying the swap must not take the stack back
        assert(saved() == deposited && old.hands()[0].count == 0);
    }
    {
        Client transitional(*room, a, 755, -1, 0, 1), waiting(*room, b, 756, -1, 0, 1);
        assert(transitional.join(spawn) && waiting.join(spawn));
        assert(transitional.open_chest(out, now) && !waiting.open_chest(out, now));
        WriteBuffer packet;
        packet.append_u8(1);
        packet.append_u16(0);
        packet.append_u8(0);
        packet.append_u8(2);
        packet.append_u16(0);
        submit(transitional, 0x08, packet);  // no state ID and no predictions
        assert(saved() == deposited);
        packet.raw().resize(5);
        packet.append_u8(2);
        packet.append_u16(0);
        preview::write_stack(packet, 755, {});
        packet.append_u16(54);
        preview::write_stack(packet, 755, {1, 64});
        preview::write_stack(packet, 755, {});
        submit(transitional, 0x08, packet);
        assert(saved() == pristine && transitional.hands()[0].count == 64);
        submit(transitional, 0x08, packet);
        assert(saved() == pristine && transitional.hands()[0].count == 64);
        WriteBuffer close;
        close.append_u8(1);
        submit(transitional, 0x09, close);
        assert(waiting.open_chest(out, now));
    }
    {
        Client idle(*room, a, 340, -1, 0, 1), waiting(*room, b, 778, -1, 0, 1);
        assert(idle.join(spawn) && waiting.join(spawn));
        assert(idle.open_chest(out, now - std::chrono::seconds{61}));
        assert(!waiting.open_chest(out, now));
        out.clear();
        idle.sync(out);
        Reader stream(out.raw());
        frame(stream, 0x12);
        frame(stream, 0x14);
        frame(stream, 0x16);
        assert(stream.empty() && waiting.open_chest(out, now) && saved() == pristine);
    }
}

template<class Open>
void check_chest(const fs::path& dir, Open open) {
    const auto committed = [&] {
        std::ifstream in(dir / "preview.dat", std::ios::binary);
        return std::string(std::istreambuf_iterator<char>(in), {});
    };
    const Uuid a{11}, b{12};
    const auto old = Release::v263, current = Release::v264;
    const auto enter = [&](BuildSession& session, Release version, ChestMenu expected) {
        WriteBuffer out;
        assert(session.join({-.5, 1, .5}));
        assert(session.open_chest(out, BuildSession::Clock::now()));
        assert(chest_menu(out, version, 1, true) == expected);
    };
    std::string empty, deposited;
    WriteBuffer out, peer;
    ChestMenu initial{}, stored{};
    initial[54] = stored[0] = 64;
    {
        const auto room = open(dir);
        assert(room);
        empty = committed();
        BuildSession first(*room, a, -1, 0, current), second(*room, b, -1, 0, old);
        enter(first, current, initial);
        enter(second, old, initial);
        send(first, 0x12, click(1, 0, 2), out);
        assert(chest_menu(out, current, 2) == stored);
        deposited = committed();
        assert(deposited != empty);
        auto observed = stored;
        observed[54] = 64;
        // Correct wire state, but this viewer has not seen the first deposit.
        send(second, 0x12, click(1, 0, 2, 1), peer);
        assert(chest_menu(peer, old, 2) == observed && committed() == deposited);
        send(second, 0x12, click(2, 0, 0, 1, 32), peer);
        auto selected = observed;
        selected[0] = selected[63] = 32;
        assert(chest_menu(peer, old, 3) == selected && committed() == deposited);
        // Another player withdraws and deposits an identical stack. A stale
        // selection must still fail despite the byte-identical saved contents.
        send(first, 0x12, click(2, 0, 2), out);
        assert(chest_menu(out, current, 3) == initial && committed() == empty);
        send(first, 0x12, click(3, 0, 2), out);
        assert(chest_menu(out, current, 4) == stored && committed() == deposited);
        send(second, 0x12, click(3, 55, 0), peer);
        assert(chest_menu(peer, old, 4) == observed && committed() == deposited);
        std::thread concurrent([&] { send(second, 0x12, click(4, 0, 1), peer); });
        send(first, 0x12, click(4, 0, 1), out);
        concurrent.join();
        auto left = chest_menu(out, current, 5), right = chest_menu(peer, old, 5);
        assert(!left[0] && !right[0] && !left[54] && right[54] == 64);
        assert(left[62] + right[62] == 64);
        auto& winner = left[62] ? first : second;
        const auto version = left[62] ? current : old;
        send(winner, 0x12, click(5, 62, 1), out);
        assert(chest_menu(out, version, 6)[0] == 64 && committed() == deposited);
        send(winner, 0x12, click(6, 0, 0, 0, 64), out);
        assert(chest_menu(out, version, 7)[63] == 64 && committed() == deposited);
        // Drop both sockets with an outstanding local selection.
    }
    {
        const auto room = open(dir);
        assert(room && committed() == deposited);
        BuildSession first(*room, a, -1, 0, old);
        enter(first, old, stored);
        send(first, 0x12, click(1, 0, 2, 0, 0, true), out);
        assert(chest_menu(out, old, 2) == stored && committed() == deposited);
        send(first, 0x12, click(1, 0, 2), out);
        assert(chest_menu(out, old, 3) == stored && committed() == deposited);
        assert(fs::create_directory(dir / "preview.pending"));
        send(first, 0x12, click(3, 0, 2), out, Result::save_failed);
        assert(out.empty() && committed() == deposited);
        assert(fs::remove(dir / "preview.pending"));
    }
    {
        const auto room = open(dir);
        assert(room);
        BuildSession first(*room, a, -1, 0, current);
        enter(first, current, stored);
        send(first, 0x12, click(1, 0, 2), out);
        assert(chest_menu(out, current, 2) == initial && committed() == empty);
    }
}

void check(const fs::path& root) {
    const auto world = root / "world", registry = root / "registry", dir = root / "room";
    assert(fs::create_directory(root) && fs::create_directory(world) && fs::create_directory(registry));
    const std::array inputs{world, registry};
    const auto base = terrain();
    const std::array frames{TerrainFrame(base.raw())};
    std::string why;
    const auto open = [&](const fs::path& path, std::int64_t seed = 7) {
        return open_build_room(path, inputs, seed, frames, why);
    };
    assert(!open(world) && !open(world / "test") && !open(registry / "test"));
    check_sharing(root / "items", open);
    check_chest(root / "chest", open);
    check_legacy_chest(root / "older-chest", open);
    check_pick(root / "pick", open);
    assert(fs::is_empty(world) && fs::is_empty(registry));
    const auto junk = root / "other";
    assert(fs::create_directory(junk));
    std::ofstream(junk / "untouched") << "user";
    assert(!open(junk) && fs::file_size(junk / "untouched") == 4 && !fs::exists(junk / "preview.lock"));
    const std::array invalid{frames[0].first(12)};
    assert(!open_build_room(dir, inputs, 7, invalid, why) && !fs::exists(dir));
    const Uuid a{1}, b{2};
    WriteBuffer out;
    {
        const auto room = open(dir);
        assert(room && !open(dir));
        BuildSession player(*room, a, -1, 0), observer(*room, b, -1, 0);
        const Position start{-.5, 1, .5};
        assert(player.join(start) && observer.join(start));
        BuildSession conflict(*room, a, -1, 0);
        assert(!conflict.join(start));
        {
            BuildSession third(*room, Uuid{3}, -1, 0), fourth(*room, Uuid{4}, -1, 0),
                         full(*room, Uuid{5}, -1, 0);
            assert(third.join(start) && fourth.join(start) && !full.join(start));
        }
        BuildSession reused(*room, Uuid{3}, -1, 0);
        assert(reused.join(start));
        player.spawn(out);
        check_hotbar(out, 1, 64, true);
        send(player, 0x39, slot(7, 27), out);
        check_hotbar(out, 7, 27);
        send(player, 0x39, slot(8, 7), out);
        check_hotbar(out, 7, 27);
        send(player, 0x42, place(-2, 1), out, Result::handled, false);
        Reader waiting(out.raw());
        check_block(waiting, -2, 1, 0);
        check_block(waiting, -2, 0, 9);
        check_ack(waiting, 1);
        send(player, 0x42, place(-2, 2), out);
        Reader placed(out.raw());
        check_block(placed, -2, 1, 7);
        check_ack(placed, 2);
        out.clear();
        observer.sync(out);
        Reader seen(out.raw());
        check_block(seen, -2, 1, 7);
        assert(seen.empty());
        out.clear();
        observer.sync(out);
        assert(out.empty());
        observer.shift(0, 0);
        observer.sync(out);
        assert(out.empty());  // still visible, no redundant update on overlap
        observer.shift(2, 0);
        observer.shift(0, 0);
        observer.sync(out);
        Reader cycled(out.raw());
        check_block(cycled, -2, 1, 7);
        assert(cycled.empty());  // left and returned before the intermediate ACK
        out.clear();
        observer.shift(2, 0);
        observer.sync(out);
        assert(out.empty());
        observer.shift(-1, 0);
        observer.sync(out);
        Reader again(out.raw());
        check_block(again, -2, 1, 7);
        assert(again.empty());
        send(player, 0x29, dig(-2, 1, 2), out);  // duplicate sequence
        Reader duplicate(out.raw());
        check_block(duplicate, -2, 1, 7);
        check_ack(duplicate, 2);
        send(player, 0x29, dig(-2, 0, 3), out);  // base is protected
        Reader base_check(out.raw());
        check_block(base_check, -2, 0, 9);
        check_ack(base_check, 3);
        send(player, 0x42, place(-12, 4), out);
        Reader far(out.raw());
        check_block(far, -12, 1, 0);
        check_block(far, -12, 0, 9);
        check_ack(far, 4);
        send(player, 0x42, place(-1, 5), out);  // intersects player
        Reader occupied(out.raw());
        check_block(occupied, -1, 1, 0);
        check_block(occupied, -1, 0, 9);
        check_ack(occupied, 5);
        send(player, 0x42, place(-2, 6, 7), out, Result::malformed);
        observer.move({-2.5, 1, .5});
        send(player, 0x42, place(-3, 6), out);
        Reader standing(out.raw());
        check_block(standing, -3, 1, 0);
        check_block(standing, -3, 0, 9);
        check_ack(standing, 6);
        // Fail the exclusive scratch create. Neither memory nor disk may advance.
        std::ofstream(dir / "preview.pending") << "unfinished";
        send(player, 0x29, dig(-2, 1, 7), out, Result::save_failed);
        observer.sync(out);
        assert(out.empty());
    }
    assert(!open(dir, 8));  // Fingerprint mismatch, including the seed
    {
        auto room = open(dir);
        assert(room && !fs::exists(dir / "preview.pending"));
        BuildSession first(*room, a, -1, 0), second(*room, b, -1, 0);
        assert(first.join({-.5, 1, .5}) && second.join({-.5, 1, .5}));
        out.clear();
        first.spawn(out);
        check_hotbar(out, 7, 27, true);
        out.clear();
        second.spawn(out);
        check_hotbar(out, 1, 64, true);
        out.clear();
        first.sync(out);
        Reader persisted(out.raw());
        check_block(persisted, -2, 1, 7);
        assert(persisted.empty());
        send(second, 0x29, dig(-2, 1, 1), out);
        Reader removed(out.raw());
        check_block(removed, -2, 1, 0);
        check_ack(removed, 1);
        out.clear();
        first.sync(out);
        Reader erased(out.raw());
        check_block(erased, -2, 1, 0);
        assert(erased.empty());
        WriteBuffer peer_out;
        std::thread t([&] { send(second, 0x42, place(-2, 2), peer_out); });
        send(first, 0x42, place(-2, 2), out);
        t.join();
        // Both writers see the same winner. The loser cannot replace it.
        Reader left(out.raw()), right(peer_out.raw());
        const int winner = out.raw().size() < peer_out.raw().size() ? 7 : 1;
        check_block(left, -2, 1, winner);
        check_block(right, -2, 1, winner);
        check_block(winner == 7 ? right : left, -2, 0, 9);
        check_ack(left, 2);
        check_ack(right, 2);
    }
    {
        auto room = open(dir);
        assert(room);
        BuildSession player(*room, b, -1, 0);
        send(player, 0x29, dig(-2, 1, 1), out);
    }
    {
        auto room = open(dir);
        assert(room);
        BuildSession player(*room, b, -1, 0);
        out.clear();
        player.sync(out);
        assert(out.empty());
    }
    std::fstream bad(dir / "preview.dat", std::ios::binary | std::ios::in | std::ios::out);
    bad.seekp(40);
    bad.put('X');
    bad.close();
    assert(!open(dir) && fs::is_empty(world) && fs::is_empty(registry));
}
}  // namespace

int main(int argc, char** argv) {
    if (argc != 2) return 2;
    check(argv[1]);
    std::puts("PASS 778 build: isolated storage, authoritative states, bounds, atomicity, races, recovery");
}
