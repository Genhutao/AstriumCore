#include "legacy340.h"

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
    test_players();
    test_plugin();
    test_world();
    std::cout << "Protocol 340 passed 17 pinned Mojang packet fixtures and boundary checks\n";
}
