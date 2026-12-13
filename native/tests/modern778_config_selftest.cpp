#include "modern778_config.h"

#include <array>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <map>
#include <string_view>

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
        auto [entry, inserted] = fixtures.try_emplace(name);
        check(inserted && hex.size() % 2 == 0, name);
        for (std::size_t i = 0; i < hex.size(); i += 2) {
            entry->second.push_back(static_cast<std::uint8_t>((nibble(hex[i]) << 4) | nibble(hex[i + 1])));
        }
    }
    check(fixtures.size() == 21, "fixture count");
    return fixtures;
}

PacketView decode(const Fixtures& fixtures, const char* name, std::int32_t id) {
    Reader reader(fixtures.at(name));
    PacketView packet;
    check(packet_next(reader, packet) == FrameStatus::ok && reader.empty() && packet.id == id, name);
    return packet;
}

void test_client_information(const Fixtures& fixtures) {
    ClientInformation info;
    auto packet = decode(fixtures, "information", kConfigServerboundClientInformation);
    check(parse_config_client_information(packet, info) == CodecError::none && info.language == "en_us" &&
          info.view_distance == -7 && info.chat_visibility == ChatVisibility::system && !info.chat_colors &&
          info.model_customisation == 0xE5 && info.main_hand == MainHand::right && info.text_filtering_enabled &&
          !info.allows_listing && info.particle_status == ParticleStatus::minimal, "decode client information");

    --packet.length;
    check(parse_config_client_information(packet, info) == CodecError::truncated && info.language == "en_us",
          "truncated client information leaves output intact");
    auto overlong = std::vector<std::uint8_t>(packet.payload, packet.payload + packet.length + 1);
    overlong.push_back(0);
    check(parse_config_client_information({packet.id, overlong.data(), overlong.size()}, info) ==
          CodecError::invalid && info.language == "en_us", "client information trailing byte");

    packet = decode(fixtures, "information_locale_limit", kConfigServerboundClientInformation);
    std::string locale;
    for (int i = 0; i < 14; ++i) {
        locale += "\xE5\x90\x8D";
    }
    locale += "\xF0\x9F\x99\x82";
    check(parse_config_client_information(packet, info) == CodecError::none && info.language == locale,
          "locale uses UTF-16 units");
    WriteBuffer payload;
    payload.append_string(locale + "x");
    constexpr std::array<std::uint8_t, 8> settings{};
    payload.append(settings.data(), settings.size());
    check(parse_config_client_information({packet.id, payload.data(), payload.size()}, info) ==
          CodecError::invalid && info.language == locale, "locale exceeds 16 UTF-16 units under the byte cap");

    packet = decode(fixtures, "information_fallback", kConfigServerboundClientInformation);
    check(parse_config_client_information(packet, info) == CodecError::none && info.language.empty() &&
          info.view_distance == -128 && info.chat_visibility == ChatVisibility::hidden && info.chat_colors &&
          info.model_customisation == 255 && info.main_hand == MainHand::left && !info.text_filtering_enabled &&
          info.allows_listing && info.particle_status == ParticleStatus::decreased, "Mojang enum and boolean fallbacks");
    check(parse_config_client_information({packet.id, nullptr, 1}, info) == CodecError::invalid,
          "null client information payload");
}

void test_known_packs(const Fixtures& fixtures) {
    const auto id = kConfigServerboundSelectKnownPacks;
    auto packet = decode(fixtures, "serverbound_known_packs", id);
    std::vector<KnownPack> packs;
    const std::string custom_id = "\xE9\x9B\xAA\xF0\x9F\x99\x82";
    check(parse_config_known_packs(packet, packs) == CodecError::none && packs.size() == 2 &&
          packs[0].name_space == "minecraft" && packs[0].id == "core" && packs[0].version == kConfigCorePackVersion &&
          packs[1].name_space == "custom team" && packs[1].id == custom_id && packs[1].version.empty(),
          "known pack field order and UTF-8 strings");
    WriteBuffer out;
    check(append_config_select_known_packs(out, packs) && out.raw() == fixtures.at("clientbound_known_packs"),
          "encode clientbound known packs");
    out.clear();
    check(append_config_select_known_packs(out, std::span(packs).first(1)) &&
          out.raw() == fixtures.at("clientbound_core_pack"), "encode stock core pack");
    packet = decode(fixtures, "serverbound_no_packs", id);
    check(parse_config_known_packs(packet, packs) == CodecError::none && packs.empty(), "empty selected packs");
    out.clear();
    check(append_config_select_known_packs(out, packs) && out.raw() == fixtures.at("clientbound_no_packs"),
          "encode empty known pack offer");

    packet = decode(fixtures, "serverbound_64_packs", id);
    check(parse_config_known_packs(packet, packs) == CodecError::none && packs.size() == 64, "64 selected packs");
    packs.push_back({"custom team", custom_id, ""});
    out.clear();
    check(append_config_select_known_packs(out, packs) && out.raw() == fixtures.at("clientbound_65_packs"),
          "clientbound offers can exceed 64 packs");
    const auto clientbound = decode(fixtures, "clientbound_65_packs", kConfigClientboundSelectKnownPacks);
    check(parse_config_known_packs({id, clientbound.payload, clientbound.length}, packs) == CodecError::invalid &&
          packs.size() == 65, "serverbound pack count bound leaves output intact");
    constexpr std::array<std::uint8_t, 5> negative_count{0xFF, 0xFF, 0xFF, 0xFF, 0x0F};
    check(parse_config_known_packs({id, negative_count.data(), negative_count.size()}, packs) == CodecError::invalid,
          "negative known pack count");
    constexpr std::array<std::uint8_t, 3> bad_utf8{1, 1, 0xFF};
    check(parse_config_known_packs({id, bad_utf8.data(), bad_utf8.size()}, packs) == CodecError::invalid,
          "malformed known pack UTF-8");
    constexpr std::array<std::uint8_t, 2> trailing{0, 0};
    check(parse_config_known_packs({id, trailing.data(), trailing.size()}, packs) == CodecError::invalid,
          "trailing known pack field");
    check(parse_config_known_packs(clientbound, packs) == CodecError::invalid, "reject clientbound ID on parse");

    std::string long_id;
    for (int i = 0; i < 32767; ++i) {
        long_id += "\xE9\x9B\xAA";
    }
    WriteBuffer payload;
    payload.append_varint(1);
    payload.append_string("");
    payload.append_string(long_id);
    payload.append_string("");
    check(parse_config_known_packs({id, payload.data(), payload.size()}, packs) == CodecError::none &&
          packs.size() == 1 && packs[0].id == long_id, "pack string can exceed the base Reader byte limit");
    check(append_config_select_known_packs(out, packs), "encode pack at UTF-16 unit limit");
    const auto baseline = out.raw();
    packs[0].id.push_back('x');
    check(!append_config_select_known_packs(out, packs) && out.raw() == baseline,
          "oversized pack string leaves output intact");
}

void test_finish_flags_and_disconnect(const Fixtures& fixtures) {
    auto packet = decode(fixtures, "serverbound_finish", kConfigServerboundFinish);
    check(parse_config_finish_ack(packet) == CodecError::none, "decode finish acknowledgement");
    check(parse_config_finish_ack({packet.id, nullptr, 1}) == CodecError::invalid &&
          parse_config_finish_ack({kConfigServerboundClientInformation, nullptr, 0}) == CodecError::invalid,
          "finish acknowledgement requires correct ID and empty payload");
    WriteBuffer out;
    append_config_finish(out);
    check(out.raw() == fixtures.at("clientbound_finish"), "encode configuration finish");

    out.clear();
    const std::array<std::string, 1> vanilla{"minecraft:vanilla"};
    check(append_config_feature_flags(out, vanilla) && out.raw() == fixtures.at("feature_flags"), "encode feature flags");
    const std::array<std::string, 2> duplicate{vanilla[0], vanilla[0]};
    const std::array<std::string, 1> malformed{"Minecraft:Vanilla"};
    check(!append_config_feature_flags(out, duplicate) && !append_config_feature_flags(out, malformed) &&
          out.raw() == fixtures.at("feature_flags"), "invalid flag sets leave output intact");

    out.clear();
    constexpr char reason[] = "Offline \0\xE9\x9B\xAA\xF0\x9F\x99\x82";
    check(append_config_disconnect(out, std::string_view(reason, sizeof(reason) - 1)) &&
          out.raw() == fixtures.at("disconnect"), "encode disconnect NBT modified UTF-8");
    out.clear();
    check(append_config_disconnect(out, {}) && out.raw() == fixtures.at("disconnect_empty"), "encode empty reason");
    std::string limit(65535, 'a');
    check(append_config_disconnect(out, limit), "encode maximum modified UTF-8 length");
    const auto baseline = out.raw();
    limit.back() = '\0';
    check(!append_config_disconnect(out, limit) && !append_config_disconnect(out, "\xFF") &&
          out.raw() == baseline, "invalid reasons leave output intact");
}

}  // namespace

int main(int argc, char** argv) {
    check(argc == 2, "expected golden fixture path");
    const auto fixtures = load_fixtures(argv[1]);
    test_client_information(fixtures);
    test_known_packs(fixtures);
    test_finish_flags_and_disconnect(fixtures);
    decode(fixtures, "registry_shape", kConfigClientboundRegistryData);
    decode(fixtures, "tags_shape", kConfigClientboundUpdateTags);
    decode(fixtures, "post_effects_shape", kConfigClientboundPostEffects);
    decode(fixtures, "commands_shape", kConfigClientboundCommands);
    decode(fixtures, "play_commands_shape", 0x11);
    decode(fixtures, "play_post_effects_shape", 0x54);
    std::cout << "Protocol 778 CONFIGURATION selftest passed\n";
}
