#include "modern778_play.h"

#include <array>
#include <cmath>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <map>
#include <string>
#include <vector>

namespace {
using namespace mc::net;
using namespace mc::net::modern778;

void check(bool condition, std::string_view message) {
    if (!condition) {
        std::cerr << message << '\n';
        std::exit(1);
    }
}

int nibble(char ch) {
    if (ch >= '0' && ch <= '9') {
        return ch - '0';
    }
    check(ch >= 'a' && ch <= 'f', "fixture hex digit");
    return ch - 'a' + 10;
}

using Fixtures = std::map<std::string, std::vector<std::uint8_t>>;

Fixtures load_fixtures(const char* path) {
    std::ifstream input(path);
    check(input.is_open(), "open golden fixture");
    Fixtures fixtures;
    std::string name;
    std::string hex;
    while (input >> name >> hex) {
        const auto [entry, inserted] = fixtures.try_emplace(name);
        check(inserted && hex.size() % 2 == 0, name);
        for (std::size_t i = 0; i < hex.size(); i += 2) {
            entry->second.push_back(static_cast<std::uint8_t>((nibble(hex[i]) << 4) | nibble(hex[i + 1])));
        }
    }
    check(fixtures.size() == 15, "fixture count");
    return fixtures;
}

PacketView decode(const Fixtures& fixtures, const char* name, std::int32_t id) {
    Reader reader(fixtures.at(name));
    PacketView packet;
    check(packet_next(reader, packet) == FrameStatus::ok && reader.empty() && packet.id == id, name);
    return packet;
}

constexpr std::string_view kOverworld = "minecraft:overworld";
constexpr std::string_view kOverworldCaves = "minecraft:overworld_caves";
constexpr std::string_view kNether = "minecraft:the_nether";
constexpr std::string_view kEnd = "minecraft:the_end";
constexpr std::array kStockDimensions{kOverworld, kOverworldCaves, kEnd, kNether};

void test_registry_order(const Fixtures& fixtures) {
    const auto packet = decode(fixtures, "stock_dimension_order", 0x07);
    Reader reader(packet.payload, packet.length);
    std::string key;
    std::int32_t count = 0;
    check(reader.read_string(key) == CodecError::none && key == "minecraft:dimension_type" &&
          reader.read_varint(count) == CodecError::none && count == static_cast<std::int32_t>(kStockDimensions.size()),
          "stock dimension registry");
    for (const auto dimension : kStockDimensions) {
        std::uint8_t has_nbt = 1;
        check(reader.read_string(key) == CodecError::none && key == dimension &&
              reader.read_u8(has_nbt) == CodecError::none && has_nbt == 0, "stock registry index and known pack flag");
    }
    check(reader.empty(), "complete registry data fixture");
}

void test_spawn(const Fixtures& fixtures) {
    constexpr std::array levels{kOverworld, kNether, kEnd};
    constexpr std::array flat_levels{kOverworld};
    const CommonPlayerSpawnInfo normal{kOverworld, kOverworld, GameMode::survival, std::nullopt,
                                       false, std::nullopt, 0, 63};
    const CommonPlayerSpawnInfo flat{kOverworld, kOverworld, GameMode::spectator, GameMode::creative, true,
                                     GlobalPosition{kNether, -123456, -64, 234567}, 130, -63};
    const CommonPlayerSpawnInfo nether{kNether, kNether, GameMode::adventure, GameMode::survival,
                                       false, std::nullopt, 0, 32};
    const CommonPlayerSpawnInfo end{kEnd, kEnd, GameMode::creative, std::nullopt, false, std::nullopt, 0, 0};
    auto custom_level = normal;
    custom_level.dimension = "example:deep/normal";

    const PlayLogin normal_login{0x01020304, false, levels, 300, 16, 12, false, true, false, normal, true, false};
    const PlayLogin flat_login{-2, true, flat_levels, 20, 8, 5, true, false, true, flat, false, true};
    WriteBuffer out;
    check(append_play_login(out, normal_login, kStockDimensions) && out.raw() == fixtures.at("join_normal"), "normal join bytes");
    out.clear();
    check(append_play_login(out, flat_login, kStockDimensions) && out.raw() == fixtures.at("join_flat"), "flat join bytes");
    out.clear();
    check(append_play_respawn(out, flat, kKeepAllRespawnData, kStockDimensions) &&
          out.raw() == fixtures.at("respawn_flat"), "flat respawn bytes");
    out.clear();
    check(append_play_respawn(out, nether, 0, kStockDimensions) && out.raw() == fixtures.at("respawn_nether"),
          "Nether respawn bytes");
    out.clear();
    check(append_play_respawn(out, end, kKeepEntityData, kStockDimensions) && out.raw() == fixtures.at("respawn_end"),
          "End respawn bytes");
    out.clear();
    check(append_play_respawn(out, custom_level, kKeepAttributeModifiers, kStockDimensions) &&
          out.raw() == fixtures.at("respawn_custom_level"), "distinct level and dimension type keys");

    out.clear();
    std::array<std::string, 131> dimension_keys;
    std::array<std::string_view, 131> dimension_order;
    for (std::size_t i = 0; i + 1 < dimension_keys.size(); ++i) {
        dimension_keys[i] = "example:type_" + std::to_string(i);
        dimension_order[i] = dimension_keys[i];
    }
    dimension_order.back() = kOverworld;
    check(append_play_respawn(out, normal, 0, dimension_order), "encode reordered dimension type");
    Reader reader(out.raw());
    PacketView packet;
    check(packet_next(reader, packet) == FrameStatus::ok && reader.empty() && packet.id == kPlayClientboundRespawn &&
          packet.length >= 2 && packet.payload[0] == 0x82 && packet.payload[1] == 0x01,
          "dimension ID comes from configuration order and uses a VarInt");

    out.clear();
    out.append_u8(0xAB);
    auto bad_login = normal_login;
    constexpr std::array duplicate_levels{kOverworld, kOverworld};
    bad_login.levels = duplicate_levels;
    check(!append_play_login(out, bad_login, kStockDimensions), "duplicate level keys");
    bad_login = normal_login;
    constexpr std::array invalid_levels{std::string_view("minecraft:World")};
    bad_login.levels = invalid_levels;
    check(!append_play_login(out, bad_login, kStockDimensions), "malformed level Identifier");
    check(!append_play_respawn(out, normal, 0, std::span(kStockDimensions).subspan(1)), "missing dimension type");
    auto bad_spawn = flat;
    bad_spawn.last_death_location->y = 2048;
    check(!append_play_respawn(out, bad_spawn, 0, kStockDimensions), "out of range packed BlockPos");
    bad_spawn = normal;
    bad_spawn.previous_game_mode = static_cast<GameMode>(4);
    check(!append_play_respawn(out, bad_spawn, 0, kStockDimensions), "unknown previous game mode");
    check(out.size() == 1 && out.raw().front() == 0xAB, "failed spawn appends are atomic");
}

void test_player_position(const Fixtures& fixtures) {
    const PlayerPosition absolute{130, {12.25, -63.0, -42.5}, {}, 135.5F, -22.25F, 0};
    const PlayerPosition relative_position{1, {-0.0, 0.5, -1.75}, {-0.125, 1.25, 0.0625}, -180.0F, 45.5F,
                                           relative::x | relative::z | relative::yaw | relative::delta_y | relative::rotate_delta};
    WriteBuffer out;
    check(append_play_player_position(out, absolute) && out.raw() == fixtures.at("position_absolute"),
          "absolute player position bytes");
    out.clear();
    check(append_play_player_position(out, relative_position) && out.raw() == fixtures.at("position_relative"),
          "relative player position bytes");
    auto invalid = relative_position;
    invalid.relatives |= 1U << 9;
    check(!append_play_player_position(out, invalid) && out.raw() == fixtures.at("position_relative"),
          "unknown relative flags leave output intact");
    out.clear();
    append_play_player_rotation(out, {120.25F, true, -32.5F, false});
    check(out.raw() == fixtures.at("rotation_relative_yaw"), "player rotation relative yaw bytes");
    out.clear();
    append_play_player_rotation(out, {-0.0F, false, 89.5F, true});
    check(out.raw() == fixtures.at("rotation_relative_pitch"), "player rotation relative pitch bytes");
}

void test_rotation_reply(const Fixtures& fixtures) {
    constexpr auto id = kPlayServerboundMovePlayerRotation;
    const auto reply = decode(fixtures, "rotation_reply", id);
    MovePlayerRotation rotation;
    check(parse_play_move_player_rotation(reply, rotation) == CodecError::none && rotation.yaw == 120.25F &&
          rotation.pitch == -32.5F && !rotation.on_ground && !rotation.horizontal_collision, "rotation reply");
    const auto move = decode(fixtures, "rotation_move", id);
    check(parse_play_move_player_rotation(move, rotation) == CodecError::none && rotation.yaw == 0 &&
          std::signbit(rotation.yaw) && rotation.pitch == 89.5F && rotation.on_ground && rotation.horizontal_collision,
          "rotation move flags");
    check(parse_play_move_player_rotation({id, reply.payload, reply.length - 1}, rotation) == CodecError::truncated &&
          rotation.pitch == 89.5F, "truncated rotation reply leaves output intact");
}

void test_teleport_ack(const Fixtures& fixtures) {
    constexpr auto id = kPlayServerboundAcceptTeleportation;
    const auto packet = decode(fixtures, "teleport_ack", id);
    TeleportAcknowledgement ack;
    check(parse_play_teleport_ack(packet, ack) == CodecError::none && ack.teleport_id == 130 &&
          ack.position.x == 12.25 && ack.position.y == -63.0 && ack.position.z == -42.5 &&
          ack.yaw == 135.5F && ack.pitch == -22.25F, "teleport acknowledgement includes coordinates and rotation");
    const auto signed_packet = decode(fixtures, "teleport_ack_signed", id);
    check(parse_play_teleport_ack(signed_packet, ack) == CodecError::none && ack.teleport_id == -1 &&
          ack.position.x == 0 && std::signbit(ack.position.x) && ack.position.y == 1.5 &&
          ack.position.z == -128.5 && ack.yaw == 0 && std::signbit(ack.yaw) && ack.pitch == 17.75F,
          "signed teleport acknowledgement and negative zero");

    for (std::size_t bytes = 0; bytes < packet.length; ++bytes) {
        check(parse_play_teleport_ack({id, packet.payload, bytes}, ack) == CodecError::truncated &&
              ack.teleport_id == -1 && ack.pitch == 17.75F, "truncated acknowledgement leaves output intact");
    }
    std::vector<std::uint8_t> extra(packet.payload, packet.payload + packet.length);
    extra.push_back(0);
    check(parse_play_teleport_ack({id, extra.data(), extra.size()}, ack) == CodecError::invalid,
          "teleport acknowledgement trailing byte");
    constexpr std::array<std::uint8_t, 6> overlong{0x80, 0x80, 0x80, 0x80, 0x80, 0};
    check(parse_play_teleport_ack({id, overlong.data(), overlong.size()}, ack) == CodecError::too_long,
          "teleport acknowledgement overlong VarInt");
    check(parse_play_teleport_ack({id + 1, packet.payload, packet.length}, ack) == CodecError::invalid &&
          parse_play_teleport_ack({id, nullptr, 1}, ack) == CodecError::invalid && ack.teleport_id == -1 &&
          ack.pitch == 17.75F, "invalid acknowledgement leaves output intact");
}

}  // namespace

int main(int argc, char** argv) {
    check(argc == 2, "provide path to PLAY golden fixture");
    const auto fixtures = load_fixtures(argv[1]);
    test_registry_order(fixtures);
    test_spawn(fixtures);
    test_player_position(fixtures);
    test_rotation_reply(fixtures);
    test_teleport_ack(fixtures);
    std::cout << "modern778 PLAY fixture and malformed input tests passed\n";
}
