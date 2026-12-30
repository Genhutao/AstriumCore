#include "legacy340.h"
#include "legacy_preview_cache.h"
#include "legacy_preview_schedule.h"

#include <algorithm>
#include <array>
#include <bit>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <iterator>
#include <limits>
#include <string>
#include <vector>

using mc::net::CodecError;
using mc::net::FrameStatus;
using mc::net::PacketView;
using mc::net::Reader;
using mc::net::WriteBuffer;
namespace v340 = mc::net::legacy340;

namespace {

std::filesystem::path fixtures;
constexpr std::int64_t kKeepalive = -0x0123456789ABCDEF9LL;
constexpr std::array<std::uint8_t, 3> kPlugin{0xFF, 0, 0x2A};

void check(bool condition, const std::string& message) {
    if (!condition) {
        std::cerr << message << '\n';
        std::exit(1);
    }
}

std::vector<std::uint8_t> load(const std::string& name) {
    std::ifstream file(fixtures / (name + ".bin"), std::ios::binary);
    check(file.is_open(), "open official fixture " + name);
    return {std::istreambuf_iterator<char>(file), std::istreambuf_iterator<char>()};
}

PacketView packet(const std::vector<std::uint8_t>& frame) {
    Reader reader(frame);
    PacketView view;
    check(mc::net::packet_next(reader, view) == FrameStatus::ok && reader.empty(),
          "read complete packet frame");
    return view;
}

void matches(const WriteBuffer& out, const std::string& name) {
    const auto reference = load(name);
    const auto [actual, expected] = std::mismatch(out.raw().begin(), out.raw().end(),
                                                  reference.begin(), reference.end());
    if (actual != out.raw().end() || expected != reference.end()) {
        const auto first_difference = actual - out.raw().begin();
        std::cerr << name << " differs from Mojang packet at byte " << first_difference
                  << " (native " << out.size() << " bytes, Mojang " << reference.size()
                  << " bytes)\n";
        if (actual != out.raw().end() && expected != reference.end()) {
            std::cerr << "native byte " << static_cast<unsigned>(*actual) << ", Mojang byte "
                      << static_cast<unsigned>(*expected) << '\n';
        }
        std::exit(1);
    }
}

void test_login() {
    const auto start_frame = load("login-start");
    const auto start = packet(start_frame);
    std::string username;
    check(v340::parse_login_start(start, username) == CodecError::none && username == "Codec_340",
          "decode Mojang username-only Login Start");

    std::vector<std::uint8_t> modern_payload(start.payload, start.payload + start.length);
    modern_payload.insert(modern_payload.end(), 16, 0);
    const PacketView modern_start{start.id, modern_payload.data(), modern_payload.size()};
    check(v340::parse_login_start(modern_start, username) == CodecError::invalid &&
              username == "Codec_340",
          "reject a following modern UUID without overwriting username");
    const PacketView truncated{start.id, start.payload, start.length - 1};
    check(v340::parse_login_start(truncated, username) == CodecError::truncated,
          "reject truncated username");

    constexpr std::array<std::uint8_t, 16> uuid{
        0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x36, 0x77,
        0x88, 0x99, 0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF};
    WriteBuffer out;
    check(v340::append_login_success(out, uuid, username), "encode Login Success");
    matches(out, "login-success");
    const auto existing = out.raw();
    check(!v340::append_login_success(out, uuid, std::string(17, 'n')) && out.raw() == existing,
          "reject oversize Login Success name atomically");
    out.clear();
    constexpr std::array<std::uint8_t, 4> key{1, 2, 3, 4};
    constexpr std::array<std::uint8_t, 4> token{5, 6, 7, 8};
    check(v340::append_encryption_request(out, "", key, token), "encode Encryption Request");
    matches(out, "encryption");
}

void test_terrain_schedule() {
    using namespace std::chrono_literals;
    using Schedule = v340::TerrainSchedule;
    Schedule schedule;
    const auto stamp = Schedule::Clock::time_point{} + 20s;
    check(schedule.ready(stamp) && schedule.quota() == 8, "initial preview delivery quota");
    schedule.sent(stamp);
    check(!schedule.ready(stamp + 49ms) && schedule.ready(stamp + 50ms) &&
          schedule.wait_ms(stamp + 10500us, 200) == 40 &&
          schedule.wait_ms(stamp + 50ms, 200) == 1, "bounded polling without active spinning");
    check(schedule.acknowledge(20.0f) && schedule.quota() == 8 &&
          schedule.wait_ms(stamp, 200) == 50, "large advertised rates never exceed the host budget");
    check(schedule.acknowledge(2.5f) && schedule.quota() == 3 &&
          schedule.wait_ms(stamp, 200) == 60, "space fractional batches by their wire count");
    check(schedule.acknowledge(0.25f) && schedule.quota() == 1 &&
          !schedule.ready(stamp + 199ms) && schedule.ready(stamp + 200ms),
          "sub-chunk rates must not starve or flood the receiver");
    check(schedule.acknowledge(std::numeric_limits<float>::min()) &&
          schedule.wait_ms(stamp + 1s, 200) == 200 && !schedule.ready(stamp + 4999ms) &&
          schedule.ready(stamp + 5s), "very low rates retain shutdown checks and bounded delay");
    for (const float value : {0.0f, -1.0f, std::numeric_limits<float>::infinity(),
                              std::numeric_limits<float>::quiet_NaN()}) {
        check(!schedule.acknowledge(value) && schedule.quota() == 1 && !schedule.ready(stamp + 4s),
              "invalid rate must leave the last pacing decision intact");
    }
    schedule.sent(stamp + 5s);
    check(schedule.wait_ms(stamp + 5s, 200) == 50, "an empty terrain scan does not incur a batch delay");
}

void test_preview_client_information() {
    int protocols = 0;
    for (int p = 340; p <= 778; ++p) {
        const auto profile = v340::protocol_profile(p);
        if (!profile.format) continue;
        ++protocols;
        const auto& format = *profile.format;
        const int id = p <= 404 ? 4 : p <= 758 ? 5 : (p == 759 || p == 761) ? 7 :
                       p <= 763 ? 8 : p <= 765 ? 9 : p <= 767 ? 10 :
                       p <= 770 ? 12 : p <= 774 ? 13 : 14;
        check(format.client_information() == id, "PLAY Client Information packet ID");
        WriteBuffer body;
        body.append_string("en_us");
        const auto start = body.size();
        body.append_u8(4);
        body.append_varint(2);
        body.append_u8(1);
        body.append_u8(0x7f);
        body.append_varint(1);
        if (p >= 755) body.append_u8(0);
        if (p >= 757) body.append_u8(1);
        if (p >= 768) body.append_varint(2);
        std::int32_t result = -33;
        bool listed = false, chat = false;
        const auto parse = [&](int packet_id, bool configuration = false) {
            return v340::parse_client_information({packet_id, body.data(), body.size()},
                                                   result, format, configuration, &listed, &chat);
        };
        for (std::size_t n = 0; n < body.size(); ++n) {
            check(v340::parse_client_information({id, body.data(), n}, result, format) != CodecError::none &&
                  result == -33, "truncated settings cannot alter the active view");
        }
        check(parse(0) == CodecError::invalid && parse(id, true) == CodecError::invalid &&
              result == -33, "Client Information is phase-specific");
        check((parse(0, true) == CodecError::none) == (p >= 764) &&
              result == (p >= 764 ? 4 : -33), "configuration settings only after 1.20.1");
        body.raw()[start] = 0xff;
        check(parse(id) == CodecError::none && result == -1, "signed client distance");
        body.raw()[start] = 5;
        for (std::size_t i = start + 1; i < body.size(); ++i) {
            if (i == start + 3) continue;  // skin mask accepts arbitrary bytes
            const auto old = body.raw()[i];
            body.raw()[i] = 3;
            check(parse(id) != CodecError::none && result == -1, "reject invalid option or flag");
            body.raw()[i] = old;
        }
        check(parse(id) == CodecError::none && result == 5, "valid PLAY client settings");
        check(listed && !chat, "hidden chat must remain independent from listing");
        body.raw()[start + 1] = 0;
        check(parse(id) == CodecError::none && listed && chat, "full chat and listing");
        if (p >= 755) {
            body.raw()[start + 5] = 1;
            check(parse(id) == CodecError::none && listed && !chat, "filtered chat cannot relay plain text");
            body.raw()[start + 5] = 0;
        }
        if (p >= 757) {
            body.raw()[start + 6] = 0;
            check(parse(id) == CodecError::none && !listed && chat, "listing withdrawn");
            body.raw()[start + 6] = 1;
        }
        listed = chat = false;
        body.append_u8(1);
        body.raw()[start] = 6;
        check(parse(id) == CodecError::invalid && result == 5 && !listed && !chat, "reject trailing client settings");
    }
    check(protocols == 41, "Client Information covers every flat projection");
}

void test_preview_login_and_commands() {
    for (const auto p : {339, 392, 402, 734, 737, 752, 779, 780}) {
        const auto profile = v340::protocol_profile(p);
        check(!profile.format && !profile.version, "unknown protocols cannot select a projection");
    }
    for (int protocol = 759; protocol <= 778; ++protocol) {
        const auto profile = v340::protocol_profile(protocol);
        check(profile.version && profile.format, "required 1.19+ profile");
        const auto& format = *profile.format;
        std::array<std::uint8_t, 16> profile_id{}, session{};
        session[0] = 7;
        WriteBuffer success;
        if (protocol >= 776) {
            check(!v340::append_login_success(success, profile_id, "Spectator", format) && success.empty(),
                  "login needs a server session ID from 26.2");
            check(v340::append_login_success(success, profile_id, "Spectator", format, session),
                  "login carries a separate server session ID");
            const auto response = packet(success.raw());
            check(response.id == 2 && response.length == (protocol == 778 ? 44U : 43U) &&
                  std::equal(session.begin(), session.end(), response.payload + 27), "session ID bytes");
            if (protocol == 778) {
                check(response.payload[43] == 0, "uncompressed 26.4 options");
                success.clear();
                check(v340::append_login_success(success, profile_id, "Spectator", format, session, true) &&
                      packet(success.raw()).payload[43] == 2, "26.4 deferred compression option");
            }
        } else {
            check(!v340::append_login_success(success, profile_id, "Spectator", format, session) && success.empty(),
                  "no trailing server session bytes on older revisions");
        }
        WriteBuffer hello;
        hello.append_string("Spectator");
        const auto flags = hello.size();
        if (protocol <= 760) {
            hello.append_u8(1);
            hello.append_i64(123);
            for (int i = 0; i < 2; ++i) {
                hello.append_varint(4);
                hello.append_i32(0x01020304);
            }
        }
        if (protocol >= 760) {
            if (protocol < 764) hello.append_u8(1);
            hello.append_i64(1);
            hello.append_i64(2);
        }
        std::string parsed = "unchanged";
        for (std::size_t n = 0; n < hello.size(); ++n) {
            check(v340::parse_login_start({0, hello.data(), n}, parsed, format) != CodecError::none &&
                  parsed == "unchanged", "truncated optional login data cannot change a name");
        }
        check(v340::parse_login_start({0, hello.data(), hello.size()}, parsed, format) == CodecError::none &&
              parsed == "Spectator", "consume optional fields without substituting a different name");
        if (protocol < 764) {
            hello.raw()[flags] = 2;
            check(v340::parse_login_start({0, hello.data(), hello.size()}, parsed, format) == CodecError::invalid,
                  "reject invalid optional field marker");
        } else {
            hello.append_u8(1);
            check(v340::parse_login_start({0, hello.data(), hello.size()}, parsed, format) == CodecError::invalid,
                  "reject excess data after mandatory UUID");
        }
        if (protocol <= 760) {
            hello.raw().resize(flags);
            hello.append_u8(1);
            hello.append_i64(0);
            hello.append_varint(4097);
            check(v340::parse_login_start({0, hello.data(), hello.size()}, parsed, format) == CodecError::invalid,
                  "bounded login key length");
        }
        WriteBuffer command;
        command.append_string("preview back");
        if (protocol < 766) {
            command.append_i64(123);
            command.append_i64(456);
            const auto count = protocol == 759 ? 2 : protocol == 760 ? 4 : 5;
            for (int i = 0; i < count; ++i) command.append_u8(0);
        }
        const auto parse = [&](std::size_t n) {
            const PacketView view{format.serverbound_chat, command.data(), n};
            return v340::parse_preview_command(view, parsed, format);
        };
        for (std::size_t n = 0; n < command.size(); ++n) {
            check(parse(n) != CodecError::none && parsed == "Spectator",
                  "truncated command cannot trigger a preview action");
        }
        check(parse(command.size()) == CodecError::none && parsed == "preview back",
              "decode unsigned 1.19+ command metadata");
        parsed = "unchanged";
        if (protocol < 766) {
            command.raw().back() = 1;
            check(parse(command.size()) == CodecError::invalid && parsed == "unchanged",
                  "refuse references to nonexistent player messages");
            command.raw().back() = 0;
        }
        command.append_u8(0);
        check(parse(command.size()) == CodecError::invalid && parsed == "unchanged",
              "refuse trailing command data");
        if (protocol >= 768) {
            const std::uint8_t collision = 2;
            v340::PlayerMove move;
            check(v340::parse_player_move({v340::kServerboundPlayerGround, &collision, 1}, move, format)
                      == CodecError::none && !move.on_ground && move.horizontal_collision,
                  "horizontal collision must not imply ground contact");
            const std::uint8_t reserved = 4;
            check(v340::parse_player_move({v340::kServerboundPlayerGround, &reserved, 1}, move, format)
                      == CodecError::invalid && !move.on_ground && move.horizontal_collision,
                  "reject reserved movement flags atomically");
        }
    }
}

void test_frame_cache() {
    using Cache = v340::FrameCache;
    auto source = std::make_shared<const Cache::Bytes>(32, std::uint8_t{1});
    auto replacement = std::make_shared<const Cache::Bytes>(32, std::uint8_t{2});
    auto encoded = std::make_shared<const Cache::Bytes>(8, std::uint8_t{77});
    Cache off(0);
    off.put({1, -2}, source, encoded);
    check(!off.find({1, -2}, source) && off.stats().bytes == 0, "disabled projection cache");
    Cache cache(2 * encoded->capacity());
    cache.put({0, 0}, source, encoded);
    cache.put({1, 0}, source, encoded);
    check(cache.find({0, 0}, source) == encoded, "frame hit requires identical region lease");
    cache.put({2, 0}, source, encoded);
    check(!cache.find({1, 0}, source) && cache.stats().evicted == 1 &&
          cache.stats().bytes <= cache.stats().limit, "evict least recent encoded frame");
    check(!cache.find({0, 0}, replacement) && cache.stats().stale == 1,
          "region replacement must invalidate a frame");
    std::weak_ptr<const Cache::Bytes> observed = source;
    source.reset();
    check(observed.expired() && !cache.find({2, 0}, {}) && cache.stats().entries == 0,
          "cached frames never pin evicted region images");
    cache.put({0, 0}, replacement, std::make_shared<const Cache::Bytes>(64, std::uint8_t{0}));
    check(cache.stats().bytes == 0, "oversize frames are not retained");
    Cache bounded(1024 * 1024);
    for (int i = 0; i < 300; ++i) bounded.put({i, 1}, replacement, encoded);
    check(bounded.stats().entries == Cache::max_entries && bounded.stats().evicted == 300 - Cache::max_entries,
          "entry count is bounded independently of payload size");
    auto image = std::make_shared<const std::array<int, 4>>();
    auto modern = std::make_shared<const Cache::Bytes>(8, std::uint8_t{88});
    Cache mixed(encoded->capacity() + modern->capacity());
    mixed.put({-2, -3}, image, encoded, 340);
    mixed.put({-2, -3}, image, modern, 778);
    check(mixed.find({-2, -3}, image, 340) == encoded && mixed.find({-2, -3}, image, 778) == modern &&
          !mixed.find({-2, -3}, image, 774), "frozen frames are protocol-specific");
    mixed.put({-2, -3}, image, encoded, 774);
    check(!mixed.find({-2, -3}, image, 340) && mixed.stats().entries == 2 && mixed.stats().evicted == 1,
          "all protocol renderers share one room budget");
}

void test_players() {
    WriteBuffer out;
    check(v340::append_join_game(out, {0x12345678, 3, true, -1, 2, 200, "flat", true}),
          "encode Join Game");
    matches(out, "join");
    out.clear();
    check(v340::append_player_position(out, {1.25, 255.5, -100.125, -45.5F, 89.25F, 0x15, 300}),
          "encode Player Position And Look");
    matches(out, "position");

    const auto confirm = load("confirm");
    std::int32_t teleport = 0;
    check(v340::parse_teleport_confirm(packet(confirm), teleport) == CodecError::none &&
              teleport == 300,
          "decode Mojang Teleport Confirm VarInt");
    const std::array<std::uint8_t, 3> trailing{0xAC, 2, 0};
    check(v340::parse_teleport_confirm({0, trailing.data(), trailing.size()}, teleport) ==
              CodecError::invalid && teleport == 300,
          "reject trailing Teleport Confirm bytes atomically");

    WriteBuffer ack;
    ack.append_varint(300);
    for (const auto coordinate : {1.25, 255.5, -100.125}) ack.append_i64(std::bit_cast<std::int64_t>(coordinate));
    for (const auto angle : {-45.5F, 89.25F}) ack.append_i32(std::bit_cast<std::int32_t>(angle));
    v340::PlayerPosition applied{};
    for (std::size_t n = 0; n < ack.size(); ++n)
        check(v340::parse_applied_teleport({0, ack.data(), n}, applied) != CodecError::none &&
              applied.teleport_id == 0 && applied.x == 0, "incomplete applied pose cannot confirm teleport");
    check(v340::parse_applied_teleport({0, ack.data(), ack.size()}, applied) == CodecError::none &&
          applied.teleport_id == 300 && applied.x == 1.25 && applied.y == 255.5 && applied.z == -100.125 &&
          applied.yaw == -45.5F && applied.pitch == 89.25F, "decode 26.3 applied teleport pose");
    ack.append_u8(0);
    check(v340::parse_applied_teleport({0, ack.data(), ack.size()}, applied) == CodecError::invalid &&
          applied.teleport_id == 300, "reject trailing applied teleport bytes atomically");

    out.clear();
    v340::append_keepalive(out, kKeepalive);
    matches(out, "keepalive-out");
    const auto reply = load("keepalive-in");
    std::int64_t value = 0;
    check(v340::parse_keepalive(packet(reply), value) == CodecError::none && value == kKeepalive,
          "decode Mojang 64-bit Keep Alive");
    check(v340::parse_keepalive(packet(out.raw()), value) == CodecError::invalid,
          "reject wrong-direction Keep Alive");

    for (int id = 0x0C; id <= 0x0F; ++id) {
        const auto wire = load("move-" + std::to_string(id));
        const auto view = packet(wire);
        const bool expected_position = id == 0x0D || id == 0x0E;
        const bool expected_rotation = id == 0x0E || id == 0x0F;
        v340::PlayerMove move;
        check(v340::parse_player_move(view, move) == CodecError::none &&
              move.has_position == expected_position && move.has_rotation == expected_rotation &&
              move.on_ground == (id != 0x0D), "decode Mojang movement flags");
        if (expected_position) {
            check(move.x == 1.25 && move.y == 255.5 && move.z == -100.125,
                  "decode Mojang movement coordinates");
        }
        if (expected_rotation) {
            check(move.yaw == -45.5F && move.pitch == 89.25F, "decode Mojang movement rotation");
        }
        const PacketView truncated{view.id, view.payload, view.length - 1};
        check(v340::parse_player_move(truncated, move) == CodecError::truncated,
              "reject truncated movement");
    }
    const std::uint8_t ground = 0x80;
    v340::PlayerMove move;
    check(v340::parse_player_move({0x0C, &ground, 1}, move) == CodecError::none && move.on_ground,
          "vanilla treats all nonzero on-ground bytes as true");
}

void test_plugin() {
    WriteBuffer out;
    check(v340::append_plugin_message(out, "MC|Brand", kPlugin), "encode old plugin channel");
    matches(out, "plugin-out");
    const auto input = load("plugin-in");
    v340::PluginMessage message;
    check(v340::parse_plugin_message(packet(input), message) == CodecError::none &&
          message.channel == "REGISTER" && std::ranges::equal(message.data, kPlugin),
          "decode unprefixed Mojang payload on old REGISTER channel");

    WriteBuffer payload;
    payload.append_string("MC|Brand");
    const auto data_start = payload.size();
    payload.raw().resize(data_start + 32767, 0x42);
    check(v340::parse_plugin_message({0x09, payload.data(), payload.size()}, message) ==
              CodecError::none && message.data.size() == 32767,
          "accept serverbound plugin data at official limit");
    payload.append_u8(0x42);
    check(v340::parse_plugin_message({0x09, payload.data(), payload.size()}, message) ==
              CodecError::too_long,
          "reject serverbound plugin data over official limit");
    const std::string utf16_20 = std::string(18, 'c') + "\xF0\x9F\x8C\x8D";
    out.clear();
    check(v340::append_plugin_message(out, utf16_20, {}), "accept 20 UTF-16 channel units");
    const auto existing = out.raw();
    check(!v340::append_plugin_message(out, utf16_20 + "x", {}) && out.raw() == existing,
          "reject 21 UTF-16 channel units atomically");
    std::vector<std::uint8_t> clientbound(1048576, 0xA5);
    out.clear();
    check(v340::append_plugin_message(out, "MC|Brand", clientbound),
          "accept clientbound plugin data at official limit");
    clientbound.push_back(0xA5);
    check(!v340::append_plugin_message(out, "MC|Brand", clientbound),
          "reject clientbound plugin data over official limit");
}

struct Section {
    std::array<std::uint16_t, v340::kSectionStates> states{};
    std::array<std::uint8_t, v340::kSectionLightBytes> block{};
    std::array<std::uint8_t, v340::kSectionLightBytes> sky{};

    Section(unsigned y, std::span<const std::uint16_t> pattern) {
        for (std::size_t i = 0; i < states.size(); ++i) {
            states[i] = pattern[i % pattern.size()];
        }
        for (std::size_t i = 0; i < block.size(); ++i) {
            block[i] = static_cast<std::uint8_t>(i * 7 + y);
            sky[i] = static_cast<std::uint8_t>(i * 11 + y);
        }
    }

    v340::SectionView view(std::uint8_t y, bool has_sky) const {
        return {y, states, block, has_sky ? std::span<const std::uint8_t>(sky)
                                          : std::span<const std::uint8_t>{}};
    }
};

void test_flattened_preview() {
    const std::array<std::uint16_t, 4> states{0, 112, 48, 32};
    Section section(0, states);
    const std::array sections{section.view(0, true)};
    std::array<std::uint8_t, v340::kChunkBiomeBytes> biomes{};
    biomes.fill(1);
    v340::ChunkData chunk{-2, -3, true, true, sections, biomes};
    WriteBuffer out;
    check(v340::append_chunk_data(out, chunk, v340::kFlattenedPlay), "encode 1.13 flat preview");
    check(packet(out.raw()).id == 0x22, "1.13 chunk packet ID");
    const auto existing = out.raw();
    const auto rejected = [&] {
        for (const auto* format : {&v340::kFlattenedPlay, &v340::kPlay114, &v340::kPlay115,
                                   &v340::kPlay116, &v340::kPlay1162, &v340::kPlay117,
                                   &v340::kPlay118, &v340::kPlay1182, &v340::kPlay119,
                                   &v340::kPlay1191, &v340::kPlay1193, &v340::kPlay1194,
                                   &v340::kPlay120, &v340::kPlay1202, &v340::kPlay1203,
                                   &v340::kPlay1205, &v340::kPlay121,
                                   &v340::kPlay1212, &v340::kPlay1214,
                                   &v340::kPlay1215, &v340::kPlay1216,
                                   &v340::kPlay1219, &v340::kPlay12111,
                                   &v340::kPlay261, &v340::kPlay262, &v340::kPlay263, &v340::kPlay264}) {
            if (v340::append_chunk_data(out, chunk, *format) || out.raw() != existing) return false;
        }
        return true;
    };
    section.states.back() = 16;  // Valid in 340, outside the verified flat preset.
    check(rejected(), "unsupported 1.13 state must not silently become air");
    section.states.back() = 32;
    biomes.back() = 2;
    check(rejected(), "reject non-plains biome for the narrow 1.13 preview");
    biomes.back() = 1;
    const std::array<std::uint8_t, 4> compound{10, 0, 0, 0};
    const std::array<v340::BlockEntityNbt, 1> entities{compound};
    chunk.block_entities = entities;
    check(rejected(), "never reinterpret legacy block entity data as 1.13");
    chunk.block_entities = {};
    chunk.full_chunk = false;
    chunk.biomes = {};
    check(rejected(), "reject unverified partial 1.13 projections");
}

void test_projection_light() {
    constexpr std::array<std::uint16_t, 4> states{0, 112, 48, 32};
    Section first(0, states);
    Section second(1, states);
    second.block.fill(0);
    const std::array sections{second.view(1, true), first.view(0, true)};
    const std::array hole{second.view(2, true), first.view(0, true)};
    std::array<std::uint8_t, v340::kChunkBiomeBytes> biomes{};
    biomes.fill(1);
    for (const auto* format : {&v340::kPlay114, &v340::kPlay115,
                               &v340::kPlay116, &v340::kPlay1162, &v340::kPlay117,
                               &v340::kPlay118, &v340::kPlay1182, &v340::kPlay119,
                               &v340::kPlay1191, &v340::kPlay1193, &v340::kPlay1194,
                               &v340::kPlay120, &v340::kPlay1202, &v340::kPlay1203,
                               &v340::kPlay1205, &v340::kPlay121,
                               &v340::kPlay1212, &v340::kPlay1214,
                               &v340::kPlay1215, &v340::kPlay1216,
                               &v340::kPlay1219, &v340::kPlay12111,
                               &v340::kPlay261, &v340::kPlay262, &v340::kPlay263, &v340::kPlay264}) {
        WriteBuffer out;
        v340::ChunkData chunk{-2, -3, true, true, hole, biomes};
        check(!v340::append_chunk_data(out, chunk, *format) && out.empty(),
              "never synthesize sky through an interior section gap");
        chunk.sections = sections;
        check(v340::append_chunk_data(out, chunk, *format), "encode two saved projected sections");
        Reader stream(out.raw());
        PacketView terrain;
        check(mc::net::packet_next(stream, terrain) == FrameStatus::ok && terrain.id == format->chunk_data,
              "projected terrain packet");
        Reader data(terrain.payload, terrain.length);
        if (format->combined_light()) {
            std::int32_t size{}, entities{};
            // Two populated block containers plus sixteen biome containers and
            // fourteen empty blocks. Typed maps carry three sets of 37 words.
            const std::size_t heights = format->implicit_words() ? 895 : format->configuration() ? 636 : 638;
            const int populated = format->fluid_count() ? 2060 : format->implicit_words() ? 2058 : 2061;
            const int empty = format->implicit_words() && !format->fluid_count() ? 6 : 8;
            check(stream.empty() && data.advance(8 + heights) && data.read_varint(size) == CodecError::none &&
                  size == 2 * populated + 14 * empty &&
                  data.advance(static_cast<std::size_t>(size)) &&
                  data.read_varint(entities) == CodecError::none && entities == 0,
                  "combined projection carries all sixteen sections before light");
        } else {
            PacketView light;
            check(mc::net::packet_next(stream, light) == FrameStatus::ok && stream.empty() &&
                  light.id == format->light_update, "exactly one matching light frame");
            data.reset(light.payload, light.length);
            for (const auto expected : {-2, -3}) {
                std::int32_t value = 0;
                check(data.read_varint(value) == CodecError::none && value == expected,
                      "signed projected light coordinates");
            }
        }
        if (format->trust_edges()) {
            std::uint8_t trust = 0;
            check(data.read_u8(trust) == CodecError::none && trust == 1,
                  "1.16 trust light edges");
        }
        for (const auto expected : {0x3fffe, 2, 1, 0x3fffd}) {
            std::int32_t value = 0;
            if (format->byte_light_masks()) {
                const auto bytes = expected > 255 ? 3 : 1;
                check(data.read_varint(value) == CodecError::none && value == bytes,
                      "26.3 short light masks");
                for (int i = 0; i < bytes; ++i) {
                    std::uint8_t octet{};
                    check(data.read_u8(octet) == CodecError::none && octet == ((expected >> (i * 8)) & 255),
                          "26.3 little-endian light mask bytes");
                }
            } else if (format->variable_height()) {
                std::int64_t mask = 0;
                check(data.read_varint(value) == CodecError::none && value == 1 &&
                      data.read_i64(mask) == CodecError::none && mask == expected,
                      "1.17 long-array light masks");
            } else {
                check(data.read_varint(value) == CodecError::none && value == expected,
                      "mutually exclusive light masks");
            }
        }
        const auto expect_count = [&](std::int32_t count) {
            if (!format->variable_height()) return;
            std::int32_t actual = 0;
            check(data.read_varint(actual) == CodecError::none && actual == count,
                  "1.17 explicit light array count");
        };
        const auto expect_array = [&](const auto& expected) {
            std::int32_t bytes = 0;
            const std::uint8_t* raw = nullptr;
            check(data.read_varint(bytes) == CodecError::none && bytes == 2048 &&
                  data.read_bytes(2048, raw) == CodecError::none &&
                  std::equal(expected.begin(), expected.end(), raw), "wrong projected light array");
        };
        expect_count(17);
        expect_array(first.sky);
        expect_array(second.sky);
        std::array<std::uint8_t, v340::kSectionLightBytes> daylight{};
        daylight.fill(0xff);
        for (int i = 2; i <= 16; ++i) expect_array(daylight);
        expect_count(1);
        expect_array(first.block);
        check(data.empty(), "empty block-light section must have no array");
        out.clear();
        for (const auto radius : {0, 9}) {
            check(!v340::append_join_game(out, {1, 3, false, 0, 0, 1, "flat", false, radius}, *format)
                  && out.empty(), "invalid Join Game view distance");
        }
        if (format->dimension_codec()) {
            check(!v340::append_join_game(out, {1, 3, false, -1, 0, 1, "flat", false, 2}, *format)
                  && out.empty(), "no unregistered preview dimensions");
            check(!v340::append_join_game(out, {1, 3, false, 0, 0, 1, "default", false, 2}, *format)
                  && out.empty(), "do not label normal terrain as the preview biome");
            check(v340::append_join_game(out, {1, 3, false, 0, 0, 1, "flat", false, 2}, *format)
                  && packet(out.raw()).id == format->join_game, "encode single Overworld registry");
        }
    }
}

void test_world() {
    const auto metadata_masks = load("metadata-masks");
    Reader masks(metadata_masks);
    for (std::uint16_t block = 0; block < 256; ++block) {
        std::uint16_t metadata_mask = 0;
        check(masks.read_u16(metadata_mask) == CodecError::none, "read block metadata mask");
        for (std::uint16_t meta = 0; meta < 16; ++meta) {
            const auto state = static_cast<std::uint16_t>((block << 4) | meta);
            check(v340::is_canonical_state(state) == ((metadata_mask & (1U << meta)) != 0),
                  "canonical state membership differs from Mojang: " + std::to_string(state));
        }
    }
    check(masks.empty() && !v340::is_canonical_state(4096), "full Mojang legacy state range");

    WriteBuffer out;
    check(v340::append_block_change(out, -77, 254, -2024, (35 << 4) | 14),
          "encode legacy X/Y/Z packed block position and state");
    matches(out, "block");
    check(!v340::append_block_change(out, 1 << 25, 254, -2024, 16),
          "reject block position outside signed field");
    check(!v340::append_block_change(out, 0, 0, 0, 4096), "reject impossible legacy block ID");
    check(!v340::append_block_change(out, 0, 0, 0, 31), "reject unregistered stone metadata");
    const auto state_fixture = load("states");
    Reader state_reader(state_fixture);
    std::array<std::uint16_t, 300> states{};
    for (auto& state : states) {
        check(state_reader.read_u16(state) == CodecError::none, "load Mojang canonical state ID");
    }
    std::array<std::uint8_t, v340::kChunkBiomeBytes> biomes{};
    for (std::size_t i = 0; i < biomes.size(); ++i) {
        biomes[i] = static_cast<std::uint8_t>((i * 3) % 39);
    }
    const std::array<std::uint16_t, 4> mixed{16, 0, 574, 48};
    const Section four(1, mixed);
    const Section five(14, std::span(states).first(20));
    const Section six(2, std::span(states).first(40));
    const Section seven(5, std::span(states).first(80));
    const Section local_boundary(9, std::span(states).first(256));
    const Section direct_boundary(10, std::span(states).first(257));
    Section direct(15, states);
    const std::array full_sections{five.view(14, true), four.view(1, true),
                                   direct_boundary.view(10, true), seven.view(5, true),
                                   local_boundary.view(9, true), six.view(2, true)};
    constexpr std::array<std::uint8_t, 12> nbt{10, 0, 0, 3, 0, 1, 'x', 0xFF, 0xFF, 0xFE, 0xA1, 0};
    const std::array<v340::BlockEntityNbt, 1> tags{nbt};
    const v340::ChunkData full{-22, 19, true, true, full_sections, biomes, tags};
    out.clear();
    check(v340::append_chunk_data(out, full), "encode full sky chunk with all local widths and the 257-entry direct threshold");
    matches(out, "full");
    const auto existing = out.raw();

    const std::array dup_sections{five.view(14, true), four.view(14, true)};
    auto invalid = full;
    invalid.sections = dup_sections;
    check(!v340::append_chunk_data(out, invalid) && out.raw() == existing,
          "reject duplicated section Y atomically");
    invalid = full;
    invalid.biomes = std::span(biomes).first(255);
    check(!v340::append_chunk_data(out, invalid), "reject shortened full-chunk biomes");
    invalid = full;
    invalid.has_sky_light = false;
    check(!v340::append_chunk_data(out, invalid), "reject supplied sky light in no-sky dimension");
    const std::array<v340::BlockEntityNbt, 1> wrong_root{std::span(nbt).subspan(1)};
    invalid = full;
    invalid.block_entities = wrong_root;
    check(!v340::append_chunk_data(out, invalid), "reject incorrect legacy NBT root envelope");

    const std::array direct_sections{direct.view(15, false)};
    const v340::ChunkData partial{128, -43, false, false, direct_sections, {}};
    out.clear();
    check(v340::append_chunk_data(out, partial), "encode partial no-sky chunk with 13-bit section");
    matches(out, "direct");
    const auto partial_bytes = out.raw();
    direct.states.back() = std::numeric_limits<std::uint16_t>::max();
    check(!v340::append_chunk_data(out, partial) && out.raw() == partial_bytes,
          "reject invalid section state without truncation or appended bytes");
}

}  // namespace

int main(int argc, char** argv) {
    check(argc == 2, "usage: legacy340_selftest <Mojang fixture directory>");
    fixtures = argv[1];
    check(v340::kProtocolVersion == 340, "protocol version");
    test_login();
    test_terrain_schedule();
    test_preview_client_information();
    test_preview_login_and_commands();
    test_frame_cache();
    test_players();
    test_plugin();
    test_world();
    test_flattened_preview();
    test_projection_light();
    std::cout << "Protocol 340 passed 17 pinned Mojang packet fixtures and boundary checks\n";
}
